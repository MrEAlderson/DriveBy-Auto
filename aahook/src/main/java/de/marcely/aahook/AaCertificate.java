package de.marcely.aahook;

import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;

import java.lang.reflect.Field;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Gives the fabricated Android Auto package Android Auto's own certificate identity.
 *
 * Some car apps (e.g. YouTube Music) only accept Android Auto's release key (SHA-256 fdb00c43…),
 * not Google's general first-party key our donor package carries. We don't have that certificate,
 * so the fabricated package gets a unique marker certificate instead, and SHA-256 digests of
 * exactly that marker report Android Auto's real certificate hash. Digests of anything else —
 * including Google Play services' real certificate — are untouched.
 */
final class AaCertificate {
    private static final byte[] MARKER = "de.marcely.aahook:android-auto-certificate".getBytes();
    private static final byte[] AA_SHA256 = hex("fdb00c43dbde8b51cb312aa81d3b5fa17713adb94b28f598d77f8eb89daceedf");

    /** Digest instances that were fed the marker, awaiting digest(). */
    private static final Map<MessageDigest, Boolean> fedMarker = Collections.synchronizedMap(new WeakHashMap<>());
    private static boolean installed;

    private AaCertificate() {}

    /**
     * Replaces the certificates of a (cloned) PackageInfo with the marker — only when the lookup
     * comes from Car App Library host validation. Other checks (e.g. media library allowlists)
     * keep seeing the Google donor certificate they accept.
     */
    static void apply(PackageInfo pi) {
        if (!fromCarAppLibrary()) return;
        try {
            if (pi.signatures != null) for (Signature s : pi.signatures) mark(s);
            SigningInfo si = pi.signingInfo;
            if (si != null) {
                Signature[] signers = si.getApkContentsSigners();
                if (signers != null) for (Signature s : signers) mark(s);
                Signature[] history = si.getSigningCertificateHistory();
                if (history != null) for (Signature s : history) mark(s);
            }
        } catch (Throwable t) {
            XposedBridge.log("AAHook: could not mark certificate: " + t);
        }
    }

    private static boolean fromCarAppLibrary() {
        for (StackTraceElement e : Thread.currentThread().getStackTrace()) {
            if (e.getClassName().startsWith("androidx.car.app.")) return true;
        }
        return false;
    }

    private static void mark(Signature s) throws Exception {
        Field f = Signature.class.getDeclaredField("mSignature");
        f.setAccessible(true);
        f.set(s, MARKER.clone());
        // Drop cached hash / string forms of the old certificate.
        for (String name : new String[]{"mHaveHashCode", "mStringRef"}) {
            try {
                Field c = Signature.class.getDeclaredField(name);
                c.setAccessible(true);
                c.set(s, c.getType() == boolean.class ? (Object) false : null);
            } catch (NoSuchFieldException ignored) {
            }
        }
    }

    /** Hooks SHA-256 so the marker certificate hashes to Android Auto's certificate digest. */
    static synchronized void installDigestHooks() {
        if (installed) return;
        installed = true;
        XposedBridge.hookAllMethods(MessageDigest.class, "update", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args.length >= 1 && p.args[0] instanceof byte[]) {
                    byte[] in = (byte[]) p.args[0];
                    boolean whole = p.args.length == 1 || ((Integer) p.args[1] == 0 && (Integer) p.args[2] == in.length);
                    if (whole && Arrays.equals(in, MARKER) && isSha256(p.thisObject)) {
                        fedMarker.put((MessageDigest) p.thisObject, Boolean.TRUE);
                    }
                }
            }
        });
        XposedBridge.hookAllMethods(MessageDigest.class, "digest", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                MessageDigest md = (MessageDigest) p.thisObject;
                if (!isSha256(md)) return;
                boolean oneShot = p.args.length == 1 && p.args[0] instanceof byte[];
                if ((oneShot && Arrays.equals((byte[]) p.args[0], MARKER))
                        || (p.args.length == 0 && fedMarker.remove(md) != null)) {
                    md.reset();
                    p.setResult(AA_SHA256.clone());
                }
            }
        });
    }

    private static boolean isSha256(Object md) {
        String a = ((MessageDigest) md).getAlgorithm();
        return a != null && a.replace("-", "").equalsIgnoreCase("SHA256");
    }

    private static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return out;
    }
}
