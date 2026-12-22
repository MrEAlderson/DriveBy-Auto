package de.marcely.aahook.assistant;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.util.ArrayList;
import java.util.List;

/**
 * "Play ... on YouTube Music" with a patched copy of the app installed (Morphe, ReVanced): Gemini
 * only knows Google's own package, looks for the player in it and gives up. In our car it finds the
 * copy instead, also where both are installed; without a copy nothing changes. The naming is that
 * of our app's AppCopies.
 *
 * Google's servers answer some requests themselves ("you need to install YouTube Music"), going by
 * the installed apps Gemini tells them of: where only the copy is there, it is listed as Google's
 * own too ([standIn]).
 */
final class PatchedPlayers {

    private static final String BROWSER = "android.media.browse.MediaBrowserService";
    private static final String GOOGLE = "com.google";
    /** The players of Google's that get patched under another name. */
    private static final String[] STOCK = {"com.google.android.apps.youtube.music", "com.google.android.youtube"};
    /** Patchers by their part in the package name, the preferred one first. */
    private static final String[] PATCHERS = {"morphe", "revanced", "rvx"};

    private PatchedPlayers() { }

    static void install(final AssistantBridge.RealAa realAa) {
        Class<?> apm = XposedHelpers.findClassIfExists("android.app.ApplicationPackageManager", null);
        if (apm != null) XposedBridge.hookAllMethods(apm, "queryIntentServices", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (p.args.length == 0 || !(p.args[0] instanceof Intent)) return;
                    Intent intent = (Intent) p.args[0];
                    String wanted = intent.getPackage();
                    if (!BROWSER.equals(intent.getAction()) || !isStock(wanted) || !AssistantBridge.ours(realAa)) return;
                    // Asked for every package: this hook leaves that one alone.
                    List<ResolveInfo> all = ((PackageManager) p.thisObject).queryIntentServices(new Intent(BROWSER), 0);
                    ResolveInfo best = null;
                    for (ResolveInfo found : all) {
                        if (found.serviceInfo == null || !isCopy(found.serviceInfo.packageName, wanted)) continue;
                        if (best == null || rank(found.serviceInfo.packageName) < rank(best.serviceInfo.packageName)) best = found;
                    }
                    if (best == null) return;
                    List<ResolveInfo> result = new ArrayList<>();
                    result.add(best);
                    p.setResult(result);
                    XposedBridge.log("AAHook: the assistant plays " + wanted + " in " + best.serviceInfo.packageName);
                } catch (Throwable t) {
                    XposedBridge.log("AAHook: patched player: " + t);
                }
            }
        });
        if (apm != null) standIn(apm, realAa);
        forgetOldAppList(realAa);
        // It knows the running player again ("next song") by Google's name.
        XposedBridge.hookAllMethods(android.media.session.MediaController.class, "getPackageName", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!(p.getResult() instanceof String)) return;
                for (String stock : STOCK) {
                    if (!isCopy((String) p.getResult(), stock)) continue;
                    if (AssistantBridge.ours(realAa)) p.setResult(stock);
                    return;
                }
            }
        });
    }

    /**
     * Set while one of the hooks below works on this thread: to know whether a real Android Auto is
     * there the module goes through the installed apps itself, which would call them again without end.
     */
    private static final ThreadLocal<Boolean> busy = new ThreadLocal<>();

    /** Answers questions about a player of Google's that isn't installed with its patched copy. */
    private static void standIn(Class<?> apm, final AssistantBridge.RealAa realAa) {
        XC_MethodHook one = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                boolean missing = p.getThrowable() instanceof PackageManager.NameNotFoundException
                        || !p.hasThrowable() && p.getResult() == null;
                if (!missing || p.args.length == 0 || !(p.args[0] instanceof String) || !isStock((String) p.args[0])) return;
                if (busy.get() != null) return;
                busy.set(true);
                try {
                    if (!AssistantBridge.ours(realAa)) return;
                    String copy = copyOf((PackageManager) p.thisObject, (String) p.args[0]);
                    if (copy == null) return;
                    Object[] args = p.args.clone();
                    args[0] = copy;
                    Object found = ((java.lang.reflect.Method) p.method).invoke(p.thisObject, args);
                    if (found != null) p.setResult(renamed(found, (String) p.args[0]));
                } catch (Throwable t) {
                    XposedBridge.log("AAHook: patched player's package: " + t);
                } finally {
                    busy.remove();
                }
            }
        };
        for (String name : new String[] {"getPackageInfo", "getPackageInfoAsUser", "getApplicationInfo",
                "getApplicationInfoAsUser", "getLaunchIntentForPackage"}) {
            XposedBridge.hookAllMethods(apm, name, one);
        }
        XC_MethodHook all = new XC_MethodHook() {
            @SuppressWarnings("unchecked")
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!(p.getResult() instanceof List) || busy.get() != null) return;
                busy.set(true);
                try {
                    if (!AssistantBridge.ours(realAa)) return;
                    List<Object> result = null;
                    for (String stock : STOCK) {
                        Object copy = null;
                        for (Object info : (List<Object>) p.getResult()) {
                            String pkg = packageOf(info);
                            if (stock.equals(pkg)) {
                                copy = null;
                                break;
                            }
                            if (pkg != null && isCopy(pkg, stock) && (copy == null || rank(pkg) < rank(packageOf(copy)))) copy = info;
                        }
                        if (copy == null) continue;
                        if (result == null) result = new ArrayList<>((List<Object>) p.getResult());
                        result.add(renamed(copy, stock));
                    }
                    if (result != null) p.setResult(result);
                } catch (Throwable t) {
                    XposedBridge.log("AAHook: patched players among the apps: " + t);
                } finally {
                    busy.remove();
                }
            }
        };
        for (String name : new String[] {"getInstalledPackages", "getInstalledPackagesAsUser",
                "getInstalledApplications", "getInstalledApplicationsAsUser"}) {
            XposedBridge.hookAllMethods(apm, name, all);
        }
        // Of those, Gemini takes the ones with an icon on the home screen.
        XC_MethodHook icons = new XC_MethodHook() {
            @SuppressWarnings("unchecked")
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!(p.getResult() instanceof List) || p.args.length == 0 || !(p.args[0] instanceof Intent) || busy.get() != null) return;
                Intent intent = (Intent) p.args[0];
                if (!Intent.ACTION_MAIN.equals(intent.getAction()) || !intent.hasCategory(Intent.CATEGORY_LAUNCHER)) return;
                String pkg = intent.getPackage();
                List<ResolveInfo> found = (List<ResolveInfo>) p.getResult();
                if (pkg != null && (!isStock(pkg) || !found.isEmpty())) return;
                busy.set(true);
                try {
                    if (!AssistantBridge.ours(realAa)) return;
                    PackageManager pm = (PackageManager) p.thisObject;
                    if (pkg != null) {
                        // To start it: that is the copy's own.
                        String copy = copyOf(pm, pkg);
                        if (copy != null) p.setResult(pm.queryIntentActivities(new Intent(intent).setPackage(copy), 0));
                        return;
                    }
                    List<ResolveInfo> result = new ArrayList<>(found);
                    for (String stock : STOCK) {
                        ResolveInfo copy = null;
                        for (ResolveInfo info : found) {
                            if (info.activityInfo == null) continue;
                            String name = info.activityInfo.packageName;
                            if (stock.equals(name)) {
                                copy = null;
                                break;
                            }
                            if (isCopy(name, stock) && (copy == null || rank(name) < rank(copy.activityInfo.packageName))) copy = info;
                        }
                        if (copy == null) continue;
                        ResolveInfo icon = new ResolveInfo(copy);
                        icon.activityInfo = new android.content.pm.ActivityInfo(copy.activityInfo);
                        icon.activityInfo.packageName = stock;
                        icon.activityInfo.applicationInfo = (android.content.pm.ApplicationInfo) renamed(copy.activityInfo.applicationInfo, stock);
                        result.add(icon);
                    }
                    if (result.size() > found.size()) p.setResult(result);
                } catch (Throwable t) {
                    XposedBridge.log("AAHook: patched players among the icons: " + t);
                } finally {
                    busy.remove();
                }
            }
        };
        XposedBridge.hookAllMethods(apm, "queryIntentActivities", icons);
        XposedBridge.hookAllMethods(apm, "queryIntentActivitiesAsUser", icons);
        // Gemini keeps its list of the apps and only asks what has changed since: the stand-ins, it is
        // told each time, as it may have looked before they were there. It then finds the same version.
        XposedBridge.hookAllMethods(apm, "getChangedPackages", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (busy.get() != null) return;
                busy.set(true);
                try {
                    if (p.hasThrowable() || p.args.length != 1 || !(p.args[0] instanceof Integer) || !AssistantBridge.ours(realAa)) return;
                    PackageManager pm = (PackageManager) p.thisObject;
                    android.content.pm.ChangedPackages changed = (android.content.pm.ChangedPackages) p.getResult();
                    List<String> names = new ArrayList<>();
                    if (changed != null) names.addAll(changed.getPackageNames());
                    boolean added = false;
                    for (String stock : STOCK) {
                        if (names.contains(stock)) continue;
                        if (copyOf(pm, stock) == null) continue;
                        names.add(stock);
                        added = true;
                    }
                    if (!added) return;
                    int sequence = changed != null ? changed.getSequenceNumber() : (Integer) p.args[0];
                    p.setResult(new android.content.pm.ChangedPackages(sequence, names));
                } catch (Throwable t) {
                    XposedBridge.log("AAHook: patched players among the changes: " + t);
                } finally {
                    busy.remove();
                }
            }
        });
    }

    /** Gemini's own list of the installed apps, one for each account. */
    private static final String APP_LIST = "InstalledAppsCache.pb";

    /**
     * Gemini tells of the apps from a list it made once and hardly ever looks through again. One
     * from before the stand-ins is thrown away as the app starts: it is made anew.
     */
    private static void forgetOldAppList(final AssistantBridge.RealAa realAa) {
        XposedBridge.hookAllMethods(android.app.Instrumentation.class, "callApplicationOnCreate", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    android.app.Application app = (android.app.Application) p.args[0];
                    if (!AssistantBridge.isGoogleApp(app.getPackageName()) || !AssistantBridge.ours(realAa)) return;
                    java.io.File[] accounts = new java.io.File(app.getFilesDir(), "accounts").listFiles();
                    if (accounts == null) return;
                    for (java.io.File account : accounts) {
                        java.io.File list = new java.io.File(account, APP_LIST);
                        if (!list.isFile() || !isOutdated(app.getPackageManager(), list)) continue;
                        XposedBridge.log("AAHook: Gemini's list of the apps is made anew: " + list.delete());
                    }
                } catch (Throwable t) {
                    XposedBridge.log("AAHook: Gemini's list of the apps: " + t);
                }
            }
        });
    }

    /** Whether [list] lacks a player of Google's that a patched copy stands in for. */
    private static boolean isOutdated(PackageManager pm, java.io.File list) throws java.io.IOException {
        String text = null;
        for (String stock : STOCK) {
            if (copyOf(pm, stock) == null) continue;
            if (text == null) text = new String(java.nio.file.Files.readAllBytes(list.toPath()), java.nio.charset.StandardCharsets.ISO_8859_1);
            if (!text.contains(stock)) return true;
        }
        return false;
    }

    /** The preferred patched copy of [stock] installed; null if there is none. */
    private static String copyOf(PackageManager pm, String stock) {
        String best = null;
        for (ResolveInfo found : pm.queryIntentServices(new Intent(BROWSER), 0)) {
            String pkg = found.serviceInfo == null ? null : found.serviceInfo.packageName;
            if (pkg != null && isCopy(pkg, stock) && (best == null || rank(pkg) < rank(best))) best = pkg;
        }
        return best;
    }

    private static String packageOf(Object info) {
        if (info instanceof android.content.pm.PackageInfo) return ((android.content.pm.PackageInfo) info).packageName;
        return info instanceof android.content.pm.ApplicationInfo ? ((android.content.pm.ApplicationInfo) info).packageName : null;
    }

    /** A copy of [info] (Android may hand out the same one again) going by the name [stock]; an Intent stays as it is. */
    private static Object renamed(Object info, String stock) {
        if (info instanceof android.content.pm.ApplicationInfo) {
            android.content.pm.ApplicationInfo app = new android.content.pm.ApplicationInfo((android.content.pm.ApplicationInfo) info);
            app.packageName = stock;
            return app;
        }
        if (!(info instanceof android.content.pm.PackageInfo)) return info;
        android.os.Parcel parcel = android.os.Parcel.obtain();
        try {
            ((android.content.pm.PackageInfo) info).writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            android.content.pm.PackageInfo renamed = android.content.pm.PackageInfo.CREATOR.createFromParcel(parcel);
            renamed.packageName = stock;
            if (renamed.applicationInfo != null) renamed.applicationInfo.packageName = stock;
            return renamed;
        } finally {
            parcel.recycle();
        }
    }

    private static boolean isStock(String pkg) {
        for (String stock : STOCK) if (stock.equals(pkg)) return true;
        return false;
    }

    /** `app.morphe.android.apps.youtube.music`, or Google's name with the patcher's behind it. */
    private static boolean isCopy(String pkg, String stock) {
        if (pkg.equals(stock)) return false;
        if (pkg.endsWith(stock.substring(GOOGLE.length()))) return true;
        return pkg.startsWith(stock + ".") && rank(pkg) < PATCHERS.length;
    }

    private static int rank(String pkg) {
        for (int i = 0; i < PATCHERS.length; i++) {
            if (("." + pkg + ".").contains("." + PATCHERS[i] + ".")) return i;
        }
        return PATCHERS.length;
    }
}
