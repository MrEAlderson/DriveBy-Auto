package de.marcely.aahook.assistant;

import android.net.Uri;
import android.os.Bundle;
import de.marcely.aahook.AndroidAutoSpoof;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Gemini understands the device's first language and those of the Google account's assistant,
 * which a patched Google app never gets to see: it only understands one. The languages chosen in
 * our app ("Voice languages"), or else in the Google app's own voice settings, stand in for them.
 * Of those Gemini takes the first one only, though its speech recognition is told a list: that
 * gets the others as well.
 *
 * Names of the Google app 17.85's own classes: elsewhere nothing is hooked (checked by signature).
 */
final class SpokenLanguages {

    private static final Uri OURS = Uri.parse("content://" + AndroidAutoSpoof.OUR_APP + ".assistant.mic");
    /** The Google app's voice settings: a protobuf message, its languages in it as plain text. */
    private static final String SETTINGS = "voice_search_settings.pb";
    private static final Pattern TAG = Pattern.compile("[a-z]{2,3}-[A-Z]{2}");
    private static final long KEEP_MS = 10_000;

    private static List<Locale> chosen = new ArrayList<>();
    private static long chosenAt = -KEEP_MS;

    private SpokenLanguages() { }

    static void install(ClassLoader loader, final AssistantBridge.RealAa realAa) {
        try {
            Class<?> source = XposedHelpers.findClassIfExists("acnp", loader);
            Class<?> reader = XposedHelpers.findClassIfExists("acno", loader);
            Method device = source == null ? null : XposedHelpers.findMethodExactIfExists(source, "a");
            Method read = reader == null ? null : XposedHelpers.findMethodExactIfExists(reader, "apply", Object.class);
            if (device == null || device.getReturnType() != Locale.class || read == null) {
                XposedBridge.log("AAHook: languages: another Google app version, only the device's");
                return;
            }
            XposedBridge.hookMethod(read, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    // It reads the first language too, as one Locale.
                    if (!(p.getResult() instanceof List) || !AssistantBridge.ours(realAa)) return;
                    try {
                        p.setResult(withChosen((List<?>) p.getResult()));
                    } catch (Throwable t) {
                        XposedBridge.log("AAHook: languages: " + t);
                    }
                }
            });
            // What it settles on: the first language, and one more.
            Class<?> settled = XposedHelpers.findClassIfExists("aotx", loader);
            Method settle = settled == null ? null : XposedHelpers.findMethodExactIfExists(settled, "invokeSuspend", Object.class);
            if (settle == null || !holds(settled, "aoub")) {
                XposedBridge.log("AAHook: languages: only two of them");
                return;
            }
            XposedBridge.hookMethod(settle, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    // Else it isn't done yet, and returns a marker.
                    if (!(p.getResult() instanceof List) || !AssistantBridge.ours(realAa)) return;
                    try {
                        p.setResult(withChosen((List<?>) p.getResult()));
                    } catch (Throwable t) {
                        XposedBridge.log("AAHook: languages: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("AAHook: languages: " + t);
        }
    }

    private static boolean holds(Class<?> type, String field) {
        for (java.lang.reflect.Field f : type.getDeclaredFields()) if (field.equals(f.getType().getName())) return true;
        return false;
    }

    /** [own] and the chosen ones after it, each language once: "English (US)" adds nothing to "English (UK)". */
    private static List<Object> withChosen(List<?> own) {
        List<Object> all = new ArrayList<>(own);
        for (Locale locale : chosen()) {
            boolean known = false;
            for (Object other : all) {
                if (other instanceof Locale && ((Locale) other).getLanguage().equals(locale.getLanguage())) known = true;
            }
            if (!known) all.add(locale);
        }
        return all;
    }

    private static synchronized List<Locale> chosen() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - chosenAt < KEEP_MS) return chosen;
        android.app.Application app = android.app.AndroidAppHelper.currentApplication();
        if (app == null) return chosen;
        List<Locale> locales = new ArrayList<>();
        try {
            Bundle b = app.getContentResolver().call(OURS, "languages", null, null);
            List<String> tags = b == null ? null : b.getStringArrayList("languages");
            if (tags != null) for (String tag : tags) locales.add(Locale.forLanguageTag(tag));
        } catch (Throwable ignored) {
            // our app is not there: the Google app's own setting
        }
        if (locales.isEmpty()) locales = fromSettings(new File(app.getFilesDir(), SETTINGS));
        if (!locales.equals(chosen)) XposedBridge.log("AAHook: the assistant also understands " + locales);
        chosen = locales;
        chosenAt = now;
        return locales;
    }

    private static List<Locale> fromSettings(File file) {
        List<Locale> locales = new ArrayList<>();
        // A handful of language tags; anything larger isn't what this expects.
        if (!file.isFile() || file.length() > 4096) return locales;
        byte[] bytes = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int n = in.read(bytes);
            Matcher tag = TAG.matcher(new String(bytes, 0, Math.max(n, 0), StandardCharsets.ISO_8859_1));
            while (tag.find()) locales.add(Locale.forLanguageTag(tag.group()));
        } catch (java.io.IOException e) {
            XposedBridge.log("AAHook: languages: " + e);
        }
        return locales;
    }
}
