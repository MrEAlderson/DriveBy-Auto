package de.marcely.aahook;

import android.app.BroadcastOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Which projection app (Maps, or any other car screen we can host) our app is hosting in this
 * process, and the way to tell our app something from inside it.
 */
final class HostedApp {

    /** The app's context while it is our app that hosts it, else null. */
    private static volatile Context hosted;

    private HostedApp() { }

    static void set(Context app) {
        hosted = app == null ? null : app.getApplicationContext();
    }

    static Context get() {
        return hosted;
    }

    /** From Android 14 on our app only listens to a broadcast that says it is from the hosted app. */
    static void send(Context app, Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            app.sendBroadcast(intent, null,
                    BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
        } else {
            app.sendBroadcast(intent);
        }
    }
}
