package de.marcely.aahook.gearhead;

import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.util.Log;

/**
 * Our stand-in for {@code com.google.android.gms.car.ICarMessage}, only as far as Maps needs it: the
 * navigation focus. Once a client follows Maps' guidance (MapsNavigation in the app), Maps takes it
 * that Android Auto is there and asks the car whether it may guide, waiting for the answer before it
 * starts a route. There is no other navigation in our car to ask about, so the answer is yes.
 */
public class CarMessageBinder extends Binder {

    private static final String TAG = "AAHook-UI";
    private static final String DESCRIPTOR = "com.google.android.gms.car.ICarMessage";
    private static final String CALLBACK = "com.google.android.gms.car.ICarMessageCallback";

    private static final int TX_ACQUIRE_CATEGORY = 3;
    private static final int TX_SEND_INTEGER = 4;
    private static final int CALLBACK_INTEGER = 1;

    private static final int CATEGORY_NAVIGATION_FOCUS = 1;
    private static final int KEY_FOCUS = 0;
    private static final int FOCUS_OURS = 1;

    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        // Whatever a newer Maps asks, it gets an answer, and Maps isn't taken down by us.
        try {
            return answer(code, data, reply);
        } catch (Throwable t) {
            Log.w(TAG, "ICarMessage code=" + code + " failed", t);
            if (reply != null) reply.writeNoException();
            return true;
        }
    }

    private boolean answer(int code, Parcel data, Parcel reply) {
        Log.d(TAG, "ICarMessage.onTransact code=" + code);
        if (code != TX_ACQUIRE_CATEGORY && code != TX_SEND_INTEGER) {
            if (reply != null) reply.writeNoException();
            return true;
        }
        data.enforceInterface(DESCRIPTOR);
        final IBinder listener = data.readStrongBinder();
        final int category = data.readInt();
        if (reply != null) {
            reply.writeNoException();
            if (code == TX_ACQUIRE_CATEGORY) reply.writeInt(1);
        }
        if (code == TX_SEND_INTEGER && category == CATEGORY_NAVIGATION_FOCUS && listener != null) {
            // Once the request has returned, as a car would answer it.
            main.post(new Runnable() {
                @Override public void run() { grant(listener); }
            });
        }
        return true;
    }

    private static void grant(IBinder listener) {
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(CALLBACK);
            data.writeInt(CATEGORY_NAVIGATION_FOCUS);
            data.writeInt(KEY_FOCUS);
            data.writeInt(FOCUS_OURS);
            listener.transact(CALLBACK_INTEGER, data, null, IBinder.FLAG_ONEWAY);
            Log.i(TAG, "granted the navigation focus");
        } catch (Throwable t) {
            Log.w(TAG, "could not grant the navigation focus", t);
        } finally {
            data.recycle();
        }
    }
}
