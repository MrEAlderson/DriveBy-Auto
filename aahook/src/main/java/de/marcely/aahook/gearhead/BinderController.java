package de.marcely.aahook.gearhead;

import android.os.Binder;
import android.os.Parcel;
import android.util.Log;

/**
 * A car-UI chrome controller that Maps drives as an AIDL {@link android.os.IBinder}. We don't know
 * each controller's transaction protocol yet, so this logs every transaction code and replies with
 * a bare "no exception", revealing (in logcat, tag AAHook-UI) which codes Maps calls so the real
 * replies can be filled in.
 */
public class BinderController extends Binder {

    private static final String TAG = "AAHook-UI";
    private final String name;

    public BinderController(String name) {
        this.name = name;
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
        Log.i(TAG, name + ".onTransact code=" + code + " " + describe(data));
        if (reply != null) reply.writeNoException();
        return true;
    }

    private static String describe(Parcel data) {
        int pos = data.dataPosition();
        try {
            data.setDataPosition(0);
            data.readInt(); data.readInt(); data.readInt();
            return data.readString() + " size=" + data.dataSize();
        } catch (Throwable t) {
            return "size=" + data.dataSize();
        } finally {
            data.setDataPosition(pos);
        }
    }
}
