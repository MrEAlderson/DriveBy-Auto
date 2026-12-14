package de.marcely.aahook.gearhead;

import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.util.Log;

/**
 * Our stand-in for gearhead's {@code com.google.android.gms.car.ICar}: the car service Maps' gms-car
 * client obtains from the startup service (IStartup.getCarService) and drives. Transaction numbers
 * and parcel layouts are the observable wire format of that AIDL interface.
 *
 * Everything we have no answer for yet replies "no exception" with empty values and is logged
 * (tag AAHook-UI) so the next missing piece shows up.
 */
public class CarService extends Binder {

    private static final String TAG = "AAHook-UI";
    private static final String DESCRIPTOR = "com.google.android.gms.car.ICar";
    private static final String CONNECTION_LISTENER = "com.google.android.gms.car.ICarConnectionListener";

    static final int TX_GET_CAR_INFO = 1;
    static final int TX_GET_CAR_UI_INFO = 2;
    static final int TX_REGISTER_CONNECTION_LISTENER = 5;
    static final int TX_UNREGISTER_CONNECTION_LISTENER = 6;
    static final int TX_CAR_MODULE_FEATURES = 55;
    static final int TX_GET_CAR_MESSAGE_SERVICE = 17;
    static final int TX_GET_DISPLAY_MANAGER = 77;
    static final int TX_GET_WINDOW_SERVICE = 47;
    static final int TX_START_CAR_ACTIVITY = 10;

    /** Transactions that hand back a sub-service binder (gms-car's get*Service()). */
    private static final int[] BINDER_GETTERS = {
            7, 8, 9, 11, 12, 13, 14, 15, 16, 17, 18, 26, 27, 28, 30, 31, 32, 33, 35, 36, 38, 39, 42, 43,
            44, 45, 46, 47, 49, 50, 51, 52, 53, 54, 57, 58, 59, 60, 61, 62, 63, 64, 67, 70, 73, 74, 77,
            86, 89, 90, 95, 98, 99, 100, 102, 106, 108,
    };

    private static final int CONNECTION_TYPE = 1;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final java.util.Map<Integer, Binder> subServices = new java.util.HashMap<>();

    private static boolean isGetter(int code) {
        for (int c : BINDER_GETTERS) if (c == code) return true;
        return false;
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        Log.d(TAG, "ICar.onTransact code=" + code + " dataSize=" + data.dataSize());
        try {
            switch (code) {
                case TX_GET_CAR_INFO:
                    reply.writeNoException();
                    reply.writeInt(1);
                    SafeParcels.writeCarInfo(reply);
                    return true;
                case TX_GET_CAR_UI_INFO:
                    reply.writeNoException();
                    reply.writeInt(1);
                    SafeParcels.writeCarUiInfo(reply);
                    return true;
                case TX_REGISTER_CONNECTION_LISTENER: {
                    data.enforceInterface(DESCRIPTOR);
                    final IBinder listener = data.readStrongBinder();
                    if (reply != null) reply.writeNoException();
                    if (listener != null) {
                        // The car is "already connected": say so once the registration has returned.
                        main.post(new Runnable() {
                            @Override public void run() { notifyConnected(listener); }
                        });
                    }
                    return true;
                }
                case TX_UNREGISTER_CONNECTION_LISTENER:
                    if (reply != null) reply.writeNoException();
                    return true;
                case TX_CAR_MODULE_FEATURES:
                    reply.writeNoException();
                    reply.writeStringList(new java.util.ArrayList<String>());
                    return true;
                case TX_START_CAR_ACTIVITY:
                    data.enforceInterface(DESCRIPTOR);
                    reply.writeNoException();
                    // Only the assistant's voice plate is taken: our app shows it (AssistantBridge).
                    if (data.readInt() != 0) {
                        android.content.Intent start = android.content.Intent.CREATOR.createFromParcel(data);
                        if (AssistantPlate.take(start)) reply.writeInt(1);
                    }
                    return true;
                default:
                    if (reply != null) {
                        reply.writeNoException();
                        if (isGetter(code)) reply.writeStrongBinder(subService(code));
                    }
                    return true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "ICar code=" + code + " failed", t);
            if (reply != null) reply.writeNoException();
            return true;
        }
    }

    private synchronized Binder subService(int code) {
        Binder b = subServices.get(code);
        if (b == null) {
            if (code == TX_GET_CAR_MESSAGE_SERVICE) b = new CarMessageBinder();
            else if (code == TX_GET_DISPLAY_MANAGER) b = new CarDisplayManagerBinder();
            else if (code == TX_GET_WINDOW_SERVICE) b = new CarWindowBinder();
            else b = new StartupBinder.TraceBinder("ICar.service" + code);
            subServices.put(code, b);
        }
        return b;
    }

    /** ICarConnectionListener.onConnected(int connectionType), transaction 1. */
    private static void notifyConnected(IBinder listener) {
        Parcel d = Parcel.obtain();
        try {
            d.writeInterfaceToken(CONNECTION_LISTENER);
            d.writeInt(CONNECTION_TYPE);
            listener.transact(1, d, null, IBinder.FLAG_ONEWAY);
            Log.i(TAG, "told the car listener it is connected");
        } catch (Throwable t) {
            Log.w(TAG, "could not notify the car listener", t);
        } finally {
            d.recycle();
        }
    }
}
