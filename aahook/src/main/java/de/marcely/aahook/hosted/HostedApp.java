package de.marcely.aahook.hosted;

import android.app.BroadcastOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import java.util.HashSet;
import java.util.Set;
import de.marcely.aahook.maps.MapsScreenReader;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Whether it is our app that is the car host of this process, and not a real Android Auto, and the
 * way to tell our app something from inside it. What changes how an app behaves asks here first.
 *
 * <p>Projection apps (Maps and others): [get], set as the host binds the projection service and
 * again with each call it makes to it. Car App Library apps: [carAppHosted].
 */
public final class HostedApp {

    /** The app's context while it is our app that hosts it, else null. */
    private static volatile Context hosted;

    /** What our app's CarAppHost binds a car app's service with. */
    private static final String CAR_APP_HOST_ID = "testauto:car-app-host";

    /** Every binding the services of this process currently have, one for each distinct intent. */
    private static final Set<Intent.FilterComparison> bindings = new HashSet<>();
    private static boolean watching;

    private HostedApp() { }

    /** Starts keeping track of who binds this process' services. */
    public static synchronized void watchBindings() {
        // Only from Android 10 on does an intent carry the identifier that tells our app's apart.
        if (watching || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;
        watching = true;
        try {
            // Where the system tells a process of any service being bound and let go: this holds
            // for every car app, however its own code is named.
            Class<?> thread = XposedHelpers.findClass("android.app.ActivityThread", null);
            watch(thread, "handleBindService", true);
            watch(thread, "handleUnbindService", false);
        } catch (Throwable t) {
            XposedBridge.log("AAHook: can't watch the service bindings: " + t);
        }
    }

    private static void watch(Class<?> thread, String method, final boolean bound) {
        XposedBridge.hookAllMethods(thread, method, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    Intent intent = (Intent) XposedHelpers.getObjectField(p.args[0], "intent");
                    if (intent != null) {
                        note(new Intent.FilterComparison(intent.cloneFilter()), bound);
                        // Our host has bound a car app: its process holds on to it (see CarAppKeep).
                        if (bound && CAR_APP_HOST_ID.equals(intent.getIdentifier())) {
                            CarAppKeep.onHostBound(intent.cloneFilter());
                        }
                    }
                } catch (Throwable t) {
                    XposedBridge.log("AAHook: " + method + " hook: " + t);
                }
            }
        });
    }

    private static synchronized void note(Intent.FilterComparison binding, boolean bound) {
        if (bound) bindings.add(binding);
        else bindings.remove(binding);
    }

    /**
     * Whether our app is bound to a car app service of this process, and nobody else is bound to
     * that same service (a real Android Auto would be). Always false below Android 10.
     */
    public static synchronized boolean carAppHosted() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false;
        for (Intent.FilterComparison ours : bindings) {
            if (!CAR_APP_HOST_ID.equals(ours.getIntent().getIdentifier())) continue;
            boolean shared = false;
            for (Intent.FilterComparison other : bindings) {
                if (!CAR_APP_HOST_ID.equals(other.getIntent().getIdentifier())
                        && ours.getIntent().getComponent() != null
                        && ours.getIntent().getComponent().equals(other.getIntent().getComponent())) {
                    shared = true;
                }
            }
            if (!shared) return true;
        }
        return false;
    }

    /** What our app's ProjectionHost binds a projection service (Maps' car screen) with. */
    private static final String PROJECTION_HOST_ID = "testauto:projection-host";

    /** Whether our app is bound to a projection service of this process right now. */
    public static synchronized boolean projectionHosted() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false;
        for (Intent.FilterComparison binding : bindings) {
            if (PROJECTION_HOST_ID.equals(binding.getIntent().getIdentifier())) return true;
        }
        return false;
    }

    public static void set(Context app) {
        hosted = app == null ? null : app.getApplicationContext();
        if (hosted != null) MapsScreenReader.onHosted();
    }

    public static Context get() {
        return hosted;
    }

    /** From Android 14 on our app only listens to a broadcast that says it is from the hosted app. */
    public static void send(Context app, Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            app.sendBroadcast(intent, null,
                    BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
        } else {
            app.sendBroadcast(intent);
        }
    }
}
