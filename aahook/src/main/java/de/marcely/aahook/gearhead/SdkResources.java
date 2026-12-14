package de.marcely.aahook.gearhead;

import android.content.res.Resources;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * The few {@code gearhead_sdk_*} values an app's car-SDK glue reads that only gearhead's own
 * resource table carries (the app bundles the rest). When Android Auto is absent the lookup finds
 * nothing and the app throws, so these are answered from here: {@code getIdentifier} hands out
 * private ids, and the typed getters resolve them. Values are the SDK's documented defaults.
 */
public final class SdkResources {

    private static final int ID_BASE = 0x7d0a0000;

    private static final String[] NAMES = {
            "gearhead_sdk_drawer_header_height",   // dimen, 96dp
            "gearhead_sdk_toast_padding",          // dimen, 8dp
            "gearhead_sdk_supports_window_insets", // bool, true
    };
    private static final float[] DP = {96f, 8f, 0f};

    private SdkResources() { }

    /** A private id for [name], or 0 if we don't carry it. */
    public static int idOf(String name) {
        for (int i = 0; i < NAMES.length; i++) if (NAMES[i].equals(name)) return ID_BASE + i;
        return 0;
    }

    private static int indexOf(int id) {
        int i = id - ID_BASE;
        return i >= 0 && i < NAMES.length ? i : -1;
    }

    /** Hooks the typed getters so the private ids resolve. */
    public static void installGetters() {
        hook("getDimensionPixelOffset", int.class, true);
        hook("getDimensionPixelSize", int.class, true);
        hook("getDimension", int.class, false);
        XposedHelpers.findAndHookMethod(Resources.class, "getBoolean", int.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                int i = indexOf((Integer) p.args[0]);
                if (i >= 0) p.setResult(true);
            }
        });
    }

    private static void hook(String method, Class<?> arg, final boolean pixels) {
        try {
            XposedHelpers.findAndHookMethod(Resources.class, method, arg, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    int i = indexOf((Integer) p.args[0]);
                    if (i < 0) return;
                    DisplayMetrics dm = ((Resources) p.thisObject).getDisplayMetrics();
                    float px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, DP[i], dm);
                    if (pixels) p.setResult(Math.round(px));
                    else p.setResult(px);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("AAHook: can't hook Resources." + method + ": " + t);
        }
    }
}
