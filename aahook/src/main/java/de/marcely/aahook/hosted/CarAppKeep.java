package de.marcely.aahook.hosted;

import android.app.ActivityManager;
import android.app.Application;
import android.app.AndroidAppHelper;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import de.robv.android.xposed.XposedBridge;

/**
 * Keeps a navigation app's guidance running when our car screen goes away, for any Car App Library
 * app, the way a real Android Auto does.
 *
 * <p>A car app's service is bound by the host for as long as its screen is up. When the host lets go,
 * the system ends the service, the library destroys the app's session, and most apps end their guidance
 * with it. Android Auto's long-lived process doesn't let go while the phone is connected. Here the app's
 * own process takes a second binding to the same service (the very same intent, so that the service is
 * not unbound either), as soon as our host binds it. It lets go once nobody but itself is bound and the
 * app shows no navigation notification, so that the session ends as it always did.
 *
 * <p>The app is the one that holds on, so nothing that happens to our app or its processes can end the
 * guidance. Apps that guide without a navigation notification aren't kept.
 */
public final class CarAppKeep {

    private static final String TAG = "AAHook";
    private static final long CHECK_MS = 3_000;

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<ComponentName, ServiceConnection> holding = new HashMap<>();

    private CarAppKeep() { }

    /** [intent] is what our host bound a car app service of this process with. */
    static void onHostBound(final Intent intent) {
        main.post(new Runnable() {
            @Override public void run() {
                hold(intent);
            }
        });
    }

    private static void hold(Intent intent) {
        Application app = AndroidAppHelper.currentApplication();
        ComponentName component = intent.getComponent();
        if (app == null || component == null) return;
        synchronized (holding) {
            if (holding.containsKey(component)) return;
            ServiceConnection connection = new ServiceConnection() {
                @Override public void onServiceConnected(ComponentName name, IBinder service) { }
                @Override public void onServiceDisconnected(ComponentName name) { }
            };
            try {
                if (app.bindService(new Intent(intent), connection, Context.BIND_AUTO_CREATE)) {
                    holding.put(component, connection);
                    XposedBridge.log(TAG + ": holding " + component.flattenToShortString() + " open");
                    scheduleCheck(component);
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": can't hold " + component.flattenToShortString() + ": " + t);
            }
        }
    }

    private static void scheduleCheck(final ComponentName component) {
        main.postDelayed(new Runnable() {
            @Override public void run() {
                check(component);
            }
        }, CHECK_MS);
    }

    private static void check(ComponentName component) {
        Application app = AndroidAppHelper.currentApplication();
        ServiceConnection connection;
        synchronized (holding) {
            connection = holding.get(component);
        }
        if (connection == null || app == null) return;
        if (clients(app, component) > 1 || navigating(app)) {
            scheduleCheck(component);
            return;
        }
        synchronized (holding) {
            holding.remove(component);
        }
        try {
            app.unbindService(connection);
            XposedBridge.log(TAG + ": let go of " + component.flattenToShortString());
        } catch (Throwable ignored) {
            // Already gone.
        }
    }

    /** How many connections the system has to the app's service; the one held here is among them. */
    @SuppressWarnings("deprecation")
    private static int clients(Application app, ComponentName component) {
        try {
            ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningServiceInfo> running = am.getRunningServices(Integer.MAX_VALUE);
            for (ActivityManager.RunningServiceInfo info : running) {
                if (component.equals(info.service)) return info.clientCount;
            }
            return 0;
        } catch (Throwable t) {
            // Can't tell: stay on.
            return Integer.MAX_VALUE;
        }
    }

    /** Whether the app shows a navigation notification, as an app that is guiding does. */
    private static boolean navigating(Application app) {
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            for (StatusBarNotification sbn : nm.getActiveNotifications()) {
                if (Notification.CATEGORY_NAVIGATION.equals(sbn.getNotification().category)) return true;
            }
            return false;
        } catch (Throwable t) {
            return true;
        }
    }
}
