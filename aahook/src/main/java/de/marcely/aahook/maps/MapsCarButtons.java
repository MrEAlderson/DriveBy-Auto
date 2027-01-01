package de.marcely.aahook.maps;

import android.app.Dialog;
import android.app.Presentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.marcely.aahook.AndroidAutoSpoof;
import de.marcely.aahook.hosted.HostedApp;

/**
 * Changes to the buttons of Maps' car screen while our app hosts it: a button for the app switcher
 * below Maps' own, and volume, compass and reporting taken off the map. Which of them are wanted our
 * app says when asked; it answers only for the copy of Maps it is showing.
 *
 * <p>Maps' car screen is a {@link Presentation} of ordinary views, found by their resource names.
 */
public final class MapsCarButtons {

    private static final String TAG = "AAHook";
    /** Match CarProjectionActivity in our app. */
    private static final String ACTION_OPTIONS = "de.marcely.testauto.action.MAPS_CAR_OPTIONS";
    private static final String ACTION_SWITCHER = "de.marcely.testauto.action.MAPS_APP_SWITCHER";
    private static final String EXTRA_PACKAGE = "package";
    private static final String EXTRA_SWITCHER = "switcher";
    private static final String EXTRA_REMOVE_VOLUME = "remove_volume";
    private static final String EXTRA_REMOVE_COMPASS = "remove_compass";
    private static final String EXTRA_REMOVE_REPORT = "remove_report";
    private static final String EXTRA_ORDER = "button_order";

    /** Marks the views we add, so that each is added once. */
    private static final String SWITCHER_TAG = "testauto_switcher";
    private static final String COMPASS_TAG = "testauto_compass";
    /** How long an answer of our app is taken to still hold. */
    private static final long ASK_AGAIN_MS = 2000;

    private static boolean hooked;
    /** The car screens watched already: a Presentation shown again keeps its one listener. */
    private static final Set<View> watched = Collections.newSetFromMap(new WeakHashMap<>());
    /** View ids by name: looked up at every layout, and getIdentifier is slow. Main thread only. */
    private static final Map<String, Integer> ids = new HashMap<>();

    static synchronized void install() {
        if (hooked) return;
        hooked = true;
        try {
            XposedHelpers.findAndHookMethod(Dialog.class, "show", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (!(p.thisObject instanceof Presentation)) return;
                    View decor = ((Dialog) p.thisObject).getWindow().getDecorView();
                    if (watched.add(decor)) decor.getViewTreeObserver().addOnGlobalLayoutListener(new Screen(decor));
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": car button hook failed: " + t);
        }
    }

    private static final class Screen implements ViewTreeObserver.OnGlobalLayoutListener {
        private final View root;
        private boolean switcher;
        private boolean removeVolume;
        private boolean removeCompass;
        private boolean removeReport;
        /** The buttons' names from the top, comma separated; null to leave them where Maps puts them. */
        private String order;
        /** The buttons we moved, to put them back should the order change. */
        private final Set<View> moved = Collections.newSetFromMap(new WeakHashMap<>());
        private long askedAt = -ASK_AGAIN_MS;
        /** Our button's colour is due for another look: not at every layout, which is costly. */
        private boolean recolor;
        /** What we hid, to show it again should the choice change. */
        private final Set<View> hidden = Collections.newSetFromMap(new WeakHashMap<>());
        private boolean failed;

        Screen(View root) {
            this.root = root;
        }

        @Override public void onGlobalLayout() {
            Context maps = HostedApp.get();
            if (maps == null) return;
            ask(maps);
            apply();
        }

