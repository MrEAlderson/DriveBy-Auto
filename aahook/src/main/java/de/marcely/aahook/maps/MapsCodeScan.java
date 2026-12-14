package de.marcely.aahook.maps;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.text.TextUtils;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import de.robv.android.xposed.XposedBridge;

/**
 * What [MapsFullLayout] and [MapsFrameRate] have to find in Maps' code.
 *
 * <p>Looking means reading all of Maps' dex files, on its main thread, before it lays anything out.
 * So it is done in one pass for both, and what was found is kept until Maps changes.
 */
public final class MapsCodeScan {

    private static final String TAG = "AAHook";
    private static final String PREFS = "testauto_aahook";
    /** Raise this when the way of searching changes, so that kept results are thrown away. */
    private static final int VERSION = 1;

    /** Null if not found, as are the others. */
    DexSearch.Target layout;
    String pacingClass;

    static MapsCodeScan of(Context maps, String apk) throws IOException {
        File file = new File(apk);
        String key = VERSION + ":" + apk + ":" + file.length() + ":" + file.lastModified();
        SharedPreferences kept = null;
        try {
            kept = maps.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (key.equals(kept.getString("key", null))) return read(kept);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": no kept scan: " + t);
        }
        long started = SystemClock.elapsedRealtime();
        MapsCodeScan found = search(apk);
        // On Maps' main thread: how long it takes shows whether it may stay there.
        XposedBridge.log(TAG + ": read Maps' code in " + (SystemClock.elapsedRealtime() - started) + " ms");
        if (kept != null) found.keep(kept, key);
        return found;
    }

    private static MapsCodeScan read(SharedPreferences kept) {
        MapsCodeScan scan = new MapsCodeScan();
        String method = kept.getString("layoutMethod", null);
        if (method != null) {
            scan.layout = new DexSearch.Target(method,
                    Arrays.asList(TextUtils.split(kept.getString("layoutClasses", ""), ",")));
        }
        scan.pacingClass = kept.getString("pacingClass", null);
        return scan;
    }

    private void keep(SharedPreferences kept, String key) {
        kept.edit()
                .putString("key", key)
                .putString("layoutMethod", layout == null ? null : layout.method)
                .putString("layoutClasses", layout == null ? null : TextUtils.join(",", layout.classNames))
                .putString("pacingClass", pacingClass)
                .apply();
    }

    private static MapsCodeScan search(String apk) throws IOException {
        MapsCodeScan scan = new MapsCodeScan();
        try (ZipFile zip = new ZipFile(apk)) {
            for (int i = 1; scan.layout == null || scan.pacingClass == null; i++) {
                ZipEntry entry = zip.getEntry(i == 1 ? "classes.dex" : "classes" + i + ".dex");
                if (entry == null) break;
                byte[] dex = MapsFullLayout.read(zip, entry);
                if (scan.layout == null) scan.layout = DexSearch.find(dex, MapsFullLayout.ANCHOR);
                if (scan.pacingClass == null) scan.pacingClass = DexSearch.classLoading(dex, MapsFrameRate.ANCHOR);
            }
        }
        return scan;
    }

    private MapsCodeScan() {
    }
}
