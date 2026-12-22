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
 * <p>Looking means reading all of Maps' dex files before it lays anything out. So it is done in one
 * pass for both, and what was found is kept until Maps changes.
 */
public final class MapsCodeScan {

    private static final String TAG = "AAHook";
    private static final String PREFS = "testauto_aahook";
    /** Raise this when the way of searching changes, so that kept results are thrown away. */
    private static final int VERSION = 1;

    /** Null if not found, as are the others. */
    DexSearch.Target layout;
    String pacingClass;

    private static String key(String apk) {
        File file = new File(apk);
        return VERSION + ":" + apk + ":" + file.length() + ":" + file.lastModified();
    }

    /** What was found in this very Maps before; null if it has yet to be looked for. Quick. */
    static MapsCodeScan kept(Context maps, String apk) {
        try {
            SharedPreferences kept = maps.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (key(apk).equals(kept.getString("key", null))) return read(kept);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": no kept scan: " + t);
        }
        return null;
    }

    /** Looks for it, and keeps what is found. Takes seconds: not on Maps' main thread. */
    static MapsCodeScan look(Context maps, String apk) throws IOException {
        long started = SystemClock.elapsedRealtime();
        MapsCodeScan found = search(apk);
        XposedBridge.log(TAG + ": read Maps' code in " + (SystemClock.elapsedRealtime() - started) + " ms");
        try {
            found.keep(maps.getSharedPreferences(PREFS, Context.MODE_PRIVATE), key(apk));
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": can't keep the scan: " + t);
        }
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
