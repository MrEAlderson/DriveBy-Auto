package de.marcely.aahook.headunit;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import java.util.WeakHashMap;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.marcely.aahook.Patches;

/**
 * Larger controls for the radio and Bluetooth music screens of the media app of FYT head units
 * (DuduOS), while it is shown in TestAuto's pane. It is laid out for a wide screen: scaled down
 * to fit a narrow one, its controls get small, though there is room above and below them.
 *
 * <p>Only the app's own views are moved and scaled, so they keep doing what they did. On any
 * other display, such as the car's own screen, nothing is touched: the activity is built anew
 * when it changes displays. The view names are the app's shortened ones; where a screen isn't
 * made up as expected, as in another version of the app, it stays as it is.
 */
public final class FytMediaLayout {

    public static final String PACKAGE = "com.syu.music";

    private static final String TAG = "AAHook";
    private static final String ACTIVITY = "com.wow.fyt7862.duduos_media.activity.main.MainNewActivity";
    private static final String RADIO_VIEW = "LocalRadioNewView";
    private static final String BLUETOOTH_VIEW = "BtMusicNewView";
    /** The head unit's phone app, whose activity of this name (and action) passes on to the popup. */
    private static final String PHONE_PACKAGE = "com.syu.bt";
    private static final String PAIRED_DEVICES = "com.syu.bt.act.ActBtPairDevices";
    /** TestAuto's name for its panes (VirtualDisplayView). */
    private static final String PANE = "TestAuto embedded";

    /** The radio's buttons from left to right, as the app has them. */
    private static final String[] RADIO_BUTTONS = {"hj", "hn", "hm", "hl", "hk", "gs", "i_"};
    /** Their two rows here: previous, pause and next above; band, search, list and settings below. */
    private static final int[] UPPER = {2, 3, 4};
    private static final int[] LOWER = {0, 1, 5, 6};
    private static final float UPPER_SCALE = 1.8f;
    private static final float LOWER_SCALE = 1.45f;
    private static final float FREQUENCY_SCALE = 1.2f;
    private static final float BLUETOOTH_SCALE = 1.7f;
    private static final float SWITCH_SCALE = 1.6f;
    /** How far the switch moves up, to be level with the banner's icon and name. */
    private static final int SWITCH_LIFT = 13;
    private static final float LIST_SCALE = 1.6f;
    /** Where the station lists at the bottom start from the left, and the room left of the right. */
    private static final int LIST_LEFT = 60;
    private static final int LIST_RIGHT = 20;

    private static final WeakHashMap<Activity, Boolean> watched = new WeakHashMap<>();
    private static boolean failed;

    private FytMediaLayout() {
    }

