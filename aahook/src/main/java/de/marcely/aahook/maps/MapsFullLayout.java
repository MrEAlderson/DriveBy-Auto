package de.marcely.aahook.maps;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import java.io.DataInputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.marcely.aahook.hosted.HostedApp;

/**
 * Keeps Maps' car screen in its full layout, whatever the display's size in dp.
 *
 * <p>Under 710 dp of width Maps lays itself out as a dashboard card. There the map can't be dragged,
 * and Search first asks Android Auto to enlarge the card and waits for a wider layout. With our app
 * as the host no car is connected to do that, and a narrow screen never gets wider, so nothing
 * happens. Only while our app hosts Maps: in a real car the card is right.
 */
public final class MapsFullLayout {

    private static final String TAG = "AAHook";
    /** Logged by the code that asks which layout a display of some size gets. */
    static final String ANCHOR = "SMALL is not supported for SafeAreaUiMode";
    private static final String FULL = "DEFAULT";
    private static final String CARD = "MEDIUM";
    /** A size in dp that gets the full layout wherever the size is what decides. */
    private static final int HUGE = 100_000;

    /** What our app's ProjectionHost binds the projection service with. */
    private static final String HOST_ID = "testauto:projection-host";

    private static boolean installed;

    /** Waits for our app to bind the app's projection service, which is before it lays anything out. */
    public static void installWhenHosted(final String apk, final ClassLoader loader, final java.util.List<String> services) {
        for (final String service : services) {
            try {
                Method onBind = XposedHelpers.findMethodBestMatch(
                        XposedHelpers.findClass(service, loader), "onBind", Intent.class);
                XposedBridge.hookMethod(onBind, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        // The method may be a superclass's, shared with other services.
                        Intent intent = (Intent) p.args[0];
                        boolean ours = intent != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                                && HOST_ID.equals(intent.getIdentifier());
                        if (service.equals(p.thisObject.getClass().getName())) {
                            HostedApp.set(ours ? (Context) p.thisObject : null);
                        }
                        if (ours) {
                            install((Context) p.thisObject, apk, loader);
                            MorpheMapsButtons.onHosted((Context) p.thisObject, loader);
                            MapsCarButtons.install();
                            MapsGuidanceKeep.onHosted((Context) p.thisObject, loader);
                        }
                    }
                });
                XposedBridge.log(TAG + ": waiting for our app to host " + service);
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": full layout hook failed on " + service + ": " + t);
            }
        }
    }

    /** On Maps' main thread, with the system waiting for the service: it gives up on Maps after 20 s. */
    private static final long LOOK_MS = 8_000;

    private static synchronized void install(final Context maps, final String apk, final ClassLoader loader) {
        if (installed) return;
        installed = true;
        MapsCodeScan kept = MapsCodeScan.kept(maps, apk);
        if (kept != null) {
            hook(kept, loader);
            return;
        }
        // The first time with this Maps. The hooks have to be there before it lays anything out, so
        // it is waited for, but not forever: they are put in late rather than Maps being killed.
        Thread look = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    hook(MapsCodeScan.look(maps, apk), loader);
                } catch (Throwable t) {
                    XposedBridge.log(TAG + ": could not read Maps' code: " + t);
                }
            }
        }, "aahook-maps-code");
        look.start();
        try {
            look.join(LOOK_MS);
            if (look.isAlive()) XposedBridge.log(TAG + ": reading Maps' code takes long, going on without");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void hook(MapsCodeScan scan, ClassLoader loader) {
        MapsFrameRate.install(scan.pacingClass, loader);
        try {
            DexSearch.Target target = scan.layout;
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
                // The process outlives our hosting: a real car may be its host by now.
                if (HostedApp.get() == null || !isLayout(p.getResult(), CARD)) return;
                // Some implementations answer the same at every size, for displays that are cards.
                Object roomy = XposedBridge.invokeOriginalMethod(p.method, p.thisObject, new Object[]{HUGE, HUGE});
                if (isLayout(roomy, FULL)) p.setResult(roomy);
            }
        };
    }

    private static boolean isLayout(Object value, String name) {
        return value instanceof Enum && name.equals(((Enum<?>) value).name());
    }

    /** The whole entry, in one array of its size: a dex file is too large to hold twice. */
    static byte[] read(ZipFile zip, ZipEntry entry) throws IOException {
        long size = entry.getSize();
        if (size < 0 || size > Integer.MAX_VALUE) throw new IOException("no usable size: " + entry.getName());
        byte[] bytes = new byte[(int) size];
        try (DataInputStream in = new DataInputStream(zip.getInputStream(entry))) {
            in.readFully(bytes);
        }
        return bytes;
    }

    private MapsFullLayout() {
    }
}
