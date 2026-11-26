package de.marcely.aahook.gh;

import android.os.Binder;
import android.os.Parcel;
import android.util.Log;

/**
 * Stand-in for gearhead's car "startup" service binder (com.google.android.gms.car.startup.IStartup
 * and the car-activity host it exposes). Maps' embedded gms-car client binds gearhead's
 * GearheadCarStartupService to launch its map CarActivity onto the projected display. gearhead isn't
 * installed, so we supply this binder and log every transaction to learn the protocol.
 */
public class StartupBinder extends Binder {

    private static final String TAG = "AAHook-UI";

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        Log.i(TAG, "Startup.onTransact code=" + code + " flags=" + flags + " dataSize=" + data.dataSize());
        if (reply != null) reply.writeNoException();
        return true;
    }
}
