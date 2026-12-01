package de.marcely.aahook;

import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * The mic in Maps' car screen, while our app hosts it.
 *
 * <p>Maps asks Android Auto to listen: it calls {@code startVoiceSearch} on the voice search
 * controller of Android Auto's car-UI SDK ({@code CarUiEntry.getVoiceSearchController()}, an
 * {@code com.google.android.apps.auto.sdk.IVoiceSearchController}). With no car connected to
 * Android Auto, nothing comes of that. We answer this one call by telling our app, which listens
 * and hands Maps what was said. In a real car the controller is left as it is.
 */
final class MapsVoice {

    private static final String TAG = "AAHook";
    private static final String GETTER = "getVoiceSearchController";
    private static final String DESCRIPTOR = "com.google.android.apps.auto.sdk.IVoiceSearchController";
    /** Set in the request by Maps' mic for searching. */
    private static final String SEARCH_MIC = "gmm_mic";
    /** startVoiceSearch(Bundle), the controller's first method. */
    private static final int TX_START_VOICE_SEARCH = 1;
    /** Matches CarProjectionActivity in our app. */
    private static final String ACTION = "de.marcely.testauto.action.MAPS_VOICE_SEARCH";

    /** Maps' context while it is our app that hosts it, else null. */
    private static volatile Context hosted;
    private static final Set<Method> hooked = new HashSet<>();

    static void setHosted(Context maps) {
        hosted = maps == null ? null : maps.getApplicationContext();
    }

    /** The app's context while our app hosts it, else null. */
    static Context hosted() {
        return hosted;
    }

    /** [entry] is the CarUiEntry class Maps has just loaded, before it asks it for anything. */
    static synchronized void hook(Class<?> entry) {
        for (Class<?> c = entry; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method method : c.getDeclaredMethods()) {
                if (!GETTER.equals(method.getName()) || method.getParameterTypes().length != 0
                        || !hooked.add(method)) {
                    continue;
                }
                try {
                    XposedBridge.hookMethod(method, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            Object own = p.getResult();
                            if (HostedApp.get() != null && (own == null || own instanceof IBinder)) {
                                p.setResult(controller((IBinder) own));
                            }
                        }
                    });
                    XposedBridge.log(TAG + ": voice search hook on " + c.getName());
                } catch (Throwable t) {
                    XposedBridge.log(TAG + ": voice search hook failed: " + t);
                }
            }
        }
    }

    /** Takes over starting a voice search; everything else still goes to [own]. */
    private static IBinder controller(final IBinder own) {
        return new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                    throws RemoteException {
                Context maps = HostedApp.get();
                if (code == TX_START_VOICE_SEARCH && maps != null && isSearch(data)) {
                    XposedBridge.log(TAG + ": Maps asked for a voice search");
                    HostedApp.send(maps, new Intent(ACTION).setPackage(AndroidAutoSpoof.OUR_APP));
                    if (reply != null) reply.writeNoException();
                    return true;
                }
                if (own != null) return own.transact(code, data, reply, flags);
                if (reply != null) reply.writeNoException();
                return true;
            }
        };
    }
    /**
     * Whether this is the mic for searching. Maps listens through the same call for other things,
     * such as reports during a trip: what is said there must not become a destination. Leaves
     * [data] as it was, to be passed on.
     */
    private static boolean isSearch(Parcel data) {
        int start = data.dataPosition();
        try {
            data.enforceInterface(DESCRIPTOR);
            if (data.readInt() == 0) return false;
            Bundle request = Bundle.CREATOR.createFromParcel(data);
            return request.getBoolean(SEARCH_MIC);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": could not read Maps' voice search request: " + t);
            return false;
        } finally {
            data.setDataPosition(start);
        }
    }

    private MapsVoice() {
    }
}
