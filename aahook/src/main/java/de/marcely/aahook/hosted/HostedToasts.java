package de.marcely.aahook.hosted;

import android.widget.Toast;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Hides a car app's own Android toasts while our car screen is connected to it. They are meant for
 * the app's phone screens, and would lie over the car screen, over its messages too. What an app
 * means for the car it sends to its host, which shows that itself.
 */
public final class HostedToasts {

    private static final String TAG = "AAHook";

    public static void install() {
        try {
            XposedHelpers.findAndHookMethod(Toast.class, "show", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (HostedApp.carAppHosted()) p.setResult(null);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": toast hook failed: " + t);
        }
    }

    private HostedToasts() {
    }
}
