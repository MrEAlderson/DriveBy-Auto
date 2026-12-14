package de.marcely.aahook.maps;

import android.app.AndroidAppHelper;
import android.hardware.display.DisplayManager;
import android.view.Display;
import java.lang.reflect.Method;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.marcely.aahook.Patches;
import de.marcely.aahook.hosted.HostedApp;

/**
 * Lets Maps draw its car screen's map as often as the display refreshes.
 *
 * <p>Our ProjectionHost tells Maps the display's rate, as a head unit does, but Maps limits what it
 * is told to a setting of its own, 30 by default. This lifts that limit where the map is paced. Lower
 * rates, which Maps picks to save power, stay as they are.
 */
public final class MapsFrameRate {

    private static final String TAG = "AAHook";
    /** A trace section named by the class that paces the map's frames. */
    static final String ANCHOR = "ActiveFrameRateRegulator.doFrame()";
    /** Maps' usual rate, and its limit. */
    private static final long USUAL = 30;

    private static boolean installed;

    /** [pacingClass] is the one [MapsCodeScan] found, or null. */
    static synchronized void install(String pacingClass, ClassLoader loader) {
        if (installed) return;
        installed = true;
        try {
            Method setRate = rateSetter(pacingClass, loader);
            if (setRate == null) {
                XposedBridge.log(TAG + ": Maps' frame pacing not found; the map stays at " + USUAL + " fps");
                return;
            }
            XposedBridge.hookMethod(setRate, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (HostedApp.get() == null || !Patches.enabled(Patches.MAPS_FPS)) return;
                    long asked = (Long) p.args[0];
                    // 0 stands for the usual rate.
                    if (asked != 0 && asked < USUAL) return;
                    long display = displayRate();
                    if (display > Math.max(asked, USUAL)) p.args[0] = display;
                }
            });
            XposedBridge.log(TAG + ": frame rate hook on " + setRate.getDeclaringClass().getName()
                    + "." + setRate.getName());
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": frame rate hook failed: " + t);
        }
    }

    /** The pacing class's one method taking a long, apart from the frame callback itself. */
    private static Method rateSetter(String name, ClassLoader loader) {
        if (name == null) return null;
        Method found = null;
        for (Method method : XposedHelpers.findClass(name, loader).getDeclaredMethods()) {
            Class<?>[] parameters = method.getParameterTypes();
            if (method.getReturnType() != void.class || parameters.length != 1
                    || parameters[0] != long.class || method.getName().equals("doFrame")) continue;
            if (found != null) return null; // can't tell which one it is
            found = method;
        }
        return found;
    }

    /** The phone display's refresh rate, or 0 if it can't be told. */
    private static long displayRate() {
        android.app.Application app = AndroidAppHelper.currentApplication();
        if (app == null) return 0;
        Display display = app.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        return display == null ? 0 : Math.round(display.getRefreshRate());
    }

    private MapsFrameRate() {
    }
}
