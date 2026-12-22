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
 * Goes by the names of the Google app's own classes, which every version changes ([VERSIONS]): in
 * others nothing is hooked (checked by signature).
 */
final class ClockHooks {

    private static final Uri OURS = Uri.parse("content://" + AndroidAutoSpoof.OUR_APP + ".assistant.mic");

    private static final String GOOGLE_CLOCK = "com.google.android.deskclock";
    private static volatile long askedAt;
    private static volatile boolean phone;

    /** What this needs is called in one version of the Google app. */
    private static final class Names {
        final String message, timerList, alarmList, timers, timersResult, alarms, apps;

        /**
         * [message]: what all protobuf messages extend. [timerList], [alarmList]: Google Clock's
         * answers. [timers], [alarms]: what reads them into Gemini's context, the former as a
         * [timersResult]. [apps]: tells whether an app is installed.
         */
        Names(String message, String timerList, String alarmList, String timers, String timersResult, String alarms, String apps) {
            this.message = message;
            this.timerList = timerList;
            this.alarmList = alarmList;
            this.timers = timers;
            this.timersResult = timersResult;
            this.alarms = alarms;
            this.apps = apps;
        }
    }

    /**
     * To find them in a new version: the two lists by the text of their newMessageInfo (it stays the
     * same), the readers by "Failed to fetch timers context" and "... alarms context", [apps] by
     * "Ma-Robin-ProviderUtil".
     */
    private static final Names[] VERSIONS = {
        new Names("hunx", "hdxe", "hdrp", "arku", "aqxn", "arbh", "asro"), // 17.85.19
        new Names("hnqp", "gxei", "gwyt", "aqwe", "aqjr", "aqnk", "asca"), // 17.82
    };

    private ClockHooks() { }

    /** The names that fit this Google app; null if none do. */
    private static Names names(ClassLoader loader) {
        for (Names n : VERSIONS) {
            Class<?> message = XposedHelpers.findClassIfExists(n.message, loader);
            Class<?> timerList = XposedHelpers.findClassIfExists(n.timerList, loader);
            Class<?> alarmList = XposedHelpers.findClassIfExists(n.alarmList, loader);
            Class<?> timers = XposedHelpers.findClassIfExists(n.timers, loader);
            Class<?> alarms = XposedHelpers.findClassIfExists(n.alarms, loader);
            if (message == null || timerList == null || alarmList == null || timers == null || alarms == null) continue;
            if (timerList.getSuperclass() != message || alarmList.getSuperclass() != message) continue;
            if (parser(message) == null || timersReader(timers, n) == null || alarmsReader(alarms, alarmList) == null) continue;
            return n;
        }
        return null;
    }

    private static Method timersReader(Class<?> timers, Names n) {
        for (Method m : timers.getDeclaredMethods()) {
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 2 && params[1] == List.class && n.timersResult.equals(m.getReturnType().getName())) return m;
        }
        return null;
    }

    private static Method alarmsReader(Class<?> alarms, Class<?> alarmList) {
        for (Method m : alarms.getDeclaredMethods()) {
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 2 && params[1] == alarmList) return m;
        }
        return null;
    }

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
            Names names = names(loader);
            if (names == null) {
                XposedBridge.log("AAHook: clock: another Google app version, timers and alarms not handed over");
                return;
            }
            final Method parse = parser(XposedHelpers.findClass(names.message, loader));
            final Class<?> timerList = XposedHelpers.findClass(names.timerList, loader);
            final Class<?> alarmList = XposedHelpers.findClass(names.alarmList, loader);
            Class<?> timers = XposedHelpers.findClass(names.timers, loader);
            Class<?> alarms = XposedHelpers.findClass(names.alarms, loader);
            XposedBridge.hookMethod(timersReader(timers, names), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (p.args[1] instanceof List && !((List<?>) p.args[1]).isEmpty()) return;
                    Object list = ours(realAa, "timers", parse, timerList);
                    Object entries = list == null ? null : XposedHelpers.getObjectField(list, "c");
                    if (entries instanceof List && !((List<?>) entries).isEmpty()) p.args[1] = entries;
                }
            });
            XposedBridge.hookMethod(alarmsReader(alarms, alarmList), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    Object own = p.args[1];
                    Object ownEntries = own == null ? null : XposedHelpers.getObjectField(own, "c");
                    if (ownEntries instanceof List && !((List<?>) ownEntries).isEmpty()) return;
                    Object list = ours(realAa, "alarms", parse, alarmList);
                    Object entries = list == null ? null : XposedHelpers.getObjectField(list, "c");
                    if (entries instanceof List && !((List<?>) entries).isEmpty()) p.args[1] = list;
                }
            });
            // Stopping, pausing or snoozing one, Gemini only asks Google Clock (by links our app
            // reads): in our session it is "installed".
            Class<?> apps = XposedHelpers.findClassIfExists(names.apps, loader);
            Method installed = apps == null ? null : XposedHelpers.findMethodExactIfExists(apps, "h", String.class);
            if (installed != null && installed.getReturnType() == boolean.class) {
                XposedBridge.hookMethod(installed, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        if (GOOGLE_CLOCK.equals(p.args[0]) && !Boolean.TRUE.equals(p.getResult()) && phone(realAa)) p.setResult(true);
                    }
                });
            } else {
                XposedBridge.log("AAHook: clock: can't stand in for Google Clock, nothing stops an alarm");
            }
            // Android compiles the small private readers into their callers: those have to call them.
            deoptimize(timers);
            deoptimize(alarms);
            XposedBridge.log("AAHook: clock: timers and alarms are handed over");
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
    static Method parser(Class<?> lite) {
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
