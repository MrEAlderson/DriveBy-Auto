package de.marcely.aahook.maps;

import android.app.AndroidAppHelper;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.marcely.aahook.AndroidAutoSpoof;
import de.marcely.aahook.hosted.HostedApp;

/**
 * Reads, inside Maps, what the car screen our app hosts shows and Android Auto's navigation data leaves
 * out: the speed limit sign, and the name of the place a route is started to. Maps' own screen is left
 * alone. The views are found by their resource names, which Maps keeps, not by its obfuscated classes;
 * where Maps renames them, nothing is read and nothing breaks.
 *
 * What it reads goes to our app ({@link #ACTION}), which hands it on with the guidance
 * (MapsNavigation). Nothing is sent while nothing changes, apart from a sign that stays up.
 */
public final class MapsScreenReader {

    static final String ACTION = "de.marcely.testauto.MAPS_SCREEN";
    /** Int: the limit shown, 0 while none is. */
    static final String EXTRA_SPEED_LIMIT = "speedLimit";
    static final String EXTRA_MPH = "mph";
    /** String: a place's name as a card or the route search shows it, the destination once guided to. */
    static final String EXTRA_PLACE = "place";

    private static final long POLL_MS = 1_000;
    /** A sign that stays up is told again, so that the app can tell a gone Maps from a steady limit. */
    private static final long REPEAT_MS = 5_000;
    private static final Pattern NUMBER = Pattern.compile("\\d{1,3}");

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static String pkg;
    private static int idSpeedLimit, idSpeedometer;
    /** Where a place's name is shown before a route to it starts: the car's card, the phone's search box. */
    private static int[] idPlaces;

    private static int sentLimit = -1;
    private static boolean sentMph;
    private static long sentAt;
    private static String sentPlace;
    /** The loop runs: another one must not be started. */
    private static boolean polling;

    private MapsScreenReader() { }

    /** Its screen is read from when our app hosts it ({@link #onHosted}). */
    public static synchronized void install(String packageName) {
        if (pkg == null) pkg = packageName;
    }

    /** Our app hosts this process' app: called again and again while it does. */
    public static synchronized void onHosted() {
        if (pkg == null || polling) return;
        polling = true;
        main.postDelayed(MapsScreenReader::poll, POLL_MS);
    }

    /** False once our app hosts it no more: its car screen isn't ours then. */
    private static synchronized boolean goesOn() {
        if (HostedApp.get() == null) polling = false;
        return polling;
    }

    private static void poll() {
        if (!goesOn()) return;
        main.postDelayed(MapsScreenReader::poll, POLL_MS);
        try {
            Context app = AndroidAppHelper.currentApplication();
            if (app == null) return;
            if (idPlaces == null && !resolveIds(app)) return;
            read(app);
        } catch (Throwable t) {
            // Never Maps' problem: try again next time, and say so once a minute at most.
            logRarely("AAHook: reading Maps' screen failed: " + t);
        }
    }

    private static boolean resolveIds(Context app) {
        android.content.res.Resources res = app.getResources();
        idSpeedLimit = res.getIdentifier("speed_limit", "id", pkg);
        idSpeedometer = res.getIdentifier("speedometer", "id", pkg);
        List<Integer> places = new ArrayList<>();
        for (String name : new String[]{"place_details_title", "destination_info_title_bar", "collapsed_querybox_destination_waypoint_text"}) {
            int id = res.getIdentifier(name, "id", pkg);
            if (id != 0) places.add(id);
        }
        idPlaces = new int[places.size()];
        for (int i = 0; i < idPlaces.length; i++) idPlaces[i] = places.get(i);
        if (idSpeedLimit == 0) XposedBridge.log("AAHook: Maps has no speed_limit view here");
        return true;
    }

    private static void read(Context app) {
        int limit = 0;
        boolean mph = false;
        String place = null;
        for (View root : visibleRoots()) {
            View sign = idSpeedLimit == 0 ? null : root.findViewById(idSpeedLimit);
            if (sign != null && sign.isShown() && limit == 0) {
                limit = number(texts(sign));
                View speedometer = idSpeedometer == 0 ? null : root.findViewById(idSpeedometer);
                mph = speedometer != null && texts(speedometer).toLowerCase(java.util.Locale.ROOT).contains("mph");
            }
            for (int id : idPlaces) {
                View view = root.findViewById(id);
                if (view == null || !view.isShown()) continue;
                String text = firstText(view);
                if (text != null) place = text;
            }
        }
        long now = SystemClock.elapsedRealtime();
        boolean changed = limit != sentLimit || mph != sentMph;
        boolean repeat = limit > 0 && now - sentAt >= REPEAT_MS;
        boolean newPlace = place != null && !place.equals(sentPlace);
        if (!changed && !repeat && !newPlace) return;
        Intent intent = new Intent(ACTION).setPackage(AndroidAutoSpoof.OUR_APP)
                .putExtra(EXTRA_SPEED_LIMIT, limit).putExtra(EXTRA_MPH, mph);
        if (newPlace) intent.putExtra(EXTRA_PLACE, place);
        HostedApp.send(app, intent);
        sentLimit = limit;
        sentMph = mph;
        sentAt = now;
        if (place != null) sentPlace = place;
    }

    /** The root views of this process' windows on show on the car screen, not the phone's display. */
    @SuppressWarnings("unchecked")
    private static List<View> visibleRoots() {
        Object global = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("android.view.WindowManagerGlobal", null), "getInstance");
        List<View> out = new ArrayList<>();
        Object lock = XposedHelpers.getObjectField(global, "mLock");
        synchronized (lock) {
            for (View view : (List<View>) XposedHelpers.getObjectField(global, "mViews")) {
                android.view.Display display = view.getDisplay();
                if (display == null || display.getDisplayId() == android.view.Display.DEFAULT_DISPLAY) continue;
                if (view.getWindowVisibility() == View.VISIBLE && view.isShown()) out.add(view);
            }
        }
        return out;
    }

    private static String texts(View view) {
        StringBuilder out = new StringBuilder();
        collect(view, out);
        return out.toString();
    }

    private static void collect(View view, StringBuilder out) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view instanceof TextView) out.append(((TextView) view).getText()).append(' ');
        CharSequence description = view.getContentDescription();
        if (description != null) out.append(description).append(' ');
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), out);
        }
    }

    private static String firstText(View view) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.toString().trim().length() > 0) return text.toString().trim();
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                String text = firstText(group.getChildAt(i));
                if (text != null) return text;
            }
        }
        return null;
    }

    /** The first one- to three-digit number in the sign's texts; 0 if it shows none. */
    private static int number(String text) {
        Matcher m = NUMBER.matcher(text);
        return m.find() ? Integer.parseInt(m.group()) : 0;
    }


    private static long loggedAt;

    private static void logRarely(String message) {
        long now = SystemClock.elapsedRealtime();
        if (loggedAt != 0 && now - loggedAt < 60_000) return;
        loggedAt = now;
        XposedBridge.log(message);
    }
}
