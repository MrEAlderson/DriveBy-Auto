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
final class Patches {

    static final String MAPS_FPS = "maps_high_fps";
    static final String MORPHE_BUTTONS = "morphe_maps_buttons";
    static final String FYT_BIGGER_UI = "fyt_bigger_ui";
    static final String FYT_BT_DEVICES = "fyt_bt_device_setting";

    /** Must be the same name as in TestAuto's `AppPatches`. */
    private static final String KEY = "testauto_disabled_patches";
    private static final long CACHE_MS = 2000;

    private static String disabled = "";
    private static long readAt = -CACHE_MS;

    private Patches() {
    }

    static synchronized boolean enabled(String patch) {
        long now = SystemClock.elapsedRealtime();
        if (now - readAt >= CACHE_MS) {
            Application app = AndroidAppHelper.currentApplication();
            if (app == null) return true;
            try {
                String value = Settings.Global.getString(app.getContentResolver(), KEY);
                disabled = value == null ? "" : "," + value + ",";
                readAt = now;
            } catch (Throwable t) {
                return true;
            }
        }
        return !disabled.contains("," + patch + ",");
    }
}
