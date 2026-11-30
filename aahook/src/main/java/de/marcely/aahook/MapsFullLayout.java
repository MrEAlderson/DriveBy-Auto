package de.marcely.aahook;

import android.content.Intent;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Keeps Maps' car screen in its full layout, whatever the display's size in dp.
 *
 * <p>Under 710 dp of width Maps lays itself out as a dashboard card. There the map can't be dragged,
 * and Search first asks Android Auto to enlarge the card and waits for a wider layout. With our app
 * as the host no car is connected to do that, and a narrow screen never gets wider, so nothing
 * happens. Only installed in a Maps process that our app hosts: in a real car the card is right.
 */
final class MapsFullLayout {

    private static final String TAG = "AAHook";
    /** Logged by the code that asks which layout a display of some size gets. */
    private static final String ANCHOR = "SMALL is not supported for SafeAreaUiMode";
    private static final String FULL = "DEFAULT";
    private static final String CARD = "MEDIUM";
    /** A size in dp that gets the full layout wherever the size is what decides. */
    private static final int HUGE = 100_000;

    private static final String SERVICE = "com.google.android.apps.gmm.car.GmmCarProjectionService";
    /** What our app's ProjectionHost binds [SERVICE] with. */
    private static final String HOST_ID = "testauto:projection-host";

    private static boolean installed;

    /** Waits for our app to bind Maps' projection service, which is before Maps lays anything out. */
    static void installWhenHosted(final String apk, final ClassLoader loader) {
        try {
            Method onBind = XposedHelpers.findMethodBestMatch(
                    XposedHelpers.findClass(SERVICE, loader), "onBind", Intent.class);
            XposedBridge.hookMethod(onBind, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    // The method may be a superclass's, shared with other services.
                    Intent intent = (Intent) p.args[0];
                    if (intent != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                            && HOST_ID.equals(intent.getIdentifier())) {
                        install(apk, loader);
                        MapsFrameRate.install(apk, loader);
                    }
                }
            });
            XposedBridge.log(TAG + ": waiting for our app to host Maps");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": full layout hook failed: " + t);
        }
    }

    private static synchronized void install(String apk, ClassLoader loader) {
        if (installed) return;
        installed = true;
        try {
            DexSearch.Target target = search(apk);
            if (target == null) {
                XposedBridge.log(TAG + ": Maps' layout choice not found; narrow screens stay a card");
                return;
            }
            for (String name : target.classNames) {
                Method method = XposedHelpers.findMethodExactIfExists(
                        XposedHelpers.findClass(name, loader), target.method, int.class, int.class);
                if (method == null) continue;
                XposedBridge.hookMethod(method, fullInsteadOfCard());
                XposedBridge.log(TAG + ": full layout hook on " + name + "." + target.method);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": full layout hook failed: " + t);
        }
    }

    private static XC_MethodHook fullInsteadOfCard() {
        return new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                if (!isLayout(p.getResult(), CARD)) return;
                // Some implementations answer the same at every size, for displays that are cards.
                Object roomy = XposedBridge.invokeOriginalMethod(p.method, p.thisObject, new Object[]{HUGE, HUGE});
                if (isLayout(roomy, FULL)) p.setResult(roomy);
            }
        };
    }

    private static boolean isLayout(Object value, String name) {
        return value instanceof Enum && name.equals(((Enum<?>) value).name());
    }

    private static DexSearch.Target search(String apk) throws IOException {
        try (ZipFile zip = new ZipFile(apk)) {
            for (int i = 1; ; i++) {
                ZipEntry entry = zip.getEntry(i == 1 ? "classes.dex" : "classes" + i + ".dex");
                if (entry == null) return null;
                DexSearch.Target target = DexSearch.find(read(zip, entry), ANCHOR);
                if (target != null) return target;
            }
        }
    }

    static byte[] read(ZipFile zip, ZipEntry entry) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) entry.getSize());
        try (InputStream in = zip.getInputStream(entry)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private MapsFullLayout() {
    }
}
