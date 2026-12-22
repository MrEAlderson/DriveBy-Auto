package de.marcely.aahook;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import java.util.Arrays;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;
import de.marcely.aahook.assistant.AssistantBridge;
import de.marcely.aahook.assistant.VoiceCommands;
import de.marcely.aahook.headunit.FytMediaLayout;
import de.marcely.aahook.headunit.FytPhoneLayout;
import de.marcely.aahook.hosted.HostedApp;
import de.marcely.aahook.hosted.HostedKeyboard;
import de.marcely.aahook.hosted.HostedToasts;
import de.marcely.aahook.hosted.ProjectionServices;
import de.marcely.aahook.maps.MapsFullLayout;
import de.marcely.aahook.maps.MapsScreenReader;
import de.marcely.aahook.maps.MapsVoice;

/**
 * Makes media apps believe our media browser client is Android Auto (the "gearhead" package),
 * so they expose their full browsable library — exactly what they hand a real car head unit.
 *
 * <p>Two sides:
 * <ul>
 *   <li>In our own app, it sets a process flag so the client declares itself as gearhead.</li>
 *   <li>In each media app, it makes the OS answer as though gearhead (correctly signed, holding
 *       MEDIA_CONTENT_CONTROL) were the caller, so the app's own allowlist check passes.</li>
 * </ul>
 *
 * Nothing here is app-specific beyond two known service names used as a belt-and-suspenders
 * fallback; the identity spoof is generic, so patched builds and other media apps work too.
 */
public class AndroidAutoSpoof implements IXposedHookLoadPackage {

    private static final String TAG = "AAHook";

    public static final String OUR_APP = "de.marcely.testauto";
    static final String GEARHEAD = "com.google.android.projection.gearhead";
    private static final String MEDIA_CONTENT_CONTROL = "android.permission.MEDIA_CONTENT_CONTROL";
    private static final String CAR_SPEED = "com.google.android.gms.permission.CAR_SPEED";

    private static final String MAPS_SERVICE = "com.google.android.apps.gmm.car.GmmCarProjectionService";
    private static final String CAPTURE_VIDEO_OUTPUT = "android.permission.CAPTURE_VIDEO_OUTPUT";
    private static final String BUMBLEBEE = "com.google.android.projection.bumblebee";
    private static final String CAR_UI_ENTRY = "com.google.android.gearhead.appdecor.CarUiEntry";

    /** The Android Auto package names apps probe for; we fabricate both from a Google-signed donor. */
    private static boolean isAndroidAuto(Object name) {
        return GEARHEAD.equals(name) || BUMBLEBEE.equals(name);
    }

    /** Set by this module inside our own app; read by the app to decide whether to spoof. */
    static final String FLAG_PROPERTY = "de.marcely.aahook.active";

    /** Google first-party signing cert donors, in order of preference. The target itself is a last resort. */
    private static final String[] DONORS = {
            "com.google.android.gms",
            "com.google.android.googlequicksearchbox",
            "com.android.vending",
    };

    // Known media browser services, hooked directly as a fallback in case the client-side
    // package spoof does not reach onGetRoot on some ROM/app version.
    private static final String[][] KNOWN_SERVICES = {
            {"com.google.android.apps.youtube.music",
                    "com.google.android.apps.youtube.music.mediabrowser.MusicBrowserService"},
            {"com.spotify.music",
                    "com.spotify.mediabrowserservice.mediabrowserservice.SpotifyMediaBrowserService",
                    "com.spotify.music.service.SpotifyMediaService",
                    "com.spotify.mediabrowserservice.SpotifyMediaBrowserService",
                    "com.spotify.music.mediabrowse.SpotifyMediaBrowserService"},
    };

