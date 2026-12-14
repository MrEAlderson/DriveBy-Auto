package de.marcely.aahook.maps;

import android.content.Context;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import java.util.Arrays;
import java.util.List;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.marcely.aahook.Patches;
import de.marcely.aahook.hosted.HostedApp;

/**
 * Fixes for a Maps patched with Morphe, on the car screen we host. The patch is written for the phone
 * screen: it adds zoom buttons, which Maps' car screen has of its own, and reads the user's choices
 * only when one of its activities opens, which hosting never does.
 */
public final class MorpheMapsButtons {

    private static final String TAG = "AAHook";
    /** The patch's own class; its names are not obfuscated. */
    private static final String SHAPES = "org.ungoogled.ui.Shapes";
    /** What the patch's zoom buttons are described as, which tells them from its other buttons. */
    private static final List<String> ZOOM = Arrays.asList("Zoom in", "Zoom out", "Reset zoom");

    private static boolean hooked;

    /** Our app is about to host the car screen of [maps]. Does nothing for an unpatched Maps. */
    static synchronized void onHosted(Context maps, ClassLoader loader) {
        Class<?> shapes = XposedHelpers.findClassIfExists(SHAPES, loader);
        if (shapes == null || !Patches.enabled(Patches.MORPHE_BUTTONS)) return;
        // What its activities do as they open: without it, shapes and buttons are as patched in,
        // whatever the user chose.
        try {
            XposedHelpers.callStaticMethod(shapes, "wrap", maps.getApplicationContext());
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": could not load the Maps patch's settings: " + t);
        }
        if (!hooked) {
            hooked = true;
            hook(shapes);
        }
    }

    private static void hook(final Class<?> shapes) {
        try {
            // Adds the buttons, and is called again for as long as they are up.
            XposedHelpers.findAndHookMethod(shapes, "attachTiles", ViewGroup.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (!applies((View) p.args[0])) return;
                    Object buttons = XposedHelpers.getStaticObjectField(shapes, "navTiles");
                    if (buttons instanceof ViewGroup) hideZoom((ViewGroup) buttons);
                }
            });
            XposedBridge.log(TAG + ": Morphe Maps button fixes installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": Morphe Maps button fixes failed: " + t);
        }
    }

    /** Whether [view] is on a car screen, which is a display of Maps' own, and the patch is on. */
    private static boolean applies(View view) {
        Display display = view.getDisplay();
        return HostedApp.get() != null
                && display != null && display.getDisplayId() != Display.DEFAULT_DISPLAY
                && display.getName().startsWith(view.getContext().getPackageName() + "/")
                && Patches.enabled(Patches.MORPHE_BUTTONS);
    }

    private static void hideZoom(ViewGroup buttons) {
        for (int i = 0; i < buttons.getChildCount(); i++) {
            View button = buttons.getChildAt(i);
            CharSequence name = button.getContentDescription();
            if (name != null && ZOOM.contains(name.toString())) button.setVisibility(View.GONE);
        }
    }

    private MorpheMapsButtons() {
    }
}
