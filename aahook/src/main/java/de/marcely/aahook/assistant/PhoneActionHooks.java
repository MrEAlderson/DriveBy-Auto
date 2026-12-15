package de.marcely.aahook.assistant;

import android.app.PendingIntent;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import de.marcely.aahook.AndroidAutoSpoof;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.util.ArrayList;
import java.util.List;

/**
 * Text messages the Google app's assistant sends during our session. It sends them itself
 * (SmsManager.sendMultipartTextMessage), from this device's SIM. Where our app passes them on to
 * the connected phone instead (a head unit without the user's SIM), they go to our app, and the
 * assistant learns from its own "sent" intents whether that worked. Where our app has them turned
 * off, they fail. Outside our session, and with "this device" chosen, nothing changes.
 */
final class PhoneActionHooks {

    private static final Uri OURS = Uri.parse("content://" + AndroidAutoSpoof.OUR_APP + ".assistant.mic");
    /** As Activity.RESULT_OK and SmsManager.RESULT_ERROR_GENERIC_FAILURE. */
    private static final int SENT = -1;
    private static final int NOT_SENT = 1;
    /** A subscription the assistant may use where this device has none. */
    private static final int STAND_IN_SUBSCRIPTION = 1;

    private static volatile long askedAt;
    private static volatile String route = "local";

    private PhoneActionHooks() { }

    static void install(final AssistantBridge.RealAa realAa) {
        // Without a SIM there is no subscription and the assistant gives up before sending.
        XC_MethodHook subscription = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.getResult() instanceof Integer && (Integer) p.getResult() < 0 && "phone".equals(route(realAa))) {
                    p.setResult(STAND_IN_SUBSCRIPTION);
                }
            }
        };
        XposedBridge.hookAllMethods(android.telephony.SmsManager.class, "getDefaultSmsSubscriptionId", subscription);
        XposedBridge.hookAllMethods(android.telephony.SubscriptionManager.class, "getDefaultSmsSubscriptionId", subscription);

        // Split by the phone, not by a device that may not even have a radio.
        XposedBridge.hookAllMethods(android.telephony.SmsManager.class, "divideMessage", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args.length == 1 && p.args[0] instanceof String && !"local".equals(route(realAa))) {
                    ArrayList<String> whole = new ArrayList<>();
                    whole.add((String) p.args[0]);
                    p.setResult(whole);
                }
            }
        });

        XposedBridge.hookAllMethods(android.telephony.SmsManager.class, "sendMultipartTextMessage", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                String r = route(realAa);
                if ("local".equals(r)) return;
                String to = p.args.length > 0 && p.args[0] instanceof String ? (String) p.args[0] : null;
                List<?> parts = null;
                List<?> sent = null;
                for (int i = 1; i < p.args.length; i++) {
                    if (!(p.args[i] instanceof List)) continue;
                    if (parts == null) parts = (List<?>) p.args[i];
                    else if (sent == null) sent = (List<?>) p.args[i];
                }
                StringBuilder text = new StringBuilder();
                if (parts != null) for (Object part : parts) if (part != null) text.append(part);
                take(r, to, text.toString(), pendingIntents(sent));
                p.setResult(null);
            }
        });

        XposedBridge.hookAllMethods(android.telephony.SmsManager.class, "sendTextMessage", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                String r = route(realAa);
                if ("local".equals(r)) return;
                String to = p.args.length > 0 && p.args[0] instanceof String ? (String) p.args[0] : null;
                String text = p.args.length > 2 && p.args[2] instanceof String ? (String) p.args[2] : null;
                List<PendingIntent> sent = new ArrayList<>();
                if (p.args.length > 3 && p.args[3] instanceof PendingIntent) sent.add((PendingIntent) p.args[3]);
                take(r, to, text, sent);
                p.setResult(null);
            }
        });
    }

    private static List<PendingIntent> pendingIntents(List<?> list) {
        List<PendingIntent> result = new ArrayList<>();
        if (list != null) for (Object o : list) if (o instanceof PendingIntent) result.add((PendingIntent) o);
        return result;
    }

    /** Hands the message to our app (it waits for the phone), then tells the assistant how it went. */
    private static void take(final String route, final String to, final String text, final List<PendingIntent> sent) {
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                try {
                    if ("phone".equals(route) && to != null && text != null && !text.isEmpty()) {
                        android.app.Application app = android.app.AndroidAppHelper.currentApplication();
                        Bundle extras = new Bundle();
                        extras.putString("to", to);
                        extras.putString("text", text);
                        Bundle answer = app == null ? null : app.getContentResolver().call(OURS, "sms", null, extras);
                        String result = answer == null ? null : answer.getString("result");
                        ok = "DONE".equals(result);
                        XposedBridge.log("AAHook: message through the phone: " + result);
                    } else {
                        XposedBridge.log("AAHook: message not sent, turned off in our app");
                    }
                } catch (Throwable t) {
                    XposedBridge.log("AAHook: message through the phone: " + t);
                }
                android.app.Application app = android.app.AndroidAppHelper.currentApplication();
                for (PendingIntent intent : sent) {
                    try {
                        intent.send(app, ok ? SENT : NOT_SENT, null);
                    } catch (Throwable t) {
                        XposedBridge.log("AAHook: message result: " + t);
                    }
                }
            }
        }, "aahook-sms").start();
    }

    /** "phone", "local" or "off", as our app says; "local" outside our session or if it can't say. */
    private static String route(AssistantBridge.RealAa realAa) {
        long now = SystemClock.uptimeMillis();
        if (now - askedAt < 1000) return route;
        String answer = "local";
        try {
            if (AssistantBridge.ours(realAa)) {
                android.app.Application app = android.app.AndroidAppHelper.currentApplication();
                Bundle b = app == null ? null : app.getContentResolver().call(OURS, "sms_route", null, null);
                String r = b == null ? null : b.getString("route");
                if ("phone".equals(r) || "off".equals(r)) answer = r;
            }
        } catch (Throwable ignored) {
            // our app is not there or not ours to ask
        }
        route = answer;
        askedAt = now;
        return answer;
    }
}
