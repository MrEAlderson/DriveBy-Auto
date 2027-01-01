package de.marcely.aahook.assistant;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.lang.ref.WeakReference;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.marcely.aahook.AndroidAutoSpoof;

/**
 * Voice assistants play and navigate by opening the app for it, over whatever is on screen.
 * Before such a start goes out, we ask our app whether a car screen on show does it instead, or
 * which one to open for it; only if it names one is the start dropped. Our app listens to assistants alone, and only while
 * the user wants it to, so in any other app nothing changes.
 */
public final class VoiceCommands {

    private static final String TAG = "AAHook";

    // As in our app's VoiceCommandProvider.
    private static final Uri PROVIDER = Uri.parse("content://" + AndroidAutoSpoof.OUR_APP + ".commands");
    private static final String METHOD = "command";
    private static final String EXTRA_INTENT = "intent";
    private static final String EXTRA_SINCE = "since";
    private static final String RESULT_HANDLED = "handled";
    private static final String RESULT_COVERED = "covered";
    private static final String RESULT_START = "start";

    private static final String PLAY_FROM_SEARCH = "android.media.action.MEDIA_PLAY_FROM_SEARCH";
    private static final String NAVIGATE = "androidx.car.app.action.NAVIGATE";
    /** Long enough to read, or hear the start of, what the assistant answers. */
    private static final long STEP_ASIDE_MS = 1500;

    /** Activities of this app that are started, and since when there is one (elapsedRealtime). */
    private static int started;
    private static long since;
    private static WeakReference<Activity> resumed = new WeakReference<>(null);
    private static boolean installed;

    public static synchronized void install() {
        if (installed) return;
        installed = true;
        XC_MethodHook start = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                Context context = null;
                Intent intent = null;
                for (Object arg : p.args) {
                    if (context == null && arg instanceof Context) context = (Context) arg;
                    if (intent == null && arg instanceof Intent) intent = (Intent) arg;
                }
                if (context != null && taken(context, intent)) p.setResult(null);
            }
        };
        try {
            XposedBridge.hookAllMethods(Instrumentation.class, "execStartActivity", start);
            watchActivities();
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": voice command hooks failed: " + t);
        }
        // An assistant that is a voice interaction session opens apps through it.
        Class<?> session = XposedHelpers.findClassIfExists(
                "android.service.voice.VoiceInteractionSession", null);
        if (session == null) return;
        XC_MethodHook fromSession = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                Object context = XposedHelpers.getObjectField(p.thisObject, "mContext");
                if (p.args.length > 0 && p.args[0] instanceof Intent && context instanceof Context
                        && taken((Context) context, (Intent) p.args[0])) {
                    p.setResult(null);
                }
            }
        };
        try {
            XposedBridge.hookAllMethods(session, "startVoiceActivity", fromSession);
            XposedBridge.hookAllMethods(session, "startAssistantActivity", fromSession);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": voice session hooks failed: " + t);
        }
    }

    private static void watchActivities() {
        XposedHelpers.findAndHookMethod(Activity.class, "onStart", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (started++ == 0) since = SystemClock.elapsedRealtime();
            }
        });
        XposedHelpers.findAndHookMethod(Activity.class, "onStop", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (started > 0) started--;
            }
        });
        XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                resumed = new WeakReference<>((Activity) p.thisObject);
            }
        });
    }

    /** The request in [intent], looking into a chooser, if it is one we may take; else null. */
    private static Intent command(Intent intent) {
        if (intent == null) return null;
        if (Intent.ACTION_CHOOSER.equals(intent.getAction())) {
            Object inner = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            return inner instanceof Intent ? command((Intent) inner) : null;
        }
        String action = intent.getAction();
        if (PLAY_FROM_SEARCH.equals(action)) return intent;
        if (!Intent.ACTION_VIEW.equals(action) && !NAVIGATE.equals(action)) return null;
        String scheme = intent.getScheme();
        return "geo".equalsIgnoreCase(scheme) || "google.navigation".equalsIgnoreCase(scheme)
                || isMapsLink(intent) ? intent : null;
    }

    /**
     * Whether [intent] has Maps take the driver somewhere by a link to its website, as Gemini also
     * says it: https://maps.google.com/?q=Somewhere. Other pages of it are only for looking at a
     * place, unless they name a destination; and what is meant for a browser stays there.
     */
    private static boolean isMapsLink(Intent intent) {
        Uri link = intent.getData();
        if (link == null || !"https".equals(link.getScheme()) || !"maps.google.com".equals(link.getHost())) return false;
        String target = intent.getComponent() != null ? intent.getComponent().getPackageName() : intent.getPackage();
        if (target != null && !target.contains(".maps")) return false;
        String path = link.getPath();
        boolean root = path == null || path.isEmpty() || "/".equals(path);
        return root && link.getQueryParameter("q") != null || link.getQueryParameter("daddr") != null;
    }

    /** Whether our app does what [intent] asks for, so that it must not be started. */
    private static boolean taken(Context context, Intent intent) {
        try {
            Intent command = command(intent);
            if (command == null) return false;
            // What goes to our own app is not to be turned around.
            if (command.getComponent() != null
                    && AndroidAutoSpoof.OUR_APP.equals(command.getComponent().getPackageName())) {
                return false;
            }
            Bundle request = new Bundle();
            // As text, which carries the plain extras and none of the app's own classes.
            request.putString(EXTRA_INTENT, command.toUri(Intent.URI_INTENT_SCHEME));
            request.putLong(EXTRA_SINCE, started > 0 ? since : 0);
            Bundle answer = context.getContentResolver().call(PROVIDER, METHOD, null, request);
            if (answer == null) return false;
            if (!answer.getBoolean(RESULT_HANDLED)) {
                PendingIntent start = answer.getParcelable(RESULT_START);
                if (start == null) return false;
                AssistantBridge.openOurs(context, start);
                XposedBridge.log(TAG + ": a car screen opens for " + command.getAction());
                return true;
            }
            XposedBridge.log(TAG + ": a car screen took over " + command.getAction());
            if (answer.getBoolean(RESULT_COVERED)) stepAside();
            return true;
        } catch (Throwable t) {
            // Not there, or not to be seen from here: the start goes out as it would.
            XposedBridge.log(TAG + ": could not offer the command to our app: " + t);
            return false;
        }
    }

    /** The assistant covers the car screen that took the command: it makes way. */
    private static void stepAside() {
        final Activity activity = resumed.get();
        if (activity == null) return;
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                if (!activity.isFinishing() && !activity.isDestroyed()) activity.moveTaskToBack(true);
            }
        }, STEP_ASIDE_MS);
    }

    private VoiceCommands() {
    }
}