    @Override
    public void handleLoadPackage(LoadPackageParam lp) {
        if (OUR_APP.equals(lp.packageName)) {
            // Tell our app it may present itself as Android Auto.
            try {
                System.setProperty(FLAG_PROPERTY, "1");
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": could not set flag: " + t);
            }
            return;
        }
        // A patched GmsCore: it only has to take the patched Google app for Google.
        if (de.marcely.aahook.assistant.MicrogGoogleApp.install(lp)) return;
        // Nothing of ours belongs inside a real Android Auto.
        if (isAndroidAuto(lp.packageName)) return;
        // The head unit's own media app is no car app: only its screens in our pane are enlarged.
        if (FytMediaLayout.PACKAGE.equals(lp.packageName)) {
            FytMediaLayout.install();
            return;
        }
        // Nor is its Bluetooth phone.
        if (FytPhoneLayout.PACKAGE.equals(lp.packageName)) {
            FytPhoneLayout.install();
            return;
        }
        // Both media apps and projection apps (Maps, ...) must see us as Android Auto; the latter also
        // probe that it is installed.
        HostedApp.watchBindings();
        java.util.List<String> projection = projectionServices(lp);
        // Only the app itself: others are loaded into its process too (the WebView, for one).
        if (lp.isFirstApplication && projection.isEmpty() && !AssistantBridge.isGoogleApp(lp.packageName)) {
            mayBeMediaApp = true;
        }
        tellsAssistant = !projection.isEmpty() && !AssistantBridge.isGoogleApp(lp.packageName);
        installIdentitySpoof(lp);
        // The Google app's assistant: its car callbacks come to our app.
        AssistantBridge.install(lp, new AssistantBridge.RealAa() {
            @Override public boolean installed() { return realAaInstalled(); }
        });
        // Where this is a voice assistant, its commands may be meant for a car screen of ours.
        VoiceCommands.install();
        if (!projection.isEmpty()) {
            // A car screen we can host: clear the CAPTURE_VIDEO_OUTPUT wall for our app's uid, and
            // stand in for the Android Auto parts it loads when the real one is absent.
            installProjectionPermission(lp);
            installServiceInterception(lp);
            if (!AssistantBridge.isGoogleApp(lp.packageName)) {
                MapsFullLayout.installWhenHosted(lp.appInfo.sourceDir, lp.classLoader, projection);
                MapsScreenReader.install(lp.packageName);
            }
        } else {
            installOnGetRootFallback(lp);
            HostedToasts.install();
        }
    }

    // ---------------------------------------------------------------- Maps projection permission

    /**
     * The projection services the app declares (none for most apps). The stock Maps class name is a
     * fallback for when the manifest can't be read: a patched build renames the package, not the class.
     */
    private static java.util.List<String> projectionServices(LoadPackageParam lp) {
        java.util.List<String> services = ProjectionServices.of(lp.packageName);
        if (services.isEmpty() && XposedHelpers.findClassIfExists(MAPS_SERVICE, lp.classLoader) != null) {
            services = java.util.Collections.singletonList(MAPS_SERVICE);
        }
        return services;
    }

    /**
     * Stands in for gearhead's car-startup service (com.google.android.gms.car.startup.IStartup).
     * An app's embedded gms-car client binds it to reach the car service ({@link de.marcely.aahook.gearhead.CarService}),
     * which with no Android Auto installed would never answer. The binder is local to the app's own
     * process and is handed straight to the client's ServiceConnection: nothing is published to
     * other processes. Skipped when the real Android Auto is installed.
     */
    private void installServiceInterception(final LoadPackageParam lp) {
        final Class<?> ctxImpl = XposedHelpers.findClassIfExists("android.app.ContextImpl", lp.classLoader);
        if (ctxImpl == null) return;

        // bindService(Intent, ServiceConnection, int): stand in for the gearhead startup service.
        hook(ctxImpl, "bindService", android.content.Intent.class,
                android.content.ServiceConnection.class, int.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                final android.content.Intent intent = (android.content.Intent) p.args[0];
                final android.content.ComponentName cn = intent == null ? null : intent.getComponent();
                if (cn != null && cn.getClassName().contains("Startup")
                        && GEARHEAD.equals(cn.getPackageName()) && (!realAaInstalled() || assistantSession(lp))) {
                    final android.content.ServiceConnection conn = (android.content.ServiceConnection) p.args[1];
                    final android.os.IBinder binder = new de.marcely.aahook.gearhead.StartupBinder();
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                        @Override public void run() { conn.onServiceConnected(cn, binder); }
                    });
                    p.setResult(true);
                }
            }
        });
    }

    /** Our app's uid as seen inside the app's process, resolved lazily on the first matching check. */
    private volatile int ourUidCache = -1;

    /**
     * A projection app checks, inside its own process and on every projection transaction, that the
     * host binding its `ICarProjection` service holds CAPTURE_VIDEO_OUTPUT (a signature permission an
     * ordinary app can't hold). We grant that one check, only for our app's uid and only for that
     * permission. Every other caller and permission is untouched.
     */
    private void installProjectionPermission(final LoadPackageParam lp) {
        final Class<?> ctxImpl = XposedHelpers.findClassIfExists("android.app.ContextImpl", lp.classLoader);
        if (ctxImpl == null) return;

        // checkCallingPermission(String) → GRANTED when the IPC caller is us and the perm is ours.
        hook(ctxImpl, "checkCallingPermission", String.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (CAPTURE_VIDEO_OUTPUT.equals(p.args[0]) && isOurHost(p.thisObject, Binder.getCallingUid())) {
                    p.setResult(PackageManager.PERMISSION_GRANTED);
                }
            }
        });
        hook(ctxImpl, "checkCallingOrSelfPermission", String.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (CAPTURE_VIDEO_OUTPUT.equals(p.args[0]) && isOurHost(p.thisObject, Binder.getCallingUid())) {
                    p.setResult(PackageManager.PERMISSION_GRANTED);
                }
            }
        });
        // checkPermission(perm, pid, uid) → GRANTED when asked about our uid and our permission.
        hook(ctxImpl, "checkPermission", String.class, int.class, int.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (CAPTURE_VIDEO_OUTPUT.equals(p.args[0]) && isOurHost(p.thisObject, (Integer) p.args[2])) {
                    p.setResult(PackageManager.PERMISSION_GRANTED);
                }
            }
        });
        // Maps' own CAR_SPEED check: a permission Android Auto defines, so without it nothing can grant
        // it (and a renamed copy of Maps doesn't ask for it). Lacking it, Maps answers our "Android
        // Auto started" (MapsNavigation in the app) with a screen asking for permission, also while it
        // runs on its own screen. Not where the real Android Auto is: there it is its to grant. We have
        // no car speed to give either way; Maps' sensor requests get empty answers.
        hook(ctxImpl, "checkPermission", String.class, int.class, int.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (CAR_SPEED.equals(p.args[0]) && (Integer) p.args[2] == android.os.Process.myUid()
                        && !realAaInstalled()) {
                    p.setResult(PackageManager.PERMISSION_GRANTED);
                }
            }
        });

        // enforceCallingPermission(perm, msg) → don't throw when it's us asking for our permission.
        hook(ctxImpl, "enforceCallingPermission", String.class, String.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (CAPTURE_VIDEO_OUTPUT.equals(p.args[0]) && isOurHost(p.thisObject, Binder.getCallingUid())) {
                    p.setResult(null);
                }
            }
        });

        // createPackageContext(gearhead/bumblebee): Maps uses this context for the SDK's resources AND
        // classloader. Maps bundles the whole gearhead_sdk_* resource set itself, so redirect to Maps'
        // OWN package: real resources, and its classloader (where our loadClass hook supplies CarUiEntry).
        hook(ctxImpl, "createPackageContext", String.class, int.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!isAndroidAuto(p.args[0])) return;
                android.content.Context ctx = (android.content.Context) p.thisObject;
                if (isReallyInstalled(ctx.getPackageManager(), (String) p.args[0])) return; // real AA: let it load
                p.args[0] = ctx.getPackageName(); // Maps itself
            }
        });

        // Resources.getIdentifier for gearhead_sdk_* names: Maps bundles these resources under its OWN
        // package, but looks them up under the SDK package name (→ 0). Retry under the real package.
        // The retry is itself a getIdentifier call, which must not come back through this hook.
        final ThreadLocal<Boolean> retrying = new ThreadLocal<>();
        hook(android.content.res.Resources.class, "getIdentifier",
                String.class, String.class, String.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Integer res = (Integer) p.getResult();
                String name = (String) p.args[0];
                if ((res != null && res != 0) || name == null || !name.startsWith("gearhead_sdk")
                        || retrying.get() != null || realAaInstalled()) return;
                retrying.set(Boolean.TRUE);
                try {
                    int id = ((android.content.res.Resources) p.thisObject)
                            .getIdentifier(name, (String) p.args[1], lp.packageName);
                    // What the app doesn't bundle either comes from our own small table.
                    if (id == 0) id = de.marcely.aahook.gearhead.SdkResources.idOf(name);
                    if (id != 0) p.setResult(id);
                } catch (Throwable ignored) {
                } finally {
                    retrying.remove();
                }
            }
        });

        // ClassLoader.loadClass("…appdecor.CarUiEntry"): Maps loads gearhead's car-UI SDK entry class
        // here. We supply our own reimplementation ([de.marcely.aahook.gearhead.CarUiEntryImpl]).
        hook(ClassLoader.class, "loadClass", String.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                // With the real Android Auto installed, Maps loads the genuine SDK from it.
                if (CAR_UI_ENTRY.equals(p.args[0]) && !realAaInstalled()) {
                    Class<?> c = de.marcely.aahook.gearhead.CarUiEntryImpl.class;
                    XposedBridge.log(TAG + ": supplying CarUiEntry, ctors=" + c.getConstructors().length);
                    p.setResult(c);
                }
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                // The genuine one too: its voice search reaches nobody while we host Maps.
                if (CAR_UI_ENTRY.equals(p.args[0]) && p.getResult() instanceof Class) {
                    MapsVoice.hook((Class<?>) p.getResult());
                }
            }
        });
        de.marcely.aahook.gearhead.SdkResources.installGetters();
        HostedKeyboard.install();
        XposedBridge.log(TAG + ": projection permission + CarUiEntry hooks installed in Maps");
    }

    /**
     * [isOurApp] for the caller of a projection transaction, noting who the host is now. A host
     * that binds again is not always announced to the service, but each of its calls is checked.
     */
    private boolean isOurHost(Object context, int uid) {
        boolean ours = isOurApp(context, uid);
        // The app asking about itself says nothing about its host.
        if (uid != android.os.Process.myUid()) {
            HostedApp.set(ours ? android.app.AndroidAppHelper.currentApplication() : null);
        }
        return ours;
    }

    /** True if [uid]'s packages include our app. Resolved via the live Context and cached. */
    private boolean isOurApp(Object context, int uid) {
        if (uid == ourUidCache) return true;
        if (!(context instanceof android.content.Context)) return false;
        return isOurUid(((android.content.Context) context).getPackageManager(), uid);
    }

    /** True if [uid] is our app's; remembers it. */
    private boolean isOurUid(PackageManager pm, int uid) {
        if (uid == ourUidCache) return true;
        try {
            String[] pkgs = pm.getPackagesForUid(uid);
            // Where our getPackagesForUid hook is installed, our name has already been swapped for
            // gearhead in this result; the hook noted our uid before doing so.
            if (uid == ourUidCache) return true;
            if (contains(pkgs, OUR_APP)) {
                ourUidCache = uid;
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ---------------------------------------------------------------- the patched Google app

    /** This process is a map's with a car screen, which has something to tell the assistant. */
    private volatile boolean tellsAssistant;
    /** This process is an ordinary app's, so possibly a media app's. */
    private volatile boolean mayBeMediaApp;
    /** The patched Google app whose onGetRoot call is being answered on this thread. */
    private final ThreadLocal<Integer> rootClient = new ThreadLocal<>();

    /**
     * Whether [name] is a patched Google app that a media app is to take for Android Auto. The
     * assistant plays music by asking the media app itself, which only listens to callers it knows
     * by name and key: a patched copy has neither. Like our own app it gets Android Auto's, which
     * every media app with a car library accepts. Not where a real Android Auto is installed.
     */
    private boolean isStandIn(Object name) {
        return mayBeMediaApp && name instanceof String && AssistantBridge.isGoogleApp((String) name)
                && !AssistantBridge.isStockGoogleApp((String) name) && !realAaInstalled();
    }

    /** [isStandIn] for the packages of [uid]; never for the app asking about itself. */
    private boolean isStandIn(String[] pkgs, int uid) {
        if (!mayBeMediaApp || pkgs == null || uid == android.os.Process.myUid()) return false;
        for (String pkg : pkgs) if (isStandIn(pkg)) return true;
        return false;
    }

    private boolean isStandInUid(PackageManager pm, int uid) {
        if (!mayBeMediaApp) return false;
        try {
            // Its own name stays in the list ([getPackagesForUid] below).
            return isStandIn(pm.getPackagesForUid(uid), uid);
        } catch (Throwable t) {
            return false;
        }
    }

    // ---------------------------------------------------------------- identity spoof (target side)

    private void installIdentitySpoof(final LoadPackageParam lp) {
        final Class<?> apm = XposedHelpers.findClassIfExists(
                "android.app.ApplicationPackageManager", lp.classLoader);
        if (apm == null) return;

        // getPackageInfo(String, int): fabricate Android Auto (gearhead/bumblebee) from a Google-signed donor.
        hook(apm, "getPackageInfo", String.class, int.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!isAndroidAuto(p.args[0])) return;
                PackageInfo pi = fabricateAa((PackageManager) p.thisObject, (String) p.args[0], (Integer) p.args[1]);
                if (pi != null) p.setResult(pi);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!isAndroidAuto(p.args[0])) return;
                Object res = p.getResult();
                if (res instanceof PackageInfo) {
                    PackageInfo pi = (PackageInfo) res;
                    if (pi.applicationInfo != null) adoptCallerUid((PackageManager) p.thisObject, pi.applicationInfo);
                }
            }
        });

        // getApplicationInfo(String, int): make Android Auto "exist".
        hook(apm, "getApplicationInfo", String.class, int.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!isAndroidAuto(p.args[0])) return;
                ApplicationInfo ai = fabricateAaApp((PackageManager) p.thisObject, (String) p.args[0], (Integer) p.args[1]);
                if (ai != null) p.setResult(ai);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!isAndroidAuto(p.args[0])) return;
                Object res = p.getResult();
                if (res instanceof ApplicationInfo) {
                    adoptCallerUid((PackageManager) p.thisObject, (ApplicationInfo) res);
                }
            }
        });

        // getPackageUid(String, int): return a valid uid for Android Auto so lookups don't throw.
        hook(apm, "getPackageUid", String.class, int.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!isAndroidAuto(p.args[0])) return;
                if (isReallyInstalled((PackageManager) p.thisObject, (String) p.args[0])) return;
                int uid = donorUid((PackageManager) p.thisObject);
                if (uid >= 0) p.setResult(uid);
            }
        });

        // API 33+ flags overloads: getPackageInfo/getApplicationInfo/getPackageUid taking a *Flags object.
        hookFlagsOverload(apm, lp.classLoader, "getPackageInfo", "PackageInfoFlags");
        hookFlagsOverload(apm, lp.classLoader, "getApplicationInfo", "ApplicationInfoFlags");
        hookFlagsOverload(apm, lp.classLoader, "getPackageUid", "PackageInfoFlags");

        // getPackagesForUid(int): report our uid AS gearhead. We replace our own package name with
        // gearhead rather than just adding it, so callers that resolve our uid to a package (e.g. a
        // media app's per-request browse identity) see Android Auto, not us — otherwise the first
        // allow-list check (by the connect package name) passes but a later one (by resolved uid)
        // rejects "de.marcely.testauto".
        hook(apm, "getPackagesForUid", int.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                String[] pkgs = (String[]) p.getResult();
                if (pkgs == null) return;
                if (!contains(pkgs, OUR_APP)) {
                    if (contains(pkgs, GEARHEAD) || !isStandIn(pkgs, (Integer) p.args[0])) return;
                    // Its own name stays, last: it connects under that one, and the system checks it.
                    String[] named = new String[pkgs.length + 1];
                    named[0] = GEARHEAD;
                    System.arraycopy(pkgs, 0, named, 1, pkgs.length);
                    p.setResult(named);
                    return;
                }
                ourUidCache = (Integer) p.args[0];
                java.util.List<String> out = new java.util.ArrayList<>(pkgs.length + 1);
                out.add(GEARHEAD);
                // Maps' navigation provider takes the first Android Auto name whose package passes
                // its signature check, the fabricated bumblebee before gearhead, and wants the
                // caller to own that one. So our uid has both names, gearhead first.
                if (!realAaInstalled()) out.add(BUMBLEBEE);
                for (String pkg : pkgs) {
                    if (!OUR_APP.equals(pkg) && !isAndroidAuto(pkg)) out.add(pkg);
                }
                // Maps tells the Google app alone about the navigation: our app asks for it (MapState).
                // Maps checks that one's key as well, which is Google's own app's.
                if (tellsAssistant && !realAaInstalled()) out.add(AssistantBridge.STOCK_GOOGLE_APP);
                p.setResult(out.toArray(new String[0]));
            }
        });

        // getNameForUid(int): report our uid as gearhead.
        hook(apm, "getNameForUid", int.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (OUR_APP.equals(p.getResult()) || (Integer) p.args[0] != android.os.Process.myUid()
                        && isStandIn(p.getResult())) p.setResult(GEARHEAD);
            }
        });

        // checkPermission(perm, pkg): grant MEDIA_CONTENT_CONTROL to gearhead / our app.
        hook(apm, "checkPermission", String.class, String.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (MEDIA_CONTENT_CONTROL.equals(p.args[0])
                        && (OUR_APP.equals(p.args[1])
                        || GEARHEAD.equals(p.args[1]) && !realAaInstalled())) {
                    p.setResult(PackageManager.PERMISSION_GRANTED);
                }
            }
        });

        // hasSigningCertificate(pkg|uid, cert, type): apps check their car host's key with this
        // (not only via PackageInfo), so answer for the fabricated Android Auto / our uid too.
        hook(apm, "hasSigningCertificate", String.class, byte[].class, int.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!isAndroidAuto(p.args[0])) return;
                if (isReallyInstalled((PackageManager) p.thisObject, (String) p.args[0])) return;
                if (AaCertificate.matches((byte[]) p.args[1], (Integer) p.args[2])) p.setResult(true);
            }
        });
        hook(apm, "hasSigningCertificate", int.class, byte[].class, int.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (realAaInstalled()) return;
                PackageManager pm = (PackageManager) p.thisObject;
                int uid = (Integer) p.args[0];
                if ((isOurUid(pm, uid) || isStandInUid(pm, uid))
                        && AaCertificate.matches((byte[]) p.args[1], (Integer) p.args[2])) {
                    p.setResult(true);
                }
            }
        });

        installControllerIdentitySpoof(lp);
        installUriGrantForwarding(lp);
        AaCertificate.selfCheck(lp.packageName);

        XposedBridge.log(TAG + ": identity spoof installed in " + lp.packageName);
    }

    /**
     * Makes a media app see our media-session controller as Android Auto. Our app must register its
     * MediaController under its real package (the platform rejects a controller whose package does
     * not belong to the caller's uid), so when the app resolves the controller's package for its
     * playback allow-list — e.g. Spotify, which only lets Android Auto control it — it reads our
     * real name. We rewrite that one lookup: RemoteUserInfo.getPackageName() reports Android Auto
     * for our app. The browse-side package spoof already covers library access.
     */
    private void installControllerIdentitySpoof(final LoadPackageParam lp) {
        XC_MethodHook asGearhead = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (OUR_APP.equals(p.getResult()) || isStandIn(p.getResult())) p.setResult(GEARHEAD);
            }
        };
        // Framework (API 28+) and the androidx.media support-lib wrapper apps bundle.
        Class<?> fwInfo = XposedHelpers.findClassIfExists(
                "android.media.session.MediaSessionManager$RemoteUserInfo", lp.classLoader);
        if (fwInfo != null) hook(fwInfo, "getPackageName", asGearhead);
        Class<?> comptInfo = XposedHelpers.findClassIfExists(
                "androidx.media.MediaSessionManager$RemoteUserInfo", lp.classLoader);
        if (comptInfo != null) hook(comptInfo, "getPackageName", asGearhead);
    }

    /**
     * Templated car apps serve their pictures from non-exported providers (Spotify's
     * CalImageProvider) and grant the host read access by package name. We are that host, but the
     * app was told it is Android Auto, so repeat each such grant for our own package.
     */
    private void installUriGrantForwarding(final LoadPackageParam lp) {
        final Class<?> ctxImpl = XposedHelpers.findClassIfExists("android.app.ContextImpl", lp.classLoader);
        if (ctxImpl == null) return;
        hook(ctxImpl, "grantUriPermission", String.class, android.net.Uri.class, int.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!isAndroidAuto(p.args[0])) return;
                try {
                    ((android.content.Context) p.thisObject).grantUriPermission(
                            OUR_APP, (android.net.Uri) p.args[1], (Integer) p.args[2]);
                } catch (Throwable t) {
                    XposedBridge.log(TAG + ": could not forward a uri grant: " + t);
                }
            }
        });
    }

    /** Really-installed Android Auto packages,resolved once (so we never shadow a real one). */
    private volatile java.util.Set<String> realAaCache = null;

    private boolean isReallyInstalled(PackageManager pm, String name) {
        java.util.Set<String> set = realAaCache;
        if (set == null) {
            set = new java.util.HashSet<>();
            try {
                java.util.List<PackageInfo> installed = pm.getInstalledPackages(0);
                for (PackageInfo pi : installed) {
                    if (isAndroidAuto(pi.packageName)) set.add(pi.packageName);
                }
                // Only a look that worked is remembered; otherwise the next caller looks again.
                // (There is no device without any package.)
                if (!installed.isEmpty()) realAaCache = set;
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": can't look for Android Auto: " + t);
            }
        }
        // With the real Android Auto (gearhead) installed, fabricate NO Android Auto package at all:
        // Maps picks the first AA host whose package validates, so a fabricated bumblebee would win
        // and be redirected to Maps itself (no CarUiEntry there).
        return set.contains(name) || set.contains(GEARHEAD);
    }

    /** In the Google app: a session of our assistant is under way, so its car is ours. */
    private boolean assistantSession(LoadPackageParam lp) {
        return AssistantBridge.isGoogleApp(lp.packageName) && AssistantBridge.ours(new AssistantBridge.RealAa() {
            @Override public boolean installed() { return true; }
        });
    }

    /**
     * True when the real Android Auto app (gearhead) is installed. Then Maps must use its genuine
     * CarUiEntry SDK and car-startup service; our stand-ins only exist for when it is absent.
     */
    private boolean realAaInstalled() {
        try {
            android.app.Application app = android.app.AndroidAppHelper.currentApplication();
            if (app != null) return isReallyInstalled(app.getPackageManager(), GEARHEAD);
        } catch (Throwable ignored) {
        }
        java.util.Set<String> set = realAaCache;
        return set != null && set.contains(GEARHEAD);
    }

    /** Clone a Google-signed package's PackageInfo and relabel it as [name] (an Android Auto package). */
    private PackageInfo fabricateAa(PackageManager pm, String name, int flags) {
        if (isReallyInstalled(pm, name)) return null; // a real Android Auto is present; use it
        for (String donor : donors()) {
            try {
                PackageInfo pi = pm.getPackageInfo(donor, flags);
                pi.packageName = name;
                if (pi.applicationInfo != null) {
                    pi.applicationInfo.packageName = name;
                    adoptCallerUid(pm, pi.applicationInfo);
                }
                AaCertificate.apply(pi);
                // If the caller inspects requested permissions, make it hold MEDIA_CONTENT_CONTROL.
                if ((flags & PackageManager.GET_PERMISSIONS) != 0) {
                    grantMediaPermission(pi);
                }
                return pi;
            } catch (Throwable ignored) {
                // Donor not visible/installed here; try the next.
            }
        }
        XposedBridge.log(TAG + ": no Google donor visible to fabricate " + name);
        return null;
    }

    /**
     * Hooks an API-33 flags overload (e.g. `getPackageInfo(String, PackageManager.PackageInfoFlags)`),
     * cloning a Google donor's result for an Android Auto package by calling the same overload.
     */
    private void hookFlagsOverload(Class<?> apm, ClassLoader cl, final String method, String flagsSimpleName) {
        final Class<?> flagsCls = XposedHelpers.findClassIfExists(
                "android.content.pm.PackageManager$" + flagsSimpleName, cl);
        if (flagsCls == null) return;
        hook(apm, method, String.class, flagsCls, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!isAndroidAuto(p.args[0])) return;
                PackageManager pm = (PackageManager) p.thisObject;
                if (isReallyInstalled(pm, (String) p.args[0])) return; // real Android Auto: use it
                for (String donor : donors()) {
                    try {
                        Object result = XposedHelpers.callMethod(pm, method, donor, p.args[1]);
                        relabelAa(pm, result, (String) p.args[0]);
                        p.setResult(result);
                        return;
                    } catch (Throwable ignored) {
                    }
                }
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!isAndroidAuto(p.args[0])) return;
                Object res = p.getResult();
                if (res instanceof PackageInfo && ((PackageInfo) res).applicationInfo != null) {
                    adoptCallerUid((PackageManager) p.thisObject, ((PackageInfo) res).applicationInfo);
                } else if (res instanceof ApplicationInfo) {
                    adoptCallerUid((PackageManager) p.thisObject, (ApplicationInfo) res);
                }
            }
        });
    }

    /**
     * Car App Library apps validate their host (HostValidator): the package named in the handshake
     * (gearhead) must be Google-signed AND its applicationInfo.uid must equal the binder caller's uid.
     * When our app is the one calling, give Android Auto (fabricated or real) our uid so both checks
     * hold. A real one keeps its own uid otherwise, or it could no longer connect to the app.
     */
    private void adoptCallerUid(PackageManager pm, ApplicationInfo ai) {
        // A media library is asked for on the main thread, where the caller can't be told any more.
        Integer client = rootClient.get();
        if (client != null) {
            ai.uid = client;
            return;
        }
        int caller = Binder.getCallingUid();
        if (caller == android.os.Process.myUid()) {
            // Below Android 10 our hosting can't be told apart here.
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q
                    && HostedApp.get() == null && !HostedApp.carAppHosted()
                    && isReallyInstalled(pm, GEARHEAD)) {
                return;
            }
            // Not inside an IPC (newer car-app libraries validate on their main thread): use our
            // uid as learned from earlier lookups, which is what the validator compares against.
            if (ourUidCache <= 0) {
                // Our app binds this app's car service, which makes it visible here.
                try { ourUidCache = pm.getPackageUid(OUR_APP, 0); } catch (Throwable ignored) { }
            }
            if (ourUidCache > 0) ai.uid = ourUidCache;
            return;
        }
        if (isOurUid(pm, caller) || isStandInUid(pm, caller)) ai.uid = caller;
    }

    /** Relabels a fabricated PackageInfo/ApplicationInfo (or passes an Integer uid through). */
    private void relabelAa(PackageManager pm, Object result, String name) {
        if (result instanceof PackageInfo) {
            PackageInfo pi = (PackageInfo) result;
            pi.packageName = name;
            if (pi.applicationInfo != null) {
                pi.applicationInfo.packageName = name;
                adoptCallerUid(pm, pi.applicationInfo);
            }
            AaCertificate.apply(pi);
        } else if (result instanceof ApplicationInfo) {
            ((ApplicationInfo) result).packageName = name;
        }
        // An Integer (getPackageUid) needs no relabel.
    }

    /**
     * The packages to clone a fabricated Android Auto from: the Google ones, then the app itself.
     * Devices without Google services (or apps that cannot see them) still have the app's own
     * package; its certificate is replaced by Android Auto's anyway ([AaCertificate]).
     */
    private static String[] donors() {
        String own = null;
        try {
            own = android.app.AndroidAppHelper.currentPackageName();
        } catch (Throwable ignored) {
        }
        if (own == null || own.isEmpty() || isAndroidAuto(own)) return DONORS;
        String[] all = Arrays.copyOf(DONORS, DONORS.length + 1);
        all[DONORS.length] = own;
        return all;
    }

    private int donorUid(PackageManager pm) {
        for (String donor : donors()) {
            try {
                return pm.getApplicationInfo(donor, 0).uid;
            } catch (Throwable ignored) {
            }
        }
        return -1;
    }

    private ApplicationInfo fabricateAaApp(PackageManager pm, String name, int flags) {
        if (isReallyInstalled(pm, name)) return null; // a real Android Auto is present; use it
        for (String donor : donors()) {
            try {
                ApplicationInfo ai = pm.getApplicationInfo(donor, flags);
                ai.packageName = name;
                return ai;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private void grantMediaPermission(PackageInfo pi) {
        String[] reqs = pi.requestedPermissions;
        if (reqs != null && contains(reqs, MEDIA_CONTENT_CONTROL)) return;
        int n = reqs == null ? 0 : reqs.length;
        String[] outReqs = Arrays.copyOf(reqs == null ? new String[0] : reqs, n + 1);
        outReqs[n] = MEDIA_CONTENT_CONTROL;
        pi.requestedPermissions = outReqs;
        int[] flagsArr = pi.requestedPermissionsFlags;
        int[] outFlags = Arrays.copyOf(flagsArr == null ? new int[0] : flagsArr, n + 1);
        outFlags[n] = PackageInfo.REQUESTED_PERMISSION_GRANTED;
        pi.requestedPermissionsFlags = outFlags;
    }

    // ---------------------------------------------------------------- onGetRoot fallback

    private final java.util.Set<java.lang.reflect.Method> hookedOnGetRootMethods =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private void hookOnGetRootOnClass(Class<?> cls, final String packageName) {
        if (cls == null) return;
        java.lang.reflect.Method method = findConcreteOnGetRootMethod(cls);
        if (method != null && hookedOnGetRootMethods.add(method)) {
            try {
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        if (p.args == null || p.args.length < 2 || GEARHEAD.equals(p.args[0])) return;
                        if (isOurClient(p.thisObject, p.args[0], p.args[1])) {
                            p.args[0] = GEARHEAD;
                        } else if (isStandIn(p.args[0]) && p.args[1] instanceof Integer) {
                            p.setObjectExtra("client", p.args[0]);
                            rootClient.set((Integer) p.args[1]);
                            p.args[0] = GEARHEAD;
                        }
                    }
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        Object client = p.getObjectExtra("client");
                        if (client == null) return;
                        rootClient.remove();
                        XposedBridge.log(TAG + ": " + packageName + (p.hasThrowable() || p.getResult() == null
                                ? " refused " : " let in ") + client + " as Android Auto");
                    }
                });
                XposedBridge.log(TAG + ": onGetRoot fallback hooked on " + method.getDeclaringClass().getName() + " for " + packageName);
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": onGetRoot hook failed on " + cls.getName() + " for " + packageName + ": " + t);
            }
        }
    }

    /**
     * Whether an onGetRoot call comes from our app. Everyone else (the system's media controls,
     * Bluetooth, a head unit's launcher) must reach the media app under their own names.
     */
    private boolean isOurClient(Object service, Object clientPackage, Object clientUid) {
        if (OUR_APP.equals(clientPackage)) return true;
        return clientUid instanceof Integer && service instanceof android.content.Context
                && isOurUid(((android.content.Context) service).getPackageManager(), (Integer) clientUid);
    }

    private void installOnGetRootFallback(final LoadPackageParam lp) {
        // 1. Static attempt for known service classes
        for (String[] svc : KNOWN_SERVICES) {
            if (!svc[0].equals(lp.packageName)) continue;
            for (int i = 1; i < svc.length; i++) {
                Class<?> cls = XposedHelpers.findClassIfExists(svc[i], lp.classLoader);
                if (cls != null) {
                    hookOnGetRootOnClass(cls, lp.packageName);
                }
            }
        }

        // 2. Dynamic hook on MediaBrowserService / MediaBrowserServiceCompat onCreate.
        // Catches any media service class at runtime when instantiated (even obfuscated or renamed classes).
        XC_MethodHook serviceOnCreateHook = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.thisObject != null) {
                    hookOnGetRootOnClass(p.thisObject.getClass(), lp.packageName);
                }
            }
        };

        Class<?> compatCls = XposedHelpers.findClassIfExists("androidx.media.MediaBrowserServiceCompat", lp.classLoader);
        if (compatCls != null) {
            try {
                XposedHelpers.findAndHookMethod(compatCls, "onCreate", serviceOnCreateHook);
            } catch (Throwable ignored) {}
            hookOnGetRootOnClass(compatCls, lp.packageName);
        }

        Class<?> frameworkCls = XposedHelpers.findClassIfExists("android.service.media.MediaBrowserService", lp.classLoader);
        if (frameworkCls != null) {
            try {
                XposedHelpers.findAndHookMethod(frameworkCls, "onCreate", serviceOnCreateHook);
            } catch (Throwable ignored) {}
            hookOnGetRootOnClass(frameworkCls, lp.packageName);
        }
    }

    private java.lang.reflect.Method findConcreteOnGetRootMethod(Class<?> cls) {
        Class<?> current = cls;
        while (current != null && current != Object.class) {
            java.lang.reflect.Method[] methods = null;
            try {
                methods = current.getDeclaredMethods();
            } catch (Throwable ignored) {
            }
            if (methods != null) {
                for (java.lang.reflect.Method m : methods) {
                    try {
                        if ("onGetRoot".equalsIgnoreCase(m.getName()) && !java.lang.reflect.Modifier.isAbstract(m.getModifiers())) {
                            Class<?>[] types = m.getParameterTypes();
                            if (types.length == 3 && "java.lang.String".equals(types[0].getName())) {
                                return m;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            try {
                current = current.getSuperclass();
            } catch (Throwable t) {
                break;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- helpers

    private void hook(Class<?> cls, String method, Object... paramsAndCb) {
        try {
            XposedHelpers.findAndHookMethod(cls, method, paramsAndCb);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook " + method + " failed: " + t);
        }
    }

    private static boolean contains(String[] arr, String v) {
        if (arr == null) return false;
        for (String s : arr) if (v.equals(s)) return true;
        return false;
    }
}
