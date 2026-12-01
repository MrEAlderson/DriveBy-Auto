package de.marcely.aahook;

import android.content.Intent;
import android.os.Build;
import android.widget.Toast;

import java.util.HashSet;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Hides a car app's own Android toasts while our car screen is connected to it. They are meant for
 * the app's phone screens, and would lie over the car screen, over its messages too. What an app
 * means for the car it sends to its host, which shows that itself.
 */
final class HostedToasts {

    private static final String TAG = "AAHook";
    /** What our app's CarAppHost binds a car app's service with. */
    private static final String HOST_ID = "testauto:car-app-host";

    /** The services of this process our app is bound to. */
    private static final Set<Object> hosted = new HashSet<>();

    static void install() {
        // Only from Android 10 on does an intent carry the identifier that tells our app's apart.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;
        try {
            // Where the system tells a process of any service being bound and let go: this holds
            // for every car app, however its own code is named.
            Class<?> thread = XposedHelpers.findClass("android.app.ActivityThread", null);
            watch(thread, "handleBindService", true);
            watch(thread, "handleUnbindService", false);
            XposedHelpers.findAndHookMethod(Toast.class, "show", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (isHosted()) p.setResult(null);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": toast hook failed: " + t);
        }
    }

    private static void watch(Class<?> thread, String method, final boolean bound) {
        XposedBridge.hookAllMethods(thread, method, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    Intent intent = (Intent) XposedHelpers.getObjectField(p.args[0], "intent");
                    if (intent != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                            && HOST_ID.equals(intent.getIdentifier())) {
                        set(intent.getComponent(), bound);
                    }
                } catch (Throwable t) {
                    XposedBridge.log(TAG + ": toast hook " + method + ": " + t);
                }
            }
        });
    }

    private static synchronized void set(Object service, boolean bound) {
        if (bound) hosted.add(service);
        else hosted.remove(service);
    }

    private static synchronized boolean isHosted() {
        return !hosted.isEmpty();
    }

    private HostedToasts() {
    }
}
