package de.marcely.aahook;

import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import java.lang.reflect.Field;
import java.util.Base64;
import de.robv.android.xposed.XposedBridge;

/**
 * Gives the fabricated Android Auto package Android Auto's own certificate identity.
 *
 * Car apps allow-list their car host by its signing certificate: YouTube Music, Spotify and the
 * Car App Library host validator only accept Android Auto's own release key (SHA-256 fdb00c43…),
 * not the general Google first-party key our donor package carries — and some of them re-parse the
 * certificate as X.509 and hash its re-encoding, which a synthetic marker could never satisfy. So
 * the fabricated package is given Android Auto's real, public signing certificate (below), taken
 * from a genuine, Google-signed Android Auto APK. It is a public certificate, not a secret.
 */
public final class AaCertificate {

    /**
     * DER of Android Auto's release signing certificate (CN=gearhead, O=Google Inc.; self-signed,
     * valid 2014–2041; SHA-256 fdb00c43dbde8b51cb312aa81d3b5fa17713adb94b28f598d77f8eb89daceedf).
     * Extracted from a genuine Android Auto APK. Public certificate, carries no private key.
     */
    private static final byte[] AA_CERT = Base64.getDecoder().decode(
        "MIIDvTCCAqWgAwIBAgIJAMePnkuTQTAGMA0GCSqGSIb3DQEBBQUAMHUxCzAJBgNVBAYTAlVTMRMwEQYD" +
        "VQQIDApDYWxpZm9ybmlhMRYwFAYDVQQHDA1Nb3VudGFpbiBWaWV3MRQwEgYDVQQKDAtHb29nbGUgSW5j" +
        "LjEQMA4GA1UECwwHQW5kcm9pZDERMA8GA1UEAwwIZ2VhcmhlYWQwHhcNMTQwNTI3MjMwNTM0WhcNNDEx" +
        "MDEyMjMwNTM0WjB1MQswCQYDVQQGEwJVUzETMBEGA1UECAwKQ2FsaWZvcm5pYTEWMBQGA1UEBwwNTW91" +
        "bnRhaW4gVmlldzEUMBIGA1UECgwLR29vZ2xlIEluYy4xEDAOBgNVBAsMB0FuZHJvaWQxETAPBgNVBAMM" +
        "CGdlYXJoZWFkMIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA050XDkNIsVRMX2wTvVplpCu4" +
        "OtnyNK2v5B7PS+DggmH2yuZiwpTurdKDQ9R9UzxH9U4lsC+mIxXkiBYKIWNVgMtiTgxkEy7cgWvdYHgN" +
        "YpFu8IxZKYDyXes+02pfvpu63MIBD/PnvVFipo1oUrbfetj+mroEpjnA71gUS0Ok+H6XWWsmb8xFHQVM" +
        "oZWEIzsUJ2nhm8EcnPkAPfNZAG++XLPROoRQCaswyYsd42JuYAP3CwZuhDcUbMWmk7rBi9BVQ8gmkrbw" +
        "qo94A7qStLUp3NyCmlKSWHaZ05SspEPwsfctka0oXG5bhgT667EMCzQ+YsFN1oJRL7Qq+mMQjFJs3wID" +
        "AQABo1AwTjAdBgNVHQ4EFgQUGvBfYNeu6JSJUnJZCiaBGsnXztswHwYDVR0jBBgwFoAUGvBfYNeu6JSJ" +
        "UnJZCiaBGsnXztswDAYDVR0TBAUwAwEB/zANBgkqhkiG9w0BAQUFAAOCAQEAlGsDY0EPu3NBSH5k6iw/" +
        "wJh9e3xMwS17ErKGlhyWogxJMzLjAN6g0aCPHxB40IQC+8qAl+RL7VQx6oxttf0m31yUGQPcNYbt2CxB" +
        "TCAr885oLK5t2TAi5tQzhd6ZEYihWSUWUd/X8BQRouxboss9QbBA/iIx0OpDaxiAcq7Cb67TheXZDxGu" +
        "Q8fmHYbLx84pEvm3DQOB/LIMkkpQSfEC1f+oP1zB3urPU/dSvED/LCgOdrpxZ5di7SwSyue+Vq/TZQy3" +
        "4tPygEzD2d8hFlh/yfhWkMizOeIXcayVAQdNn5zpBkuay1skGOjQQ5kTbDcDzigO2R2rqn6HCd9l5Z0W" +
        "IQ==");