    public static void install() {
        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    Activity activity = (Activity) p.thisObject;
                    if (ACTIVITY.equals(activity.getClass().getName())) watch(activity);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": no media layout: " + t);
        }
    }

    /** The screens come and go inside the one activity: each is seen to as it is laid out. */
    private static void watch(Activity activity) {
        if (watched.put(activity, true) != null) return;
        final View root = activity.getWindow().getDecorView();
        root.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() {
                apply(root);
            }
        });
        apply(root);
    }

    private static void apply(View root) {
        if (failed) return;
        try {
            Display display = root.getDisplay();
            if (display == null || !PANE.equals(display.getName())) return;
            boolean bigger = Patches.enabled(Patches.FYT_BIGGER_UI);
            View radio = bigger ? findScreen(root, RADIO_VIEW) : null;
            if (radio != null) enlargeRadio(radio);
            View bluetooth = findScreen(root, BLUETOOTH_VIEW);
            if (bluetooth != null) {
                if (Patches.enabled(Patches.FYT_BT_DEVICES)) redirectConnectButton(bluetooth);
                if (bigger) enlargeBluetooth(bluetooth);
            }
        } catch (Throwable t) {
            // The head unit's media app must not go down over its looks.
            failed = true;
            XposedBridge.log(TAG + ": media layout failed: " + t);
        }
    }

    private static View findScreen(View view, String simpleName) {
        if (view.getClass().getSimpleName().equals(simpleName)) return view;
        if (!(view instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            View found = findScreen(group.getChildAt(i), simpleName);
            if (found != null) return found;
        }
        return null;
    }

    private static View find(View in, String name) {
        int id = in.getResources().getIdentifier(name, "id", PACKAGE);
        return id == 0 ? null : in.findViewById(id);
    }

    // ---------------------------------------------------------------- radio

    private static void enlargeRadio(View screen) {
        enlargeRadioButtons(screen);
        enlargeFrequency(screen);
        enlargeSwitch(screen);
        enlargeStationLists(screen);
        hideCoverMarker(screen);
    }

    /** The switch at the top right, between the frequency dial and the stations' pictures. */
    private static void enlargeSwitch(View screen) {
        View corner = find(screen, "nx");
        if (corner == null || corner.getWidth() == 0) return;
        // From its top right, so that it stays on the screen.
        corner.setPivotX(corner.getWidth());
        corner.setPivotY(0);
        set(corner, SWITCH_SCALE, 0, -SWITCH_LIFT);
    }

    /** "All list" and the lists beside it, along the bottom. They scroll sideways. */
    private static void enlargeStationLists(View screen) {
        View strip = find(screen, "k6");
        if (strip == null || screen.getWidth() == 0) return;
        // Narrower by as much as it grows, or its end would lie off the screen.
        int width = Math.round((screen.getWidth() - LIST_LEFT - LIST_RIGHT) / LIST_SCALE);
        ViewGroup.LayoutParams params = strip.getLayoutParams();
        if (params.width != width) {
            params.width = width;
            strip.setLayoutParams(params);
        }
        if (strip.getHeight() == 0) return;
        // From its bottom left: it grows upwards, into free room.
        strip.setPivotX(0);
        strip.setPivotY(strip.getHeight());
        set(strip, LIST_SCALE, LIST_LEFT - strip.getLeft(), 0);
    }

    /**
     * With the stations' pictures on, the app draws a red line to mark the middle one. Here it
     * ends up above them, marking nothing. The app decides whether it is there at all, so it is
     * only made invisible. Each picture has a view of the same name: this is the screen's own.
     */
    private static void hideCoverMarker(View screen) {
        View content = find(screen, "k1");
        if (content == null || !(content.getParent() instanceof ViewGroup)) return;
        ViewGroup frame = (ViewGroup) content.getParent();
        int id = frame.getResources().getIdentifier("uu", "id", PACKAGE);
        for (int i = 0; id != 0 && i < frame.getChildCount(); i++) {
            View child = frame.getChildAt(i);
            if (child.getId() == id) child.setAlpha(0);
        }
    }

    /** The seven buttons in a row become two rows of larger ones. */
    private static void enlargeRadioButtons(View screen) {
        View found = find(screen, "k2");
        if (!(found instanceof ViewGroup)) return;
        ViewGroup row = (ViewGroup) found;
        View[] buttons = new View[RADIO_BUTTONS.length];
        for (int i = 0; i < buttons.length; i++) {
            buttons[i] = find(row, RADIO_BUTTONS[i]);
            if (!(buttons[i] instanceof ImageView) || buttons[i].getParent() != row) return;
        }
        int screenWidth = screen.getWidth();
        int cell = buttons[0].getHeight();
        if (screenWidth == 0 || cell == 0) return;
        int upperHeight = Math.round(cell * UPPER_SCALE);
        int height = upperHeight + Math.round(cell * LOWER_SCALE);

        // Touches only reach a button inside its row: the row gets the room of both, and what
        // holds it grows with it.
        ViewGroup.LayoutParams params = row.getLayoutParams();
        if (params.height != height || params.width != ViewGroup.LayoutParams.MATCH_PARENT) {
            params.height = height;
            params.width = ViewGroup.LayoutParams.MATCH_PARENT;
            if (params instanceof ViewGroup.MarginLayoutParams) {
                ((ViewGroup.MarginLayoutParams) params).setMargins(0, 0, 0, 0);
            }
            for (View up = (View) row.getParent(); up != null && up != screen; up = (View) up.getParent()) {
                ViewGroup.LayoutParams outer = up.getLayoutParams();
                if (outer.height > 0) outer.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                up.setLayoutParams(outer);
                if (up.getId() != View.NO_ID && up == find(screen, "k1")) break;
            }
            row.setLayoutParams(params);
            return; // Placed once it is laid out anew.
        }
        place(buttons, UPPER, UPPER_SCALE, row.getWidth(), upperHeight / 2f, 0.28f);
        place(buttons, LOWER, LOWER_SCALE, row.getWidth(), upperHeight + cell * LOWER_SCALE / 2f, 0.235f);
    }

    /** Spreads the buttons of one line around the middle, [pitch] of the width apart. */
    private static void place(View[] buttons, int[] line, float scale, int width, float middle, float pitch) {
        for (int i = 0; i < line.length; i++) {
            View button = buttons[line[i]];
            float x = width / 2f + (i - (line.length - 1) / 2f) * pitch * width;
            move(button, scale, x - (button.getLeft() + button.getRight()) / 2f,
                    middle - (button.getTop() + button.getBottom()) / 2f);
        }
    }

    /** The frequency moves to the middle and grows; the arrows and the heart make way. */
    private static void enlargeFrequency(View screen) {
        View frequency = find(screen, "sf");
        View previous = find(screen, "h0");
        View heart = find(screen, "gz");
        View next = find(screen, "h1");
        if (frequency == null || previous == null || heart == null || next == null) return;
        if (!(frequency.getParent() instanceof ViewGroup)) return;
        ViewGroup row = (ViewGroup) frequency.getParent();
        if (previous.getParent() != row || heart.getParent() != row || next.getParent() != row) return;
        float width = row.getWidth();
        if (width == 0) return;
        row.setClipChildren(false);
        centre(frequency, FREQUENCY_SCALE, width * 0.5f);
        centre(previous, 1.2f, width * 0.05f);
        centre(heart, 1f, width * 0.15f);
        centre(next, 1.2f, width * 0.95f);
    }

    private static void centre(View view, float scale, float x) {
        move(view, scale, x - (view.getLeft() + view.getRight()) / 2f, 0);
    }

    // ---------------------------------------------------------------- Bluetooth music

    /**
     * "Connect Bluetooth", there while no phone is connected, opens the paired devices popup, as
     * TestAuto's button above it does (FytMedia.bluetoothDevices), instead of the app's own
     * dialog. Set again with each layout, should the app have set its own since.
     */
    private static void redirectConnectButton(View screen) {
        View connect = find(screen, "j5");
        if (connect == null) return;
        connect.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                openPairedDevices(v.getContext());
            }
        });
    }

    private static void openPairedDevices(Context context) {
        try {
            Intent popup = new Intent(PAIRED_DEVICES).setClassName(PHONE_PACKAGE, PAIRED_DEVICES)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            // On the car's whole screen: the popup is too wide for the pane.
            context.startActivity(popup,
                    ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle());
        } catch (RuntimeException e) {
            XposedBridge.log(TAG + ": can't open the paired devices: " + e);
        }
    }

    /** The artwork on the right goes, and the title and controls grow into its room. */
    private static void enlargeBluetooth(View screen) {
        View column = find(screen, "j4");
        View progress = find(screen, "ov");
        View artwork = find(screen, "gd");
        if (column == null || progress == null || artwork == null) return;
        if (!(progress.getParent() instanceof View) || ((View) progress.getParent()).getParent() != column) return;
        View disc = (View) artwork.getParent();
        View parent = (View) column.getParent();
        if (disc == column || disc == parent || parent.getWidth() == 0) return;
        if (disc.getVisibility() != View.INVISIBLE) disc.setVisibility(View.INVISIBLE);
        // The progress bar is as wide as the column's content: that goes to the middle.
        View block = (View) progress.getParent();
        float middle = block.getLeft() + progress.getLeft() + progress.getWidth() / 2f;
        column.setPivotX(0);
        column.setPivotY(column.getHeight() / 2f);
        set(column, BLUETOOTH_SCALE, parent.getWidth() / 2f - column.getLeft() - BLUETOOTH_SCALE * middle, 0);
    }

    private static void move(View view, float scale, float x, float y) {
        view.setPivotX(view.getWidth() / 2f);
        view.setPivotY(view.getHeight() / 2f);
        set(view, scale, x, y);
    }

    private static void set(View view, float scale, float x, float y) {
        view.setScaleX(scale);
        view.setScaleY(scale);
        view.setTranslationX(x);
        view.setTranslationY(y);
    }
}
