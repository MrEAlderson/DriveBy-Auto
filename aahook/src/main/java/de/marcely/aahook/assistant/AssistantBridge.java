package de.marcely.aahook.assistant;

import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;
import de.marcely.aahook.AndroidAutoSpoof;

/**
 * Stands in for Android Auto in the Google app's assistant. When the assistant of the Google app
 * has something to tell the car, it binds gearhead's `CarAssistantCallbacksService`; with no
 * Android Auto installed that goes to our app's service of the same job instead. Nothing happens
 * where a real Android Auto is installed.
 */
public final class AssistantBridge {

    static final String GOOGLE_APP = "com.google.android.googlequicksearchbox";

    /** Google's own app or a patched copy named after it (Morphe adds ".morphe"). */
    public static boolean isGoogleApp(String pkg) {
        return GOOGLE_APP.equals(pkg) || pkg != null && pkg.startsWith(GOOGLE_APP + ".");
    }
    private static final String GEARHEAD = "com.google.android.projection.gearhead";
    private static final String CALLBACKS = "CarAssistantCallbacksService";
    private static final String OUR_SERVICE = AndroidAutoSpoof.OUR_APP + ".assistant.CarAssistantCallbacksService";

    private AssistantBridge() { }

    /** Whether a real Android Auto is installed, asked each time. */
    public interface RealAa { boolean installed(); }

