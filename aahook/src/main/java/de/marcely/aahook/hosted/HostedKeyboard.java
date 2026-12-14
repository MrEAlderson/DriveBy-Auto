package de.marcely.aahook.hosted;

import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.inputmethod.EditorInfo;
import android.view.View;
import android.widget.TextView;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.marcely.aahook.AndroidAutoSpoof;

/**
 * The keyboard for a hosted car screen. A real car draws its own; our app is the car, so while a
 * text field on the car display has focus it is told to show the phone's keyboard, and when the
 * field goes it is told to hide it. What is typed comes back as key events through the projection.
 * Works for any projection app our app hosts (Maps and others), and only while it does, and only for views on another display than the phone's.
 */
public final class HostedKeyboard {

    private static final String TAG = "AAHook";
    /** Matches CarProjectionActivity in our app. */
    private static final String ACTION = "de.marcely.testauto.action.HOSTED_KEYBOARD";
    private static final String EXTRA_SHOW = "show";

    private static boolean installed;

    private HostedKeyboard() { }

    public static synchronized void install() {
        if (installed) return;
        installed = true;
        try {
            XposedHelpers.findAndHookMethod(TextView.class, "onFocusChanged",
                    boolean.class, int.class, Rect.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    View v = (View) p.thisObject;
                    if (isCarEditor(v)) tellHost((Boolean) p.args[0]);
                }
            });
            // A tap on a field that still has focus, after the keyboard was put away.
            XposedHelpers.findAndHookMethod(TextView.class, "onTouchEvent", MotionEvent.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    View v = (View) p.thisObject;
                    if (((MotionEvent) p.args[0]).getActionMasked() == MotionEvent.ACTION_UP
                            && v.isFocused() && isCarEditor(v)) {
                        tellHost(true);
                    }
                }
            });
            // The keyboard's action key arrives as Enter. Fields take a search through the editor
            // action, which a bare Enter does not trigger in a field with a listener for it.
            XposedHelpers.findAndHookMethod(TextView.class, "onKeyDown", int.class, KeyEvent.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    TextView v = (TextView) p.thisObject;
                    if ((Integer) p.args[0] == KeyEvent.KEYCODE_ENTER && isCarEditor(v)
                            && v.getImeOptions() != EditorInfo.IME_NULL) {
                        int action = v.getImeOptions() & EditorInfo.IME_MASK_ACTION;
                        if (action != EditorInfo.IME_ACTION_UNSPECIFIED && action != EditorInfo.IME_ACTION_NONE) {
                            v.onEditorAction(action);
                            p.setResult(true);
                        }
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": keyboard hook failed: " + t);
        }
    }

    private static boolean isCarEditor(View v) {
        if (HostedApp.get() == null || !v.onCheckIsTextEditor()) return false;
        android.view.Display display = v.getDisplay();
        return display != null && display.getDisplayId() != android.view.Display.DEFAULT_DISPLAY;
    }

    private static void tellHost(boolean show) {
        Context host = HostedApp.get();
        if (host == null) return;
        try {
            HostedApp.send(host, new Intent(ACTION).setPackage(AndroidAutoSpoof.OUR_APP).putExtra(EXTRA_SHOW, show));
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": could not tell the host about the keyboard: " + t);
        }
    }
}
