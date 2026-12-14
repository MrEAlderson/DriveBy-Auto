package de.marcely.aahook.gearhead;

import android.content.res.Resources;
import android.os.Binder;
import android.os.Parcel;
import android.util.DisplayMetrics;
import android.util.Log;

/**
 * The part of the car service that tells about a car display (the getter is ICar's transaction 47).
 * The Google app's assistant asks it for the display's size before it takes a session, and gives up
 * without one.
 */
public final class CarWindowBinder extends Binder {

    private static final String TAG = "AAHook-UI";
    private static final int TX_GET_DISPLAY_SIZE = 9;

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        Log.d(TAG, "ICar.window.onTransact code=" + code + " dataSize=" + data.dataSize());
        if (reply != null) {
            reply.writeNoException();
            if (code == TX_GET_DISPLAY_SIZE) {
                DisplayMetrics metrics = Resources.getSystem().getDisplayMetrics();
                reply.writeInt(1); // a Point follows
                reply.writeInt(metrics.widthPixels);
                reply.writeInt(metrics.heightPixels);
            }
        }
        return true;
    }
}
