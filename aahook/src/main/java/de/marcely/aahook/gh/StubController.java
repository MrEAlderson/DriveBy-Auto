package de.marcely.aahook.gh;

import android.util.Log;

/**
 * A no-op car-UI chrome controller returned by {@link CarUiEntryImpl}. Maps reflects method calls
 * onto it; methods are added here as logcat reveals which ones Maps actually invokes. The common
 * ones are stubbed defensively so the first render doesn't crash on missing chrome behaviour.
 */
public class StubController {

    private static final String TAG = "AAHook-UI";
    private final String name;

    public StubController(String name) {
        this.name = name;
    }

    private void log(String m) {
        Log.i(TAG, name + "." + m);
    }

    // Frequently-called no-op shapes across the controllers. Extend as logcat shows more.
    public void setEnabled(boolean enabled) { log("setEnabled " + enabled); }
    public void setVisibility(int visibility) { log("setVisibility " + visibility); }
    public void setTitle(CharSequence title) { log("setTitle " + title); }
    public void showToast(CharSequence text, int duration) { log("showToast " + text); }
    public void hide() { log("hide"); }
    public void show() { log("show"); }
    public boolean isVisible() { log("isVisible"); return false; }

    @Override public String toString() { return "StubController(" + name + ")"; }
}
