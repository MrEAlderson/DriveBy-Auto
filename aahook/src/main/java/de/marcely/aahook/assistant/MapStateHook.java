package de.marcely.aahook.assistant;

import android.net.Uri;
import android.os.Bundle;
import de.marcely.aahook.AndroidAutoSpoof;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * Before it answers, Gemini asks Google Maps for the navigation under way. Without Google's own
 * Maps installed it asks nobody and takes the state for unknown: "there is no active route". Here it
 * gets the state from our app, which asks the Maps there is (MapState).
 *
 * Names of the Google app 17.85's own classes: elsewhere nothing is hooked (checked by signature).
 */
final class MapStateHook {

    private static final Uri OURS = Uri.parse("content://" + AndroidAutoSpoof.OUR_APP + ".assistant.mic");

    private MapStateHook() { }

    static void install(ClassLoader loader, final AssistantBridge.RealAa realAa) {
        try {
            Class<?> fetcher = XposedHelpers.findClassIfExists("eknw", loader);
            Class<?> state = XposedHelpers.findClassIfExists("ekno", loader);
            Class<?> message = XposedHelpers.findClassIfExists("hunx", loader);
            Class<?> done = XposedHelpers.findClassIfExists("hnkk", loader);
            final Method parse = message == null ? null : ClockHooks.parser(message);
            Method fetch = null;
            if (fetcher != null) for (Method m : fetcher.getDeclaredMethods()) {
                Class<?>[] params = m.getParameterTypes();
                if (params.length == 2 && params[1] == String.class && done != null && m.getReturnType().isAssignableFrom(done)) fetch = m;
            }
            if (fetch == null || parse == null || state == null || state.getSuperclass() != message) {
                XposedBridge.log("AAHook: map state: another Google app version, not handed over");
                return;
            }
            final Object defaults = XposedHelpers.getStaticObjectField(state, "a");
            final Object registry = Class.forName("com.google.protobuf.ExtensionRegistryLite", false, loader)
                    .getMethod("getGeneratedRegistry").invoke(null);
            final Constructor<?> answered = done.getDeclaredConstructor(Object.class);
            answered.setAccessible(true);
            XposedBridge.hookMethod(fetch, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!AssistantBridge.ours(realAa)) return;
                        android.app.Application app = android.app.AndroidAppHelper.currentApplication();
                        Bundle b = app == null ? null : app.getContentResolver().call(OURS, "map_state", null, null);
                        byte[] bytes = b == null ? null : b.getByteArray("state");
                        if (bytes != null) p.setResult(answered.newInstance(parse.invoke(null, defaults, bytes, registry)));
                    } catch (Throwable t) {
                        XposedBridge.log("AAHook: map state: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("AAHook: map state: " + t);
        }
    }
}
