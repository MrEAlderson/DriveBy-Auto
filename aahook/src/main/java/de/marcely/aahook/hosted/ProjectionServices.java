package de.marcely.aahook.hosted;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import java.util.ArrayList;
import java.util.List;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Finds out whether an app has a car screen of the kind our app can host: an exported service that
 * a projection host binds (the app declares it for CATEGORY_PROJECTION). Read from the app's own
 * manifest, so it holds for any app that has one, and for patched copies under another name.
 */
public final class ProjectionServices {

    static final String CATEGORY = "com.google.android.gms.car.category.CATEGORY_PROJECTION";

    private ProjectionServices() { }

    /** Class names of [pkg]'s exported projection services; empty if it has none or they can't be read. */
    public static List<String> of(String pkg) {
        List<String> names = new ArrayList<>();
        try {
            Object thread = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", null), "currentActivityThread");
            Context system = (Context) XposedHelpers.callMethod(thread, "getSystemContext");
            Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(CATEGORY).setPackage(pkg);
            for (ResolveInfo info : system.getPackageManager().queryIntentServices(intent, 0)) {
                ServiceInfo service = info.serviceInfo;
                if (service != null && service.exported && !names.contains(service.name)) names.add(service.name);
            }
        } catch (Throwable t) {
            XposedBridge.log("AAHook: can't read the projection services of " + pkg + ": " + t);
        }
        return names;
    }
}