    public static void install(LoadPackageParam lp, final RealAa realAa) {
        if (!isGoogleApp(lp.packageName)) return;
        Class<?> ctxImpl = XposedHelpers.findClassIfExists("android.app.ContextImpl", lp.classLoader);
        if (ctxImpl == null) return;
        XC_MethodHook redirect = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (p.args.length == 0 || !(p.args[0] instanceof Intent) || !ours(realAa)) return;
                    Intent intent = (Intent) p.args[0];
                    ComponentName cn = intent.getComponent();
                    if (cn != null && GEARHEAD.equals(cn.getPackageName()) && cn.getClassName().endsWith(CALLBACKS)) {
                        intent.setComponent(new ComponentName(AndroidAutoSpoof.OUR_APP, OUR_SERVICE));
                        XposedBridge.log("AAHook: the assistant's car callbacks go to our app");
                    }
                } catch (Throwable t) {
                    XposedBridge.log("AAHook: assistant redirect: " + t);
                }
            }
        };
        listenThroughOurMicrophone(realAa);
        openOursOnHotword();
        seeOurMediaSessions(ctxImpl);
        PhoneActionHooks.install(realAa);
        ClockHooks.install(lp.classLoader, realAa);
        for (String name : new String[] {"bindService", "bindServiceAsUser", "bindIsolatedService"}) {
            XposedBridge.hookAllMethods(ctxImpl, name, redirect);
        }
    }

    private static final Uri OUR_SESSION = Uri.parse("content://" + AndroidAutoSpoof.OUR_APP + ".assistant.mic");
    private static volatile long askedAt;
    private static volatile boolean running;

    /**
     * Whether the Google app's car is ours: always where no real Android Auto is installed,
     * otherwise only while a session of our app is under way (our app says so).
     */
    public static boolean ours(RealAa realAa) {
        if (!realAa.installed()) return true;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - askedAt < 1000) return running;
        boolean answer = false;
        try {
            android.app.Application app = android.app.AndroidAppHelper.currentApplication();
            Bundle session = app == null ? null : app.getContentResolver().call(OUR_SESSION, "session", null, null);
            answer = session != null && session.getBoolean("running");
        } catch (Throwable ignored) {
            // our app is not there or not ours to ask
        }
        running = answer;
        askedAt = now;
        return answer;
    }

    /**
     * "Hey Google": the Google app, as the phone's assistant, shows its session itself. Where our
     * app asks for it, our car style assistant opens instead; our app hands over the way to open it.
     */
    private static void openOursOnHotword() {
        XposedBridge.hookAllMethods(android.service.voice.VoiceInteractionService.class, "showSession", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    android.content.Context ctx = (android.content.Context) p.thisObject;
                    Bundle answer = ctx.getContentResolver().call(OUR_SESSION, "hotword", null, null);
                    android.app.PendingIntent start = answer == null ? null : answer.getParcelable("start");
                    if (start == null) return;
                    Bundle options = null;
                    if (android.os.Build.VERSION.SDK_INT >= 34) {
                        // The Google app, as the assistant, may open screens from the background: let ours use that.
                        options = android.app.ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                                android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle();
                    }
                    start.send(ctx, 0, null, null, null, null, options);
                    p.setResult(null);
                } catch (Throwable t) {
                    XposedBridge.log("AAHook: hotword to our assistant: " + t);
                }
            }
        });
    }

    private static final String GEARHEAD_MIC = "com.google.android.projection.gearhead.provider";

    /**
     * Gemini in the car reads the car's microphone at Android Auto's address, whatever the session
     * names: during our session that is our app's microphone.
     */
    private static void listenThroughOurMicrophone(final RealAa realAa) {
        XC_MethodHook reroute = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args.length == 0 || !(p.args[0] instanceof Uri)) return;
                Uri uri = (Uri) p.args[0];
                if (!GEARHEAD_MIC.equals(uri.getAuthority()) || !ours(realAa)) return;
                p.args[0] = OUR_SESSION.buildUpon().path("mic").build();
            }
        };
        for (String name : new String[] {"openAssetFileDescriptor", "openTypedAssetFileDescriptor", "openFileDescriptor", "openInputStream"}) {
            XposedBridge.hookAllMethods(android.content.ContentResolver.class, name, reroute);
        }
    }

    private static final String MEDIA_CONTENT_CONTROL = "android.permission.MEDIA_CONTENT_CONTROL";
    private static volatile long mediaAskedAt;
    private static volatile java.util.List<android.media.session.MediaSession.Token> mediaTokens;
    private static final java.util.Map<Object, android.os.Handler> MEDIA_LISTENERS =
            java.util.Collections.synchronizedMap(new java.util.HashMap<Object, android.os.Handler>());

    /**
     * Gemini finds the player to control ("next song") among all media sessions, which only a
     * Google app built into the phone may list. Where it isn't, during our session it gets the
     * sessions our app sees (our app has notification access) instead of "no media session".
     */
    private static void seeOurMediaSessions(Class<?> ctxImpl) {
        XposedBridge.hookAllMethods(ctxImpl, "checkPermission", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.args.length < 3 || !MEDIA_CONTENT_CONTROL.equals(p.args[0]) || !(p.getResult() instanceof Integer)) return;
                if ((Integer) p.getResult() == 0 || !Integer.valueOf(android.os.Process.myPid()).equals(p.args[1])) return;
                if (ourMediaTokens() != null) p.setResult(0);
            }
        });
        XC_MethodHook list = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                java.util.List<android.media.session.MediaController> controllers = ourControllers();
                if (controllers != null) p.setResult(controllers);
            }
        };
        XposedBridge.hookAllMethods(android.media.session.MediaSessionManager.class, "getActiveSessions", list);
        XposedBridge.hookAllMethods(android.media.session.MediaSessionManager.class, "getActiveSessionsForUser", list);
        XposedBridge.hookAllMethods(android.media.session.MediaSessionManager.class, "addOnActiveSessionsChangedListener", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                final java.util.List<android.media.session.MediaController> controllers = ourControllers();
                if (controllers == null) return;
                android.os.Handler handler = null;
                Object listener = null;
                for (Object arg : p.args) {
                    if (arg instanceof android.media.session.MediaSessionManager.OnActiveSessionsChangedListener) listener = arg;
                    if (arg instanceof android.os.Handler) handler = (android.os.Handler) arg;
                }
                if (listener == null) return;
                if (handler == null) handler = new android.os.Handler(android.os.Looper.getMainLooper());
                MEDIA_LISTENERS.put(listener, handler);
                final android.media.session.MediaSessionManager.OnActiveSessionsChangedListener l =
                        (android.media.session.MediaSessionManager.OnActiveSessionsChangedListener) listener;
                handler.post(new Runnable() {
                    @Override public void run() { l.onActiveSessionsChanged(controllers); }
                });
                p.setResult(null);
            }
        });
        XposedBridge.hookAllMethods(android.media.session.MediaSessionManager.class, "removeOnActiveSessionsChangedListener", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args.length > 0 && MEDIA_LISTENERS.remove(p.args[0]) != null) p.setResult(null);
            }
        });
    }

    /** Controllers for the sessions our app sees; null outside our session or if it can't say. */
    private static java.util.List<android.media.session.MediaController> ourControllers() {
        java.util.List<android.media.session.MediaSession.Token> tokens = ourMediaTokens();
        android.app.Application app = android.app.AndroidAppHelper.currentApplication();
        if (tokens == null || app == null) return null;
        java.util.List<android.media.session.MediaController> controllers = new java.util.ArrayList<>();
        for (android.media.session.MediaSession.Token token : tokens) {
            controllers.add(new android.media.session.MediaController(app, token));
        }
        return controllers;
    }

    private static java.util.List<android.media.session.MediaSession.Token> ourMediaTokens() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - mediaAskedAt < 1000) return mediaTokens;
        java.util.List<android.media.session.MediaSession.Token> tokens = null;
        try {
            android.app.Application app = android.app.AndroidAppHelper.currentApplication();
            Bundle answer = app == null ? null : app.getContentResolver().call(OUR_SESSION, "media", null, null);
            if (answer != null) {
                answer.setClassLoader(android.media.session.MediaSession.Token.class.getClassLoader());
                tokens = answer.getParcelableArrayList("sessions");
            }
        } catch (Throwable ignored) {
            // our app is not there or not ours to ask
        }
        mediaTokens = tokens;
        mediaAskedAt = now;
        return tokens;
    }
}
