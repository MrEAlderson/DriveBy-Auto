package de.marcely.aahook;

import android.app.AndroidAppHelper;
import android.app.Application;
import android.os.SystemClock;
import android.provider.Settings;

/**
 * Which of the patches the user turned off in TestAuto. The app lists them (comma separated) in a
 * global system setting; a patch not named there is on. Asked at the time a patch is about to
 * act, so a change takes effect without the patched app restarting.
 */
public final class Patches {

    public static final String MAPS_FPS = "maps_high_fps";
    public static final String MORPHE_BUTTONS = "morphe_maps_buttons";
    public static final String FYT_BIGGER_UI = "fyt_bigger_ui";
    public static final String FYT_BT_DEVICES = "fyt_bt_device_setting";
    public static final String FYT_PHONE_LAYOUT = "fyt_phone_layout";

    /** Must be the same name as in TestAuto's `AppPatches`. */
    private static final String KEY = "testauto_disabled_patches";
    private static final long CACHE_MS = 2000;

    private static String disabled = "";
    private static long readAt = -CACHE_MS;

    private Patches() {
    }

    public static synchronized boolean enabled(String patch) {
        long now = SystemClock.elapsedRealtime();
        if (now - readAt >= CACHE_MS) {
            Application app = AndroidAppHelper.currentApplication();
            if (app == null) return true;
            // A failed read keeps the last answer (all on at first) and is not retried until the
            // cache runs out: it would throw again on every call.
            readAt = now;
            try {
                String value = Settings.Global.getString(app.getContentResolver(), KEY);
                disabled = value == null ? "" : "," + value + ",";
            } catch (Throwable t) {
                // Keeps the last answer.
            }
        }
        return !disabled.contains("," + patch + ",");
    }
}