        private void ask(Context maps) {
            long now = SystemClock.elapsedRealtime();
            if (now - askedAt < ASK_AGAIN_MS) return;
            askedAt = now;
            Intent question = new Intent(ACTION_OPTIONS).setPackage(AndroidAutoSpoof.OUR_APP)
                    .putExtra(EXTRA_PACKAGE, maps.getPackageName());
            maps.sendOrderedBroadcast(question, null, new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    Bundle answer = getResultExtras(false);
                    // Nobody answers while our screen is out of sight.
                    if (answer == null || !answer.containsKey(EXTRA_SWITCHER)) return;
                    switcher = answer.getBoolean(EXTRA_SWITCHER);
                    removeVolume = answer.getBoolean(EXTRA_REMOVE_VOLUME);
                    removeCompass = answer.getBoolean(EXTRA_REMOVE_COMPASS);
                    removeReport = answer.getBoolean(EXTRA_REMOVE_REPORT);
                    order = answer.getString(EXTRA_ORDER);
                    recolor = true;
                    apply();
                }
            }, null, 0, null, null);
        }

        private void apply() {
            try {
                switcherButton();
                hide(find(root, "map_buttons_view_mute_container"), removeVolume);
                hide(find(root, "map_buttons_view_compass_container"), removeCompass);
                // Despite its name, what the button to report something is put into.
                hide(find(root, "map_buttons_view_report_incident_button"), removeReport);
                // The settings menu has the volume already; the compass we add to it.
                if (removeCompass) compassSetting();
                arrange();
            } catch (Throwable t) {
                if (!failed) XposedBridge.log(TAG + ": car buttons failed: " + t);
                failed = true;
            }
        }

        /** Hides what is in [container] rather than the container, whose visibility Maps sets. */
        private void hide(View container, boolean remove) {
            if (!(container instanceof ViewGroup)) return;
            View content = ((ViewGroup) container).getChildAt(0);
            if (content == null) return;
            if (remove && content.getVisibility() == View.VISIBLE) {
                content.setVisibility(View.GONE);
                hidden.add(content);
            } else if (!remove && hidden.remove(content)) {
                content.setVisibility(View.VISIBLE);
            }
        }

        // ---------------------------------------------------------------- order

        /**
         * Shows the buttons in the chosen order by shifting them within the room they take together.
         * They stay where they are among the column's children: that list is Maps' to manage.
         */
        private void arrange() {
            for (View view : moved) view.setTranslationY(0);
            moved.clear();
            View slot = find(root, "one_bar_settings_button_view");
            if (order == null || slot == null || !(slot.getParent() instanceof ViewGroup)) return;
            ViewGroup column = (ViewGroup) slot.getParent();
            List<View> wanted = new ArrayList<>();
            for (String name : order.split(",")) {
                View button = button(column, name);
                // One that is hidden, or that there is no room for, takes no part.
                if (button != null && button.getParent() == column
                        && button.getVisibility() == View.VISIBLE && button.getHeight() > 0) {
                    wanted.add(button);
                }
            }
            if (wanted.size() < 2) return;
            List<View> natural = new ArrayList<>(wanted);
            natural.sort((a, b) -> Integer.compare(a.getTop(), b.getTop()));
            int top = natural.get(0).getTop();
            for (int i = 0; i < wanted.size(); i++) {
                View button = wanted.get(i);
                button.setTranslationY(top - button.getTop());
                moved.add(button);
                // The spacing stays with the place, not with the button.
                if (i + 1 < natural.size()) {
                    top += button.getHeight() + natural.get(i + 1).getTop() - natural.get(i).getBottom();
                }
            }
        }

        private View button(ViewGroup column, String name) {
            switch (name) {
                case "volume": return find(root, "map_buttons_view_mute_container");
                case "compass": return find(root, "map_buttons_view_compass_container");
                case "report": return find(root, "map_buttons_view_report_incident_button");
                case "switcher": return column.findViewWithTag(SWITCHER_TAG);
                default: return null;
            }
        }

        // ---------------------------------------------------------------- app switcher

        private void switcherButton() {
            // The column of buttons: the settings slot's parent, a list that drops what doesn't fit.
            View slot = find(root, "one_bar_settings_button_view");
            if (slot == null || !(slot.getParent() instanceof ViewGroup)) return;
            ViewGroup column = (ViewGroup) slot.getParent();
            View ours = column.findViewWithTag(SWITCHER_TAG);
            if (!switcher) {
                if (ours != null) column.removeView(ours);
                return;
            }
            // Made to the measure of the settings button, which has to be laid out for that.
            View settings = find(root, "map_buttons_view_settings_button");
            if (settings == null || slot.getHeight() == 0) return;
            View card = (View) settings.getParent();
            if (card.getHeight() == 0) return;
            if (ours != null) {
                // Day and night change the colour of Maps' buttons.
                if (recolor) {
                    recolor = false;
                    ViewGroup face = (ViewGroup) ((ViewGroup) ours).getChildAt(0);
                    int color = colorOf(card);
                    if (!Integer.valueOf(color).equals(face.getTag())) paint(face, card, color);
                }
                return;
            }

            Context ctx = column.getContext();
            FrameLayout holder = new FrameLayout(ctx);
            holder.setTag(SWITCHER_TAG);
            holder.setClipChildren(false);

            FrameLayout face = new FrameLayout(ctx);
            face.setContentDescription(Words.switchApp(ctx));
            face.setOnClickListener(v -> {
                Context maps = HostedApp.get();
                if (maps != null) {
                    HostedApp.send(maps, new Intent(ACTION_SWITCHER).setPackage(AndroidAutoSpoof.OUR_APP));
                }
            });

            // About as large as the signs on Maps' own buttons.
            int iconSize = Math.round(card.getWidth() * 0.46f);
            ImageView icon = new ImageView(ctx);
            icon.setImageDrawable(glyphOf(ctx));
            face.addView(icon, new FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER));

            // The arrow beside the icon, as on our other screens.
            int badgeSize = Math.round(12 * ctx.getResources().getDisplayMetrics().density);
            View badge = new View(ctx);
            badge.setTranslationX(iconSize * 0.5f);
            badge.setTranslationY(iconSize * 0.4f);
            face.addView(badge, new FrameLayout.LayoutParams(badgeSize, badgeSize, Gravity.CENTER));

            paint(face, card, colorOf(card));
            holder.addView(face, new FrameLayout.LayoutParams(card.getWidth(), card.getHeight(), Gravity.CENTER));

            // Below the last of the others, the report button or else the compass; hidden, they
            // take no room.
            View last = find(root, "map_buttons_view_report_incident_button");
            if (last == null || last.getParent() != column) {
                last = find(root, "map_buttons_view_compass_container");
            }
            int after = last != null && last.getParent() == column
                    ? column.indexOfChild(last) : column.indexOfChild(slot);
            column.addView(holder, after + 1,
                    new ViewGroup.MarginLayoutParams(slot.getWidth(), slot.getHeight()));
            keepAsLong(holder, slot);
        }

        /** Gives our button the settings button's priority for when the column runs out of room. */
        private static void keepAsLong(View ours, View settings) {
            try {
                XposedHelpers.setFloatField(ours.getLayoutParams(), "weight",
                        XposedHelpers.getFloatField(settings.getLayoutParams(), "weight"));
                ours.requestLayout();
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": no priority for the switcher button: " + t);
            }
        }

        // ---------------------------------------------------------------- compass in the settings

        /** A "Compass" entry under the guidance audio, which does what the compass button does. */
        private void compassSetting() {
            View list = find(root, "settings_dialog_setting_list");
            View compass = find(root, "map_buttons_view_compass");
            if (list == null || compass == null) return;
            LinearLayout audio = guidanceAudio(list);
            if (audio == null || audio.findViewWithTag(COMPASS_TAG) != null) return;
            TextView heading = (TextView) audio.getChildAt(0);
            ViewGroup choices = (ViewGroup) audio.getChildAt(2);
            View choice = choices.getChildAt(0);
            if (choice.getWidth() == 0) return;

            Context ctx = audio.getContext();
            float density = ctx.getResources().getDisplayMetrics().density;
            LinearLayout entry = new LinearLayout(ctx);
            entry.setTag(COMPASS_TAG);
            entry.setOrientation(LinearLayout.VERTICAL);

            TextView title = new TextView(ctx);
            title.setText(Words.compass(ctx));
            title.setTextSize(TypedValue.COMPLEX_UNIT_PX, heading.getTextSize());
            title.setTextColor(heading.getCurrentTextColor());
            title.setTypeface(heading.getTypeface());
            LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(-2, -2);
            titleParams.leftMargin = heading.getLeft();
            titleParams.topMargin = Math.round(12 * density);
            titleParams.bottomMargin = Math.round(8 * density);
            entry.addView(title, titleParams);

            FrameLayout button = new FrameLayout(ctx);
            GradientDrawable outline = new GradientDrawable();
            outline.setCornerRadius(6 * density);
            outline.setStroke(Math.round(2 * density),
                    (heading.getCurrentTextColor() & 0x00FFFFFF) | 0x55000000);
            button.setBackground(outline);
            button.setContentDescription(title.getText());
            // The compass makes the click sound itself.
            button.setSoundEffectsEnabled(false);
            button.setOnClickListener(v -> compass.performClick());
            int size = choice.getHeight();
            button.addView(new Needle(ctx, compass), new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
            LinearLayout.LayoutParams buttonParams =
                    new LinearLayout.LayoutParams(choice.getWidth(), choice.getHeight());
            buttonParams.leftMargin = choices.getLeft() + choice.getLeft();
            buttonParams.bottomMargin = Math.round(8 * density);
            entry.addView(button, buttonParams);

            audio.addView(entry, new LinearLayout.LayoutParams(-1, -2));
        }

        /** The menu's first entry: a heading, the current choice, and the three choices. */
        private static LinearLayout guidanceAudio(View list) {
            ArrayDeque<View> queue = new ArrayDeque<>();
            queue.add(list);
            while (!queue.isEmpty()) {
                View view = queue.poll();
                if (!(view instanceof ViewGroup)) continue;
                ViewGroup group = (ViewGroup) view;
                if (group instanceof LinearLayout && group.getChildCount() >= 3
                        && group.getChildAt(0) instanceof TextView && group.getChildAt(1) instanceof TextView
                        && isChoices(group.getChildAt(2))) {
                    return (LinearLayout) group;
                }
                for (int i = 0; i < group.getChildCount(); i++) queue.add(group.getChildAt(i));
            }
            return null;
        }

        private static boolean isChoices(View view) {
            if (!(view instanceof ViewGroup) || ((ViewGroup) view).getChildCount() != 3) return false;
            for (int i = 0; i < 3; i++) {
                if (!((ViewGroup) view).getChildAt(i).isClickable()) return false;
            }
            return true;
        }
    }

    // ---------------------------------------------------------------- helpers

    /** A patched Maps has another package name, but its resources may keep the original's. */
    private static View find(View root, String name) {
        Context ctx = root.getContext();
        String key = ctx.getPackageName() + ":" + name;
        Integer known = ids.get(key);
        if (known == null) {
            int id = ctx.getResources().getIdentifier(name, "id", ctx.getPackageName());
            if (id == 0) id = ctx.getResources().getIdentifier(name, "id", "com.google.android.apps.maps");
            known = id;
            ids.put(key, known);
        }
        return known == 0 ? null : root.findViewById(known);
    }

    /** What Maps paints a button's card with. */
    private static int colorOf(View card) {
        Drawable background = card.getBackground();
        if (background == null) return Color.BLACK;
        Bitmap pixels = Bitmap.createBitmap(card.getWidth(), card.getHeight(), Bitmap.Config.ARGB_8888);
        background.draw(new Canvas(pixels));
        int color = pixels.getPixel(card.getWidth() / 2, card.getHeight() / 2);
        pixels.recycle();
        return Color.alpha(color) == 0 ? Color.BLACK : color;
    }

    /**
     * Gives the button [face] the shape, colour and shadow of [card], and its icon and arrow
     * colours that read on that.
     */
    private static void paint(ViewGroup face, View card, int color) {
        Outline shape = new Outline();
        ViewOutlineProvider provider = card.getOutlineProvider();
        if (provider != null) provider.getOutline(card, shape);
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(Math.max(0, shape.getRadius()));
        face.setBackground(background);
        face.setElevation(card.getElevation());
        face.setTag(color);

        // As Maps colours the signs on its own buttons.
        boolean dark = Color.luminance(color) < 0.4f;
        ImageView icon = (ImageView) face.getChildAt(0);
        icon.setImageTintList(ColorStateList.valueOf(dark ? 0xFFE3E3E3 : 0xFF444746));
        face.getChildAt(1).setBackground(new Arrow(color));
    }

    /**
     * The app's icon as a plain shape, to be tinted: without the icon's background, and readable
     * whatever colour the icon is. The one it has for themed icons, else its front layer.
     */
    private static Drawable glyphOf(Context ctx) {
        Drawable icon;
        try {
            icon = ctx.getPackageManager().getApplicationIcon(ctx.getPackageName());
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
        if (icon instanceof AdaptiveIconDrawable) {
            AdaptiveIconDrawable layers = (AdaptiveIconDrawable) icon;
            Drawable plain = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ? layers.getMonochrome() : null;
            if (plain == null) plain = layers.getForeground();
            if (plain != null) icon = plain;
        }
        return cropped(ctx, icon);
    }

    /** Icon layers have wide empty margins, of no fixed width: cut off, so the shape has our size. */
    private static Drawable cropped(Context ctx, Drawable drawable) {
        int size = 256;
        Bitmap all = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Rect before = drawable.copyBounds();
        drawable.setBounds(0, 0, size, size);
        drawable.draw(new Canvas(all));
        drawable.setBounds(before);
        int[] pixels = new int[size * size];
        all.getPixels(pixels, 0, size, 0, 0, size, size);
        Rect used = new Rect(size, size, 0, 0);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (Color.alpha(pixels[y * size + x]) < 32) continue;
                used.left = Math.min(used.left, x);
                used.top = Math.min(used.top, y);
                used.right = Math.max(used.right, x + 1);
                used.bottom = Math.max(used.bottom, y + 1);
            }
        }
        if (used.left >= used.right) return drawable;
        Bitmap shape = Bitmap.createBitmap(all, used.left, used.top, used.width(), used.height());
        return new BitmapDrawable(ctx.getResources(), shape);
    }

    /**
     * What the compass button shows at the moment: Maps keeps that up to date even while the button
     * is hidden, by swapping and turning the picture in it.
     */
    private static final class Needle extends View {
        /** Nothing tells us of those changes, so we look this often while we are on screen. */
        private static final long LOOK_AGAIN_MS = 100;
        private final View compass;

        Needle(Context ctx, View compass) {
            super(ctx);
            this.compass = compass;
        }

        @Override protected void onDraw(Canvas canvas) {
            postInvalidateDelayed(LOOK_AGAIN_MS);
            if (!(compass instanceof ViewGroup)) return;
            // Hidden before it ever had a size, it has none to draw in.
            if (compass.getWidth() == 0) {
                int exact = MeasureSpec.makeMeasureSpec(getWidth(), MeasureSpec.EXACTLY);
                compass.measure(exact, exact);
                compass.layout(0, 0, getWidth(), getHeight());
            }
            View picture = ((ViewGroup) compass).getChildAt(0);
            if (picture == null || picture.getWidth() == 0) return;
            canvas.scale((float) getWidth() / picture.getWidth(), (float) getHeight() / picture.getHeight());
            canvas.rotate(picture.getRotation(), picture.getWidth() / 2f, picture.getHeight() / 2f);
            picture.draw(canvas);
        }
    }

    /** A small triangle pointing down, on a disc. */
    private static final class Arrow extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int disc;

        Arrow(int disc) {
            this.disc = disc;
        }

        @Override public void draw(Canvas canvas) {
            float size = getBounds().width();
            paint.setColor(disc);
            canvas.drawCircle(size / 2, size / 2, size / 2, paint);
            paint.setColor(0xFF9AA0A6);
            Path triangle = new Path();
            triangle.moveTo(size * 0.28f, size * 0.40f);
            triangle.lineTo(size * 0.72f, size * 0.40f);
            triangle.lineTo(size * 0.50f, size * 0.66f);
            triangle.close();
            canvas.drawPath(triangle, paint);
        }

        @Override public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override public void setColorFilter(ColorFilter filter) {
            paint.setColorFilter(filter);
        }

        @Override public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private MapsCarButtons() {
    }
}