    /** Its SHA-256, made once: car apps check the host on every connection. */
    private static volatile byte[] aaCertSha256;

    private AaCertificate() {}

    private static byte[] aaCertSha256() throws java.security.NoSuchAlgorithmException {
        byte[] hash = aaCertSha256;
        if (hash == null) {
            hash = java.security.MessageDigest.getInstance("SHA-256").digest(AA_CERT);
            aaCertSha256 = hash;
        }
        return hash;
    }

    /**
     * Whether [cert] (as PackageManager.hasSigningCertificate takes it: raw X.509 for type 0, its
     * SHA-256 for type 1) is Android Auto's certificate.
     */
    static boolean matches(byte[] cert, int type) {
        if (cert == null) return false;
        try {
            if (type == 1) return java.util.Arrays.equals(cert, aaCertSha256());
            return java.util.Arrays.equals(cert, AA_CERT);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Replaces the certificates of a (cloned) PackageInfo with Android Auto's real certificate, so
     * every signer the caller inspects — PackageInfo.signatures and SigningInfo's current signers
     * and history — reports Android Auto's identity (hash and X.509 re-encoding alike).
     */
    static void apply(PackageInfo pi) {
        try {
            if (pi.signatures != null) {
                for (int i = 0; i < pi.signatures.length; i++) {
                    try {
                        setAaCert(pi.signatures[i]);
                    } catch (Throwable t) {
                        // Reflection is blocked: the public constructor does the same for this array.
                        pi.signatures[i] = new Signature(AA_CERT.clone());
                    }
                }
            }
            SigningInfo si = pi.signingInfo;
            if (si != null) {
                Signature[] signers = si.getApkContentsSigners();
                if (signers != null) for (Signature s : signers) setAaCert(s);
                Signature[] history = si.getSigningCertificateHistory();
                if (history != null) for (Signature s : history) setAaCert(s);
            }
        } catch (Throwable t) {
            XposedBridge.log("AAHook: could not set certificate: " + t);
        }
    }

    /**
     * Checks that the reflective write works on this Android version, and logs loudly if not. It is
     * the only way into SigningInfo's signers, which have no public constructor: when it fails,
     * apps reading signingInfo see the donor's certificate (PackageInfo.signatures still falls
     * back to the public constructor). Call once per hooked process.
     */
    static void selfCheck(String process) {
        try {
            Signature probe = new Signature(new byte[]{1});
            setAaCert(probe);
            if (java.util.Arrays.equals(probe.toByteArray(), AA_CERT)) return;
            XposedBridge.log("AAHook: SELF-CHECK FAILED in " + process
                    + ": the certificate did not take; signingInfo is not spoofed");
        } catch (Throwable t) {
            XposedBridge.log("AAHook: SELF-CHECK FAILED in " + process
                    + ": cannot write Signature.mSignature (" + t + "); signingInfo is not spoofed,"
                    + " PackageInfo.signatures uses the public constructor instead");
        }
    }

    /**
     * Writes Signature's private field. This runs inside the hooked app, where Vector lifts the
     * restriction on non-SDK members. To be checked again when a hooked app targets API 37.
     */
    @android.annotation.SuppressLint({"SoonBlockedPrivateApi", "DiscouragedPrivateApi"})
    private static void setAaCert(Signature s) throws Exception {
        Field f = Signature.class.getDeclaredField("mSignature");
        f.setAccessible(true);
        f.set(s, AA_CERT.clone());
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
}
