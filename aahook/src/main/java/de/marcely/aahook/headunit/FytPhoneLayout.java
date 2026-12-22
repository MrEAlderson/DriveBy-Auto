package de.marcely.aahook.headunit;

import android.app.Activity;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableContainer;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Map;
import java.util.WeakHashMap;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.marcely.aahook.Patches;

/**
 * Fits the Bluetooth phone of FYT head units (DuduOS) into TestAuto's pane, whatever its size.
 *
 * <p>The app has a dialler of a fixed size on the left and its lists (recent, favourites,
 * contacts) in what is left beside it: in a narrow pane that is nothing, and in a low one the
 * call button is cut off. Here the dialler's keys share the room there is, and where the two
 * don't fit beside each other, one is shown at a time. The app has a tab bar for that, for upright
 * screens, but goes by the head unit's own screen: it is there, only hidden.
 *
 * <p>As in {@link FytMediaLayout} only the app's own views are changed, only in our pane, and a
 * screen which isn't made up as expected stays as it is. What was changed is put back once the
 * pane has room again. Sizes are in the app's own dp ([unit]), which aren't the display's.
 */
public final class FytPhoneLayout {

    public static final String PACKAGE = "com.syu.bt";

    private static final String TAG = "AAHook";
    private static final String ACTIVITY = "com.wow.fyt7862.duduos_btphone.activity.main.MainNewActivity";
    /** TestAuto's name for its panes (VirtualDisplayView). */
    private static final String PANE = "TestAuto embedded";

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;

    /** The height the app gives its tab bar, by which [unit] is found. */
    private static final float APP_BAR = 113;
    /** The least the lists need beside the dialler. */
    private static final int LISTS_MIN = 560;
    /** The tab bar along the bottom, and down the side of a pane wider than high. */
    private static final int BAR_HEIGHT = 92;
    private static final int BAR_WIDTH = 128;
    /** The row above the lists, left with the button that reads the phone book anew. */
    private static final int HEADER = 48;
    /** The contacts' search field, which has that button beside it instead. */
    private static final int SEARCH = 60;
    private static final int SYNC_WIDTH = 64;
    /** Left free beside the lists. */
    private static final int LIST_SIDE = 8;
    /** The strip of letters beside the lists sorted by name. It shows while touched. */
    private static final int LETTERS = 50;
    /** What the pictures of the "not connected" and "not synced" screens have below them. */
    private static final int BELOW_PICTURE = 160;

    /** The tab bar's tabs, what marks each, and the app's own tab above the lists doing the same. */
    private static final String[] TABS = {"fp", "ga", "fu", "fl"};
    private static final String[] MARKS = {"c8", "hh", "cm", "br"};
    private static final String[] LISTS = {null, "g_", "ft", "fm"};
    /** The line below each of the app's tabs, there for the chosen one. */
    private static final String[] LINES = {null, "m2", "lz", "lw"};
    /** The rows of the recent calls, the favourites and the contacts. */
    private static final String[] ROWS = {"hl", "hi", "hk"};

    private static final WeakHashMap<Activity, Boolean> watched = new WeakHashMap<>();
    private static boolean failed;

    private FytPhoneLayout() {
    }

