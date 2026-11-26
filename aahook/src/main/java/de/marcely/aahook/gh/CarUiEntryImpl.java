package de.marcely.aahook.gh;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.FrameLayout;

/**
 * Our reimplementation of gearhead's {@code com.google.android.gearhead.appdecor.CarUiEntry}.
 *
 * Google Maps loads this class by name from the Android Auto host, instantiates it via the
 * constructor below, then drives it purely by reflection (method lookup is by NAME only — Maps
 * iterates getDeclaredMethods() and matches names). So this class just needs the right method
 * names; it provides a minimal car-UI shell: a root layout with a content container into which
 * Maps inserts its map, and no-op controllers for the chrome.
 *
 * Every method logs, so the call sequence and any missing piece are visible in logcat (tag AAHook-UI).
 */
public class CarUiEntryImpl {

    private static final String TAG = "AAHook-UI";
    public static final int CONTENT_ID = 0x00AA0001;

    private Context hostContext;
    private Context sdkContext;
    private FrameLayout appLayout;

    // Maps matches the constructor by argument COUNT only. We offer every width and log the real
    // argument types so the exact signature is known; the first two Context args become our contexts.
    public CarUiEntryImpl(Object a) { init(new Object[]{a}); }
    public CarUiEntryImpl(Object a, Object b) { init(new Object[]{a, b}); }
    public CarUiEntryImpl(Object a, Object b, Object c) { init(new Object[]{a, b, c}); }
    public CarUiEntryImpl(Object a, Object b, Object c, Object d) { init(new Object[]{a, b, c, d}); }
    public CarUiEntryImpl(Object a, Object b, Object c, Object d, Object e) { init(new Object[]{a, b, c, d, e}); }
    public CarUiEntryImpl(Object a, Object b, Object c, Object d, Object e, Object f) { init(new Object[]{a, b, c, d, e, f}); }
    public CarUiEntryImpl(Object a, Object b, Object c, Object d, Object e, Object f, Object g) { init(new Object[]{a, b, c, d, e, f, g}); }
    public CarUiEntryImpl(Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h) { init(new Object[]{a, b, c, d, e, f, g, h}); }
    public CarUiEntryImpl(Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i) { init(new Object[]{a, b, c, d, e, f, g, h, i}); }
    public CarUiEntryImpl(Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i, Object j) { init(new Object[]{a, b, c, d, e, f, g, h, i, j}); }

    private void init(Object[] args) {
        StringBuilder sb = new StringBuilder("CarUiEntry(<init>) argc=" + args.length);
        for (int i = 0; i < args.length; i++) {
            Object v = args[i];
            sb.append("\n  [").append(i).append("] ").append(v == null ? "null" : v.getClass().getName())
              .append(" = ").append(v);
            if (v instanceof Context) {
                if (hostContext == null) hostContext = (Context) v;
                else if (sdkContext == null) sdkContext = (Context) v;
            }
        }
        Log.i(TAG, sb.toString());
    }

    public int getContentContainerId() {
        Log.i(TAG, "getContentContainerId -> " + CONTENT_ID);
        return CONTENT_ID;
    }

    public View getAppLayout() {
        if (appLayout == null) {
            Context c = hostContext != null ? hostContext : sdkContext;
            appLayout = new FrameLayout(c);
            appLayout.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            appLayout.setBackgroundColor(0xFF802020); // DEBUG: visible tint to confirm the layout is shown
            FrameLayout content = new FrameLayout(c);
            content.setId(CONTENT_ID);
            content.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            appLayout.addView(content);
        }
        Log.i(TAG, "getAppLayout -> " + appLayout);
        return appLayout;
    }

    // ---- chrome controllers: Maps drives these as AIDL IBinders. Logging Binder stubs for now. ----
    public Object getDrawerController() { Log.i(TAG, "getDrawerController"); return new BinderController("Drawer"); }
    public Object getFacetBarController() { Log.i(TAG, "getFacetBarController"); return new BinderController("FacetBar"); }
    public Object getStatusBarController() { Log.i(TAG, "getStatusBarController"); return new BinderController("StatusBar"); }
    public Object getMenuController() { Log.i(TAG, "getMenuController"); return new BinderController("Menu"); }
    public Object getSearchController() { Log.i(TAG, "getSearchController"); return new BinderController("Search"); }
    public Object getImeController() { Log.i(TAG, "getImeController"); return new BinderController("Ime"); }
    public Object getToastController() { Log.i(TAG, "getToastController"); return new BinderController("Toast"); }
    public Object getVoiceSearchController() { Log.i(TAG, "getVoiceSearchController"); return new BinderController("VoiceSearch"); }
    public Object getCapabilityController() { Log.i(TAG, "getCapabilityController"); return new BinderController("Capability"); }
    public Object getCarRegionController() { Log.i(TAG, "getCarRegionController"); return new BinderController("CarRegion"); }

    // ---- lifecycle ----
    public void onStart() { Log.i(TAG, "onStart"); }
    public void onStop() { Log.i(TAG, "onStop"); }
    public void onConfigurationChanged(Configuration c) { Log.i(TAG, "onConfigurationChanged " + c); }
    public void onSaveInstanceState(Bundle b) { Log.i(TAG, "onSaveInstanceState"); }
    public void onRestoreInstanceState(Bundle b) { Log.i(TAG, "onRestoreInstanceState"); }

    // ---- misc ----
    public InputConnection createInputConnection(EditorInfo info) { Log.i(TAG, "createInputConnection"); return null; }
    public void requestXRayScan() { Log.i(TAG, "requestXRayScan"); }
    public void startCarActivity(Object intent) { Log.i(TAG, "startCarActivity " + intent); }
}
