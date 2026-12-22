package de.marcely.aahook.maps;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.marcely.aahook.hosted.HostedApp;

/**
 * Keeps Maps' guidance running when our car screen goes away, the way a real Android Auto does.
 *
 * <p>While projecting, Maps binds its own CarNavigationProviderService. When that binding ends with
 * the projection, the service is destroyed and stops the guidance service with it. Android Auto's
 * long-lived process stays bound to it as well, so guidance outlives a projection that is restarted.
 * Here Maps' own process takes that part: it binds the provider once our app hosts it, and lets go
 * when guidance is over (or never began) and our app isn't hosting any more. Because it is Maps
 * itself that holds on, nothing that happens to our app or its processes can end the guidance.
 */
public final class MapsGuidanceKeep {

    private static final String TAG = "AAHook";
    private static final String NAVIGATION_SERVICE =
            "com.google.android.libraries.geo.navcore.service.base.NavigationService";
    private static final String PROVIDER =
            "com.google.android.apps.gmm.car.projected.service.CarNavigationProviderService";
    /** What Maps binds the provider with itself. */
    private static final String INTERNAL_ACTION = "com.google.android.apps.gmm.INTERNAL";
    private static final long CHECK_MS = 5_000;

    private static final Handler main = new Handler(Looper.getMainLooper());
    /** One for all: a method reference is a new object each time, which could not be called off. */
    private static final Runnable RELEASE_IF_IDLE = MapsGuidanceKeep::releaseIfIdle;

    private static boolean installed;
    private static Context maps;
    private static ServiceConnection holding;
    private static volatile boolean guiding;

    /** Called each time our app binds Maps' projection service. */
    public static synchronized void onHosted(Context context, ClassLoader loader) {
        maps = context.getApplicationContext();
        if (!installed) {
            installed = true;
            try {
                Class<?> navigation = XposedHelpers.findClass(NAVIGATION_SERVICE, loader);
                XposedBridge.hookAllMethods(navigation, "onCreate", new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        guiding = true;
                    }
                });
                XposedBridge.hookAllMethods(navigation, "onDestroy", new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        guiding = false;
                        main.post(RELEASE_IF_IDLE);
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": guidance keep-alive hooks failed: " + t);
                return;
            }
        }
        main.post(MapsGuidanceKeep::hold);
    }

    private static synchronized void hold() {
        if (holding != null || maps == null) return;
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) { }
            @Override public void onServiceDisconnected(ComponentName name) { }
        };
        Intent intent = new Intent(INTERNAL_ACTION)
                .setComponent(new ComponentName(maps.getPackageName(), PROVIDER));
        try {
            if (maps.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
                holding = connection;
                XposedBridge.log(TAG + ": holding Maps' navigation provider open");
                main.removeCallbacks(RELEASE_IF_IDLE);
                main.postDelayed(RELEASE_IF_IDLE, CHECK_MS);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": can't hold Maps' navigation provider: " + t);
        }
    }

    /** Lets go once guidance is over or never was, and our app doesn't host Maps any more. */
    private static synchronized void releaseIfIdle() {
        if (holding == null) return;
        if (guiding || HostedApp.projectionHosted()) {
            main.removeCallbacks(RELEASE_IF_IDLE);
            main.postDelayed(RELEASE_IF_IDLE, CHECK_MS);
            return;
        }
        ServiceConnection connection = holding;
        holding = null;
        try {
            maps.unbindService(connection);
            XposedBridge.log(TAG + ": let go of Maps' navigation provider");
        } catch (Throwable ignored) {
            // Already gone.
        }
    }

    private MapsGuidanceKeep() {
    }
}