    public static void install() {
        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    Activity activity = (Activity) p.thisObject;
                    if (!ACTIVITY.equals(activity.getClass().getName())) return;
                    if (watched.put(activity, true) == null) new Screen(activity.getWindow().getDecorView()).watch();
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": no phone layout: " + t);
        }
    }

    /** The app's one screen. */
    private static final class Screen implements ViewTreeObserver.OnGlobalLayoutListener {
        private final View root;
        private final Changes changes = new Changes();
        /** One pane at a time: the dialler, rather than the lists. */
        private boolean dialling = true;
        private boolean disconnected;
        private boolean one;
        private float unit;

        Screen(View root) {
            this.root = root;
        }

        void watch() {
            root.getViewTreeObserver().addOnGlobalLayoutListener(this);
            onGlobalLayout();
        }

        @Override public void onGlobalLayout() {
            if (failed) return;
            try {
                Display display = root.getDisplay();
                if (display == null) return;
                if (PANE.equals(display.getName()) && Patches.enabled(Patches.FYT_PHONE_LAYOUT)) apply();
                else {
                    one = false;
                    changes.undoAll();
                }
            } catch (Throwable t) {
                // The car's phone must not go down over its looks.
                failed = true;
                XposedBridge.log(TAG + ": phone layout failed: " + t);
            }
        }

        private void apply() {
            View dialler = find(root, "c7");
            View lists = find(root, "hp");
            View bar = find(root, "fe");
            if (dialler == null || lists == null || !(bar instanceof ViewGroup)) return;
            if (!(dialler.getParent() instanceof FrameLayout)) return;
            FrameLayout screen = (FrameLayout) dialler.getParent();
            if (lists.getParent() != screen || bar.getParent() != screen) return;
            int width = screen.getWidth();
            int height = screen.getHeight();
            if (width == 0 || height == 0) return;
            unit = changes.height(bar) / APP_BAR;
            if (unit <= 0) return;

            int diallerWidth = changes.width(dialler);
            if (diallerWidth > 0 && width - diallerWidth >= px(LISTS_MIN)) {
                one = false;
                changes.undoAllBut(dialler);
                fitDialler(dialler, diallerWidth, height, false);
            } else {
                one = true;
                showOne(dialler, lists, (ViewGroup) bar, width, height);
            }
        }

        // ------------------------------------------------------------ one at a time

        private void showOne(View dialler, View lists, ViewGroup bar, int width, int height) {
            View notConnected = find(lists, "fi");
            boolean nowDisconnected = notConnected != null && notConnected.getVisibility() == View.VISIBLE;
            if (nowDisconnected != disconnected) {
                // It is said, and put right, where the lists are.
                disconnected = nowDisconnected;
                dialling = !nowDisconnected;
            }

            boolean side = width > height;
            int left = side ? px(BAR_WIDTH) : 0;
            int bottom = side ? 0 : px(BAR_HEIGHT);
            changes.place(dialler, MATCH, MATCH, 0, Gravity.FILL, left, 0, 0, bottom);
            changes.place(lists, MATCH, MATCH, 0, Gravity.FILL, left, 0, 0, bottom);
            changes.show(dialler, dialling ? View.VISIBLE : View.GONE);
            changes.show(lists, dialling ? View.GONE : View.VISIBLE);
            layBar(bar, side, width, lists);
            layLists(lists, height - bottom);
            fitDialler(dialler, width - left, height - bottom, true);
        }

        private void layBar(ViewGroup bar, boolean side, int width, View lists) {
            if (!(bar.getChildAt(0) instanceof LinearLayout)) return;
            LinearLayout line = (LinearLayout) bar.getChildAt(0);
            if (side) changes.place(bar, px(BAR_WIDTH), MATCH, 0, Gravity.START, 0, 0, 0, 0);
            else changes.place(bar, MATCH, px(BAR_HEIGHT), 0, Gravity.BOTTOM, 0, 0, 0, 0);
            changes.show(bar, View.VISIBLE);
            int margin = px(8);
            changes.place(line, MATCH, MATCH, 0, Gravity.FILL, margin, margin, margin, margin);
            changes.orient(line, side ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            int tabWidth = side ? px(BAR_WIDTH - 28) : (width - px(28)) / TABS.length;
            int chosen = dialling ? 0 : chosenList(lists);
            for (int i = 0; i < TABS.length; i++) {
                View tab = find(bar, TABS[i]);
                View mark = find(bar, MARKS[i]);
                if (tab == null || mark == null || !(tab.getParent() instanceof View)) continue;
                View cell = (View) tab.getParent();
                if (cell.getParent() == line) {
                    changes.place(cell, side ? MATCH : 0, side ? 0 : MATCH, 1, -1, 0, 0, 0, 0);
                }
                mark.setSelected(i == chosen);
                changes.show(mark, i == chosen ? View.VISIBLE : View.INVISIBLE);
                enlargeLabel(tab, tabWidth);
                final int index = i;
                tab.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        choose(index);
                    }
                });
            }
        }

        /** The names fit their tab, in any language that doesn't take many more letters. */
        private void enlargeLabel(View tab, int width) {
            if (!(tab instanceof ViewGroup)) return;
            ViewGroup group = (ViewGroup) tab;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (!(group.getChildAt(i) instanceof TextView)) continue;
                TextView label = (TextView) group.getChildAt(i);
                label.setMaxLines(1);
                changes.textSize(label, Math.min(px(22), width / 6.4f));
            }
        }

        private void choose(int tab) {
            dialling = tab == 0;
            // The app changes its list as for a tap on its own tab, which is hidden here.
            View own = LISTS[tab] == null ? null : find(root, LISTS[tab]);
            if (own != null) own.performClick();
            onGlobalLayout();
        }

        private static int chosenList(View lists) {
            for (int i = 1; i < LINES.length; i++) {
                View line = find(lists, LINES[i]);
                if (line != null && line.getVisibility() == View.VISIBLE) return i;
            }
            return 1;
        }

        private void layLists(View lists, int height) {
            View header = find(lists, "gc");
            View content = find(lists, "cw");
            if (header != null && content != null) {
                View search = find(content, "fn");
                boolean beside = search != null && search.getVisibility() == View.VISIBLE;
                changes.place(header, MATCH, px(beside ? SEARCH : HEADER), 0, -1, 0, 0, 0, 0);
                // It lies over the header, but only takes the touches that its own views want.
                changes.place(content, MATCH, MATCH, 0, -1, 0, beside ? 0 : px(HEADER), 0, 0);
                if (beside) changes.move(search, px(6), 0, px(SYNC_WIDTH + 4), 0);
                for (int i = 1; i < LISTS.length; i++) {
                    View tab = find(header, LISTS[i]);
                    if (tab != null) changes.show(tab, View.GONE);
                }
                // Nothing to change sides with.
                View swap = find(header, "e3");
                if (swap != null) changes.show(swap, View.GONE);
                View sync = find(header, "eh");
                if (sync != null) changes.place(sync, px(SYNC_WIDTH), MATCH, 0, Gravity.CENTER_VERTICAL, 0, 0, px(LIST_SIDE), 0);
                layRows(content);
            }
            int room = Math.max(0, height - px(HEADER + BELOW_PICTURE));
            for (String name : new String[] {"fi", "fg", "fh"}) {
                View message = find(lists, name);
                View picture = message instanceof ViewGroup ? ((ViewGroup) message).getChildAt(0) : null;
                if (picture instanceof ImageView) changes.limitHeight(picture, room);
            }
        }

        private void layRows(View content) {
            for (String name : ROWS) {
                View rows = find(content, name);
                if (!(rows instanceof ViewGroup)) continue;
                // The contacts are in one frame with their search field.
                View list = "hk".equals(name) ? find(content, "hj") : rows;
                if (list != null) changes.move(list, px("hl".equals(name) ? LIST_SIDE : LETTERS), 0, px(LIST_SIDE), 0);
                ViewGroup group = (ViewGroup) rows;
                for (int i = 0; i < group.getChildCount(); i++) fitRow(group.getChildAt(i));
                // Rows that scrolling brings in are laid out by the list alone, unnoticed here.
                group.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                    @Override public void onChildViewAdded(View parent, View child) {
                        if (failed || !one) return;
                        try {
                            fitRow(child);
                        } catch (Throwable t) {
                            failed = true;
                            XposedBridge.log(TAG + ": phone layout failed: " + t);
                        }
                    }

                    @Override public void onChildViewRemoved(View parent, View child) {
                    }
                });
            }
        }

        /** The names and numbers get the room the app leaves between things, and the time its own. */
        private void fitRow(View row) {
            View letter = find(row, "kd");
            View picture = find(row, "dx");
            View names = find(row, "fk");
            View time = find(row, "k9");
            View button = find(row, "du");
            // The app has other kinds of rows, for other screens.
            if (letter == null || picture == null || names == null || button == null || !(time instanceof TextView)) return;
            changes.move(letter, px(16), 0, 0, 0);
            changes.move(picture, px(16), 0, 0, 0);
            changes.place(button, px(64), MATCH, 0, -1, 0, 0, 0, 0);
            changes.pad(button, px(7), 0, px(7), 0);
            int end = px(68);
            if (time.getVisibility() == View.VISIBLE) {
                TextView text = (TextView) time;
                changes.move(text, 0, 0, end, 0);
                changes.textSize(text, px(17));
                end += Math.max(px(72), (int) Math.ceil(text.getPaint().measureText(text.getText().toString()))) + px(8);
            }
            changes.move(names, px(88), 0, end, 0);
        }

        // ------------------------------------------------------------ dialler

        /**
         * The number and the five rows of keys share [height]. In a pane of its own ([alone]) the
         * dialler also takes the width; beside the lists it only changes where it doesn't fit.
         */
        private void fitDialler(View dialler, int width, int height, boolean alone) {
            View first = find(dialler, "f0");
            View number = find(dialler, "l0");
            View delete = find(dialler, "e1");
            if (first == null || !(number instanceof TextView) || !(delete instanceof ImageView)) return;
            if (!(first.getParent() instanceof LinearLayout)) return;
            if (!(((View) first.getParent()).getParent() instanceof LinearLayout)) return;
            LinearLayout column = (LinearLayout) ((View) first.getParent()).getParent();
            // The number, then rows of three.
            if (column.getChildCount() != 6 || number.getParent() != column.getChildAt(0)) return;
            for (int i = 1; i < 6; i++) {
                if (!(column.getChildAt(i) instanceof LinearLayout)) return;
                LinearLayout row = (LinearLayout) column.getChildAt(i);
                if (row.getChildCount() != 3) return;
                for (int j = 0; j < 3; j++) if (!(row.getChildAt(j) instanceof LinearLayout)) return;
            }
            if (!(column.getParent() instanceof FrameLayout)) return;
            View frame = (View) column.getParent();

            if (!alone) {
                int needed = changes.paddingTop(frame) + px(58);
                for (int i = 1; i < 6; i++) {
                    View row = column.getChildAt(i);
                    needed += changes.height(row) + changes.topMargin(row);
                }
                if (needed <= height) {
                    changes.undoIn(dialler);
                    return;
                }
            }

            int padding = px(12);
            int numberHeight = clamp(Math.round(height * 0.12f), px(40), px(80));
            int gap = clamp(Math.round(height * 0.014f), px(4), px(16));
            int key = (height - 2 * padding - numberHeight - 5 * gap) / 5;
            if (key <= 0) return;
            int sides = alone ? padding : px(40);
            // Not much wider than high, or they no longer look like keys.
            int columnWidth = Math.min(width - 2 * sides, 3 * (Math.round(key * 2.4f) + gap));

            changes.pad(frame, sides, padding, sides, padding);
            changes.place(column, columnWidth, MATCH, 0, Gravity.CENTER, 0, 0, 0, 0);
            changes.place(column.getChildAt(0), MATCH, numberHeight, 0, -1, 0, 0, 0, 0);
            // All its 17 digits fit.
            changes.textSize((TextView) number, Math.min(numberHeight * 0.62f, columnWidth / 10.5f));
            for (int i = 1; i < 6; i++) {
                LinearLayout row = (LinearLayout) column.getChildAt(i);
                changes.place(row, MATCH, key, 0, -1, 0, gap, 0, 0);
                for (int j = 0; j < 3; j++) {
                    LinearLayout cell = (LinearLayout) row.getChildAt(j);
                    changes.place(cell, 0, MATCH, 1, -1, gap / 2, 0, gap / 2, 0);
                    changes.round(cell);
                    fitKey(cell, key);
                }
            }
            // The whole cell deletes, not just its small picture.
            changes.place(delete, MATCH, MATCH, 0, -1, 0, 0, 0, 0);
            int inset = Math.round(key * 0.28f);
            changes.pad(delete, inset, inset, inset, inset);
        }

        /** The digit and its letters, or the picture of the call button. */
        private void fitKey(LinearLayout cell, int height) {
            boolean digit = true;
            for (int i = 0; i < cell.getChildCount(); i++) {
                View child = cell.getChildAt(i);
                if (child instanceof TextView) {
                    TextView text = (TextView) child;
                    // Four of the keys lack this, and sit differently.
                    text.setIncludeFontPadding(false);
                    changes.textSize(text, digit ? Math.min(px(38), height * 0.42f) : Math.min(px(18), height * 0.19f));
                    digit = false;
                }
            }
            View call = find(cell, "cu") == cell && cell.getChildCount() > 0 ? cell.getChildAt(0) : null;
            if (call instanceof ImageView) {
                int size = Math.min(px(52), Math.round(height * 0.55f));
                changes.place(call, size, size, 0, Gravity.CENTER, 0, 0, 0, 0);
            }
        }

        private int px(int dp) {
            return Math.round(dp * unit);
        }
    }

    private static int clamp(int value, int least, int most) {
        return Math.max(least, Math.min(most, value));
    }

    private static View find(View in, String name) {
        int id = in.getResources().getIdentifier(name, "id", PACKAGE);
        return id == 0 ? null : in.findViewById(id);
    }

    // ---------------------------------------------------------------- changes

    /**
     * Changes views and remembers how they were. A view that already is as asked isn't touched:
     * this runs after each layout, and must not cause the next one for nothing.
     */
    private static final class Changes {

        private static final class Before {
            int width, height, gravity, visibility, orientation;
            float weight, textSize;
            int[] margins, padding;
            boolean rounded, shown;
        }

        /** Weak, as the lists make new rows all the time. */
        private final Map<View, Before> before = new WeakHashMap<>();

        private Before remember(View view) {
            Before b = before.get(view);
            if (b != null) return b;
            b = new Before();
            ViewGroup.LayoutParams params = view.getLayoutParams();
            b.width = params.width;
            b.height = params.height;
            b.weight = weight(params);
            b.gravity = gravity(params);
            b.margins = margins(params);
            b.visibility = view.getVisibility();
            b.padding = padding(view);
            if (view instanceof TextView) b.textSize = ((TextView) view).getTextSize();
            if (view instanceof LinearLayout) b.orientation = ((LinearLayout) view).getOrientation();
            before.put(view, b);
            return b;
        }

        // As the app has them.
        int width(View view) {
            Before b = before.get(view);
            return b != null ? b.width : view.getLayoutParams().width;
        }

        int height(View view) {
            Before b = before.get(view);
            return b != null ? b.height : view.getLayoutParams().height;
        }

        int topMargin(View view) {
            Before b = before.get(view);
            return b != null ? b.margins[1] : margins(view.getLayoutParams())[1];
        }

        int paddingTop(View view) {
            Before b = before.get(view);
            return b != null ? b.padding[1] : view.getPaddingTop();
        }

        /** [gravity] -1 leaves it. */
        void place(View view, int width, int height, float weight, int gravity, int left, int top, int right, int bottom) {
            Before b = remember(view);
            setParams(view, width, height, weight, gravity == -1 ? b.gravity : gravity,
                    new int[] {left, top, right, bottom});
        }

        /** Changes the margins only. */
        void move(View view, int left, int top, int right, int bottom) {
            Before b = remember(view);
            setParams(view, b.width, b.height, b.weight, b.gravity, new int[] {left, top, right, bottom});
        }

        void limitHeight(View view, int most) {
            Before b = remember(view);
            setParams(view, b.width, Math.min(b.height, most), b.weight, b.gravity, b.margins);
        }

        void show(View view, int visibility) {
            Before b = remember(view);
            if (!b.shown) {
                b.visibility = view.getVisibility();
                b.shown = true;
            }
            if (view.getVisibility() != visibility) view.setVisibility(visibility);
        }

        void pad(View view, int left, int top, int right, int bottom) {
            remember(view);
            setPadding(view, new int[] {left, top, right, bottom});
        }

        void textSize(TextView view, float px) {
            remember(view);
            setTextSize(view, px);
        }

        void orient(LinearLayout view, int orientation) {
            remember(view);
            if (view.getOrientation() != orientation) view.setOrientation(orientation);
        }

        /** Its round background becomes one with round ends, or it would be stretched to an egg. */
        void round(View view) {
            Before b = remember(view);
            if (shape(view, GradientDrawable.OVAL, GradientDrawable.RECTANGLE)) b.rounded = true;
        }

        void undoAll() {
            undo(null, null);
        }

        /** Undoes what isn't inside [kept], and [kept]'s own place. */
        void undoAllBut(View kept) {
            undo(null, kept);
        }

        void undoIn(View parent) {
            undo(parent, null);
        }

        private void undo(View onlyIn, View notIn) {
            if (before.isEmpty()) return;
            java.util.Iterator<Map.Entry<View, Before>> all = before.entrySet().iterator();
            while (all.hasNext()) {
                Map.Entry<View, Before> entry = all.next();
                View view = entry.getKey();
                if (onlyIn != null && !isInside(view, onlyIn)) continue;
                if (notIn != null && isInside(view, notIn)) continue;
                Before b = entry.getValue();
                setParams(view, b.width, b.height, b.weight, b.gravity, b.margins);
                // Otherwise it is the app's, which may have changed it since.
                if (b.shown && view.getVisibility() != b.visibility) view.setVisibility(b.visibility);
                setPadding(view, b.padding);
                if (view instanceof TextView) setTextSize((TextView) view, b.textSize);
                if (view instanceof LinearLayout && ((LinearLayout) view).getOrientation() != b.orientation) {
                    ((LinearLayout) view).setOrientation(b.orientation);
                }
                if (b.rounded) shape(view, GradientDrawable.RECTANGLE, GradientDrawable.OVAL);
                all.remove();
            }
        }

        private static boolean isInside(View view, View parent) {
            for (Object up = view.getParent(); up instanceof View; up = ((View) up).getParent()) {
                if (up == parent) return true;
            }
            return false;
        }

        // ---- setting only what differs

        private static void setParams(View view, int width, int height, float weight, int gravity, int[] margins) {
            ViewGroup.LayoutParams params = view.getLayoutParams();
            if (params.width == width && params.height == height && weight(params) == weight
                    && gravity(params) == gravity && java.util.Arrays.equals(margins(params), margins)) return;
            params.width = width;
            params.height = height;
            if (params instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) params).weight = weight;
                ((LinearLayout.LayoutParams) params).gravity = gravity;
            } else if (params instanceof FrameLayout.LayoutParams) {
                ((FrameLayout.LayoutParams) params).gravity = gravity;
            }
            if (params instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) params;
                // Where the app gave start and end, those win over left and right.
                boolean relative = m.isMarginRelative();
                m.setMargins(margins[0], margins[1], margins[2], margins[3]);
                if (relative) {
                    boolean rtl = m.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                    m.setMarginStart(margins[rtl ? 2 : 0]);
                    m.setMarginEnd(margins[rtl ? 0 : 2]);
                }
            }
            view.setLayoutParams(params);
        }

        private static float weight(ViewGroup.LayoutParams params) {
            return params instanceof LinearLayout.LayoutParams ? ((LinearLayout.LayoutParams) params).weight : 0;
        }

        private static int gravity(ViewGroup.LayoutParams params) {
            if (params instanceof LinearLayout.LayoutParams) return ((LinearLayout.LayoutParams) params).gravity;
            if (params instanceof FrameLayout.LayoutParams) return ((FrameLayout.LayoutParams) params).gravity;
            return -1;
        }

        private static int[] margins(ViewGroup.LayoutParams params) {
            if (!(params instanceof ViewGroup.MarginLayoutParams)) return new int[4];
            ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) params;
            return new int[] {m.leftMargin, m.topMargin, m.rightMargin, m.bottomMargin};
        }

        private static int[] padding(View view) {
            return new int[] {view.getPaddingLeft(), view.getPaddingTop(), view.getPaddingRight(), view.getPaddingBottom()};
        }

        private static void setPadding(View view, int[] padding) {
            if (!java.util.Arrays.equals(padding(view), padding)) {
                view.setPadding(padding[0], padding[1], padding[2], padding[3]);
            }
        }

        private static void setTextSize(TextView view, float px) {
            if (Math.abs(view.getTextSize() - px) > 0.5f) view.setTextSize(TypedValue.COMPLEX_UNIT_PX, px);
        }

        /** Keeps the background itself, and so its colours for day and night and its ripple. */
        private static boolean shape(View view, int from, int to) {
            Drawable background = view.getBackground();
            GradientDrawable shape = innermost(background);
            if (shape == null || shape.getShape() != from) return false;
            // Other views have the same one.
            shape = innermost(background.mutate());
            if (shape == null) return false;
            shape.setShape(to);
            shape.setCornerRadius(to == GradientDrawable.RECTANGLE ? 1000 : 0);
            view.invalidate();
            return true;
        }

        private static GradientDrawable innermost(Drawable drawable) {
            while (drawable != null && !(drawable instanceof GradientDrawable)) {
                if (drawable instanceof LayerDrawable && ((LayerDrawable) drawable).getNumberOfLayers() > 0) {
                    drawable = ((LayerDrawable) drawable).getDrawable(0);
                } else if (drawable instanceof DrawableContainer && drawable.getCurrent() != drawable) {
                    drawable = drawable.getCurrent();
                } else {
                    return null;
                }
            }
            return (GradientDrawable) drawable;
        }
    }
}
