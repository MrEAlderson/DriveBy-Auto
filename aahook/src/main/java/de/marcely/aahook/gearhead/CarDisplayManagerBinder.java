package de.marcely.aahook.gearhead;

import android.os.Binder;
import android.os.Parcel;
import android.util.Log;

/**
 * Our stand-in for gms-car's ICarDisplayManager and the one ICarDisplay it hands out. Maps asks the
 * car for them as soon as it counts as connected, which following its guidance makes it do, and
 * crashes without an answer. The same as the app's ProjectionHost answers for the car screen.
 */
public class CarDisplayManagerBinder extends Binder {

    private static final String TAG = "AAHook-UI";

    private static final int TX_MANAGER_GET_DISPLAY = 3;
    private static final int TX_DISPLAY_GET_CAR_UI_INFO = 3;

    private final Binder display = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            Log.d(TAG, "ICarDisplay.onTransact code=" + code);
            if (reply == null) return true;
            reply.writeNoException();
            if (code == TX_DISPLAY_GET_CAR_UI_INFO) {
                reply.writeInt(1);
                try {
                    SafeParcels.writeCarUiInfo(reply);
                } catch (Throwable t) {
                    Log.w(TAG, "CarUiInfo failed", t);
                }
            }
            return true;
        }
    };

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        Log.d(TAG, "ICarDisplayManager.onTransact code=" + code);
        if (reply == null) return true;
        reply.writeNoException();
        if (code == TX_MANAGER_GET_DISPLAY) reply.writeStrongBinder(display);
        return true;
    }
}
