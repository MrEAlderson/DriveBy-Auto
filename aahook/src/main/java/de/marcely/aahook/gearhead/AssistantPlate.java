package de.marcely.aahook.gearhead;

import android.app.AndroidAppHelper;
import android.app.Application;
import android.app.BroadcastOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;
import java.util.HashMap;
import java.util.Map;

/**
 * The assistant of the Google app asks the car to start its voice plate, a car screen of its own.
 * Our app is the car: the request is passed on to it, and it hosts that screen.
 */
public final class AssistantPlate {

    /** As in our app's AssistantActivity. */
    private static final String ACTION = "de.marcely.testauto.assistant.PLATE";
    private static final String EXTRA_INTENT = "intent";
    private static final String EXTRA_TOKEN = "token";
    private static final android.net.Uri OUR_SESSION = android.net.Uri.parse("content://de.marcely.testauto.assistant.mic");
    private static final String ACTION_CAR_INTENT = "de.marcely.testauto.assistant.CAR_INTENT";
    private static final String OUR_APP = "de.marcely.testauto";
    private static final String GOOGLE_APP = "com.google.android.googlequicksearchbox";

    /** As in our app's LentCarApps. */
    private static final String ACTION_LENT = "de.marcely.testauto.assistant.CAR_APP";
    private static final String EXTRA_APP = "app";
    private static final String EXTRA_RELEASE = "release";
    private static final String CAR_APP_SERVICE = "androidx.car.app.CarAppService";
    /** As in HostedApp and our app's CarAppHost. */
    private static final String CAR_APP_HOST_ID = "testauto:car-app-host";

    /** The Google app's own car screens (Gemini's dashboard) bound for our app, by class. */
    private static final Map<String, ServiceConnection> lent = new HashMap<>();

    private AssistantPlate() { }

    /**
     * The assistant's car screens other than the plate are Car App Library services that only
     * Android Auto's signature may bind. The Google app may bind its own: it does so here, and
     * our app talks to the service through the binder it is handed.
     */
    private static boolean lend(Application app, Intent start) {
        ComponentName component = start.getComponent();
        if (component == null || !app.getPackageName().equals(component.getPackageName())) return false;
        Intent bind = new Intent(CAR_APP_SERVICE).setComponent(component);
        // Marks the binding as our app's (HostedApp), so that the host check takes our uid.
        if (Build.VERSION.SDK_INT >= 29) bind.setIdentifier(CAR_APP_HOST_ID);
        if (app.getPackageManager().resolveService(bind, 0) == null) return false;
        String key = component.getClassName();
        synchronized (lent) {
            ServiceConnection old = lent.remove(key);
            if (old != null) try { app.unbindService(old); } catch (Throwable ignored) { }
        }
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) {
                ServiceConnection self = this;
                // Our app's way to let go of it.
                Binder release = new Binder() {
                    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                        synchronized (lent) {
                            if (lent.get(key) == self) lent.remove(key);
                            else return true;
                        }
                        try { app.unbindService(self); } catch (Throwable ignored) { }
                        return true;
                    }
                };
                Bundle binders = new Bundle();
                binders.putBinder(EXTRA_APP, service);
                binders.putBinder(EXTRA_RELEASE, release);
                tell(app, new Intent(ACTION_LENT).putExtra(EXTRA_INTENT, start).putExtras(binders));
            }
            @Override public void onServiceDisconnected(ComponentName name) { }
        };
        synchronized (lent) { lent.put(key, connection); }
        if (app.bindService(bind, connection, Context.BIND_AUTO_CREATE)) return true;
        synchronized (lent) { if (lent.get(key) == connection) lent.remove(key); }
        try { app.unbindService(connection); } catch (Throwable ignored) { }
        return false;
    }

    private static void tell(Application app, Intent told) {
        told.setPackage(OUR_APP);
        // Our app listens only to what carries the token it gives the Google app alone.
        try {
            android.os.Bundle answer = app.getContentResolver().call(OUR_SESSION, "token", null, null);
            if (answer != null) told.putExtra(EXTRA_TOKEN, answer.getString("token"));
        } catch (Throwable t) {
            Log.w("AAHook-UI", "no token from our app", t);
        }
        if (Build.VERSION.SDK_INT >= 34) {
            app.sendBroadcast(told, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
        } else {
            app.sendBroadcast(told);
        }
    }

    /**
     * True if our app has been told to start [start]: the voice plate, or in the Google app any car
     * screen its assistant opens (Maps with a destination, ...).
     */
    static boolean take(Intent start) {
        ComponentName component = start.getComponent();
        boolean plate = component != null && component.getClassName().endsWith("VoicePlateCarService");
        String current = AndroidAppHelper.currentPackageName();
        if (!plate && !(GOOGLE_APP.equals(current) || current != null && current.startsWith(GOOGLE_APP + "."))) return false;
        Application app = AndroidAppHelper.currentApplication();
        if (app == null) return false;
        try {
            if (!plate && lend(app, start)) return true;
            tell(app, new Intent(plate ? ACTION : ACTION_CAR_INTENT).putExtra(EXTRA_INTENT, start));
            return true;
        } catch (Throwable t) {
            Log.w("AAHook-UI", "can't pass the car screen on", t);
            return false;
        }
    }
}
