package de.marcely.aahook.assistant;

import android.net.Uri;
import android.os.Bundle;
import de.marcely.aahook.AndroidAutoSpoof;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;

/**
 * "Stop the timer", "snooze": Gemini only acts on timers and alarms it knows of, and in the car it
 * reads them from Google Clock alone (or a maker's clock app over Android 15's AppFunctions). During
 * our session, when they go to the phone, the phone's ones (our app has them from InsaneNotifSync)
 * stand in for Google Clock's: where the Google app reads Google Clock's timer list and alarm list,
 * it gets ours. Gemini then stops or snoozes them with DISMISS_TIMER / DISMISS_ALARM /
 * SNOOZE_ALARM, which our app forwards to the phone like the alarms and timers it sets.
 *
 * Names of the Google app 17.82's own classes: elsewhere nothing is hooked (checked by signature).
 */
final class ClockHooks {

    private static final Uri OURS = Uri.parse("content://" + AndroidAutoSpoof.OUR_APP + ".assistant.mic");

    private static final String GOOGLE_CLOCK = "com.google.android.deskclock";
    private static volatile long askedAt;
    private static volatile boolean phone;

    private ClockHooks() { }

    /** Whether alarms and timers go to the phone now: our session, and our app says so. */
    private static boolean phone(AssistantBridge.RealAa realAa) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - askedAt < 1000) return phone;
        boolean answer = false;
        try {
            if (AssistantBridge.ours(realAa)) {
                android.app.Application app = android.app.AndroidAppHelper.currentApplication();
                Bundle b = app == null ? null : app.getContentResolver().call(OURS, "sms_route", null, null);
                answer = b != null && "phone".equals(b.getString("route"));
            }
        } catch (Throwable ignored) {
            // our app is not there or not ours to ask
        }
        phone = answer;
        askedAt = now;
        return answer;
    }

    static void install(ClassLoader loader, final AssistantBridge.RealAa realAa) {
        try {
            final Method parse = parser(loader);
            final Class<?> timerList = XposedHelpers.findClassIfExists("gxei", loader);
            final Class<?> alarmList = XposedHelpers.findClassIfExists("gwyt", loader);
            Class<?> timers = XposedHelpers.findClassIfExists("aqwe", loader);
            Class<?> alarms = XposedHelpers.findClassIfExists("aqnk", loader);
            if (parse == null || timerList == null || alarmList == null || timers == null || alarms == null) {
                XposedBridge.log("AAHook: clock: another Google app version, timers and alarms not handed over");
                return;
            }
            int hooked = 0;
            for (Method m : timers.getDeclaredMethods()) {
                Class<?>[] params = m.getParameterTypes();
                if (params.length != 2 || params[1] != List.class || !"aqjr".equals(m.getReturnType().getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        if (p.args[1] instanceof List && !((List<?>) p.args[1]).isEmpty()) return;
                        Object list = ours(realAa, "timers", parse, timerList);
                        Object entries = list == null ? null : XposedHelpers.getObjectField(list, "c");
                        if (entries instanceof List && !((List<?>) entries).isEmpty()) p.args[1] = entries;
                    }
                });
                hooked++;
            }
            for (Method m : alarms.getDeclaredMethods()) {
                Class<?>[] params = m.getParameterTypes();
                if (params.length != 2 || params[1] != alarmList) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        Object own = p.args[1];
                        Object ownEntries = own == null ? null : XposedHelpers.getObjectField(own, "c");
                        if (ownEntries instanceof List && !((List<?>) ownEntries).isEmpty()) return;
                        Object list = ours(realAa, "alarms", parse, alarmList);
                        Object entries = list == null ? null : XposedHelpers.getObjectField(list, "c");
                        if (entries instanceof List && !((List<?>) entries).isEmpty()) p.args[1] = list;
                    }
                });
                hooked++;
            }
            // Stopping, pausing or snoozing one, Gemini only asks Google Clock (by links our app
            // reads): in our session it is "installed".
            Class<?> apps = XposedHelpers.findClassIfExists("asca", loader);
            Method installed = apps == null ? null : XposedHelpers.findMethodExactIfExists(apps, "h", String.class);
            if (installed != null && installed.getReturnType() == boolean.class) {
                XposedBridge.hookMethod(installed, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        if (GOOGLE_CLOCK.equals(p.args[0]) && !Boolean.TRUE.equals(p.getResult()) && phone(realAa)) p.setResult(true);
                    }
                });
                hooked++;
            }
            // Android compiles the small private readers into their callers: those have to call them.
            deoptimize(timers);
            deoptimize(alarms);
            if (hooked != 3) XposedBridge.log("AAHook: clock: hooked " + hooked + " of 3");
        } catch (Throwable t) {
            XposedBridge.log("AAHook: clock: " + t);
        }
    }

    private static final Object clockLock = new Object();
    private static long clockAt = -10_000;
    private static Bundle clockAnswer;

    /**
     * Our app's answer (timers and alarms), once for both readers: the Google app fetches the two
     * side by side for one query.
     */
    private static Bundle clock() {
        synchronized (clockLock) {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - clockAt < 1500) return clockAnswer;
            Bundle answer = null;
            try {
                android.app.Application app = android.app.AndroidAppHelper.currentApplication();
                answer = app == null ? null : app.getContentResolver().call(OURS, "clock", null, null);
            } catch (Throwable t) {
                XposedBridge.log("AAHook: clock: " + t);
            }
            clockAnswer = answer;
            clockAt = now;
            return answer;
        }
    }

    /** The phone's timers or alarms in the Google app's own message [type]; null outside our session. */
    private static Object ours(AssistantBridge.RealAa realAa, String key, Method parse, Class<?> type) {
        try {
            if (!AssistantBridge.ours(realAa)) return null;
            Bundle b = clock();
            byte[] bytes = b == null ? null : b.getByteArray(key);
            if (bytes == null || bytes.length == 0) return null;
            Field defaults = type.getDeclaredField("a");
            defaults.setAccessible(true);
            Object registry = Class.forName("com.google.protobuf.ExtensionRegistryLite", false, type.getClassLoader())
                .getMethod("getGeneratedRegistry").invoke(null);
            return parse.invoke(null, defaults.get(null), bytes, registry);
        } catch (Throwable t) {
            XposedBridge.log("AAHook: clock " + key + ": " + t);
            return null;
        }
    }

    /** Vector's (LSPosed's) XposedBridge.deoptimizeMethod, not in the API it builds against. */
    private static void deoptimize(Class<?> type) {
        try {
            Method deopt = XposedBridge.class.getMethod("deoptimizeMethod", java.lang.reflect.Member.class);
            for (Method m : type.getDeclaredMethods()) deopt.invoke(null, m);
        } catch (Throwable t) {
            XposedBridge.log("AAHook: clock: can't deoptimize " + type.getName() + ": " + t);
        }
    }

    /** The Google app's protobuf: GeneratedMessageLite.parseFrom(defaultInstance, bytes, registry). */
    private static Method parser(ClassLoader loader) {
        Class<?> lite = XposedHelpers.findClassIfExists("hnqp", loader);
        if (lite == null) return null;
        for (Method m : lite.getDeclaredMethods()) {
            Class<?>[] p = m.getParameterTypes();
            if (Modifier.isStatic(m.getModifiers()) && p.length == 3 && p[0] == lite && p[1] == byte[].class
                    && "com.google.protobuf.ExtensionRegistryLite".equals(p[2].getName())) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }
}
