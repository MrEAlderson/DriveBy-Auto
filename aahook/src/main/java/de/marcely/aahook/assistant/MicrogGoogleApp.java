package de.marcely.aahook.assistant;

import java.lang.reflect.Field;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * Inside a patched GmsCore (ReVanced's microG fork): makes it take a patched Google app for
 * "Google". It hands the device's id (`android_id`) only to callers it counts as Google (signed by
 * Google, or named `app.morphe.…`/`app.revanced.…`); a copy of the Google app that Morphe names
 * `com.google.android.googlequicksearchbox.morphe` is neither. Without the id, the settings it
 * reads come back empty, and each voice request of the Google app fails.
 * Only copies of the Google app are let in, and nothing else of GmsCore changes.
 */
public final class MicrogGoogleApp {

    private MicrogGoogleApp() { }

    /** Hooks GmsCore; false (and nothing done) where this is no such GmsCore. */
    public static boolean install(LoadPackageParam lp) {
        Class<?> provider = XposedHelpers.findClassIfExists("org.microg.gms.gservices.GServicesProvider", lp.classLoader);
        if (provider == null) return false;
        try {
            XposedBridge.hookAllMethods(provider, "callerIsGoogle", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (Boolean.TRUE.equals(p.getResult())) return;
                        String caller = (String) XposedHelpers.callMethod(p.thisObject, "getCallingPackage");
                        if (AssistantBridge.isGoogleApp(caller)) p.setResult(true);
                    } catch (Throwable t) {
                        XposedBridge.log("AAHook: GmsCore caller check: " + t);
                    }
                }
            });
            Class<?> info = XposedHelpers.findClassIfExists("org.microg.gms.utils.ExtendedPackageInfo", lp.classLoader);
            if (info != null) {
                XposedBridge.hookAllMethods(info, "isGooglePackage", new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            if (Boolean.TRUE.equals(p.getResult())) return;
                            for (Field field : p.thisObject.getClass().getDeclaredFields()) {
                                if (field.getType() != String.class) continue;
                                field.setAccessible(true);
                                if (AssistantBridge.isGoogleApp((String) field.get(p.thisObject))) {
                                    p.setResult(true);
                                    return;
                                }
                            }
                        } catch (Throwable t) {
                            XposedBridge.log("AAHook: GmsCore package check: " + t);
                        }
                    }
                });
            }
            XposedBridge.log("AAHook: GmsCore counts the Google app copies as Google (" + lp.packageName + ")");
        } catch (Throwable t) {
            XposedBridge.log("AAHook: GmsCore hook failed: " + t);
        }
        return true;
    }
}
