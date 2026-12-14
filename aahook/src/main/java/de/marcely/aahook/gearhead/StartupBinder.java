package de.marcely.aahook.gearhead;

import android.os.Binder;
import android.os.Parcel;
import android.util.Log;

/**
 * Stand-in for gearhead's car "startup" service binder (com.google.android.gms.car.startup.IStartup).
 * Transaction 13 is getCarService(): it must return the ICar binder.
 */
public class StartupBinder extends Binder {

    private static final String TAG = "AAHook-UI";
    private final Binder car = new CarService();

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        Log.d(TAG, "Startup.onTransact code=" + code + " flags=" + flags + " dataSize=" + data.dataSize());
        if (reply != null) {
            reply.writeNoException();
            if (code == 13) reply.writeStrongBinder(car);
        }
        return true;
    }

    /** Logs every transaction and answers with a bare "no exception". */
    static class TraceBinder extends Binder {
        private final String name;
        TraceBinder(String name) { this.name = name; }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            Log.d(TAG, name + ".onTransact code=" + code + " flags=" + flags + " dataSize=" + data.dataSize()
                    + " uid=" + Binder.getCallingUid());
            if (reply != null) reply.writeNoException();
            return true;
        }
    }
}
