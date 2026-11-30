package de.marcely.testauto

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Icon
import androidx.core.content.ContextCompat

/**
 * Each "car app" is a pinned launcher shortcut into the single [CarActivity]. That gives every
 * media app its own icon and task without generating, signing or installing extra APKs.
 */
object Shortcuts {

    fun launchIntent(ctx: Context, app: MediaApp): Intent {
        // A media app whose own car screen is known not to run here goes to the media library
        // straight away. By way of a screen that only hands over, the library could keep the
        // layout of the other orientation on an upright screen, and lie on its side.
        if (app.carAppCategory == MediaApp.CATEGORY_MEDIA && de.marcely.testauto.carapp.CalFallback.isBroken(ctx, app)) {
            MediaApp.classicMedia(ctx, app.packageName)?.let { return screenFor(ctx, it) }
        }
        return screenFor(ctx, app)
    }

    private fun screenFor(ctx: Context, app: MediaApp): Intent = when {
        app.android -> Intent(Intent.ACTION_VIEW, app.uri, ctx, AndroidAppActivity::class.java)
        // Maps: host its real Android Auto projected screen.
        app.projection ->
            Intent(Intent.ACTION_VIEW, app.uri, ctx, de.marcely.testauto.projection.CarProjectionActivity::class.java)
        // Notification-only messengers: Android Auto's messaging screen.
        app.messaging ->
            Intent(Intent.ACTION_VIEW, app.uri, ctx, de.marcely.testauto.messaging.MessagingActivity::class.java)
        // Car App Library apps (messaging, navigation, POI, …): our template host.
        app.isCarApp ->
            Intent(Intent.ACTION_VIEW, app.uri, ctx, de.marcely.testauto.carapp.CarAppActivity::class.java)
        // Other projection-less nav apps: open their own driving UI directly.
        app.isNav ->
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse(app.navDeepLink))
                .setPackage(app.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        else ->
            Intent(Intent.ACTION_VIEW, app.uri, ctx, CarActivity::class.java)
    }

    fun isPinned(ctx: Context, app: MediaApp): Boolean =
        manager(ctx).pinnedShortcuts.any { it.id == app.shortcutId && it.isEnabled }

    /** Asks the launcher to pin the shortcut. Returns false if the launcher doesn't support it. */
    fun requestPin(ctx: Context, app: MediaApp): Boolean {
        val sm = manager(ctx)
        val supported = sm.isRequestPinShortcutSupported
        // Building it draws the app's icon: off the main thread.
        ArtLoader.background {
            val info = build(ctx, app)
            if (sm.pinnedShortcuts.any { it.id == app.shortcutId }) {
                sm.enableShortcuts(listOf(app.shortcutId))
                sm.updateShortcuts(listOf(info))
            }
            if (supported) sm.requestPinShortcut(info, null)
        }
        return supported
    }

    /** Refreshes icons/labels of pinned shortcuts and disables those whose app was uninstalled. */
    fun sync(ctx: Context, installed: List<MediaApp>) {
        val sm = manager(ctx)
        val byId = installed.associateBy { it.shortcutId }
        val pinned = sm.pinnedShortcuts
        val gone = pinned.filter { it.id !in byId }.map { it.id }
        if (gone.isNotEmpty()) sm.disableShortcuts(gone, ctx.getString(R.string.shortcut_app_missing))
        val present = pinned.mapNotNull { byId[it.id] }
        if (present.isNotEmpty()) {
            sm.enableShortcuts(present.map { it.shortcutId })
            sm.updateShortcuts(present.map { build(ctx, it) })
        }
    }

    private fun build(ctx: Context, app: MediaApp): ShortcutInfo {
        val builder = ShortcutInfo.Builder(ctx, app.shortcutId)
            .setShortLabel(ctx.getString(R.string.shortcut_label, app.label))
            .setLongLabel(ctx.getString(R.string.shortcut_label_long, app.label))
            .setIntent(launchIntent(ctx, app))
        badgedIcon(ctx, app)?.let { builder.setIcon(Icon.createWithBitmap(it)) }
        return builder.build()
    }

    /** The media app's icon with a small car badge in the corner. */
    fun badgedIcon(ctx: Context, app: MediaApp): Bitmap? {
        val size = (ctx.resources.displayMetrics.density * 96).toInt()
        val base = ArtLoader.appIconBlocking(ctx, app.packageName, size) ?: return null
        val out = base.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        val r = size * 0.21f
        val cx = size - r - size * 0.02f
        val cy = size - r - size * 0.02f
        c.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A73E8.toInt() })
        ContextCompat.getDrawable(ctx, R.drawable.ic_car)?.mutate()?.let { car ->
            car.setTint(0xFFFFFFFF.toInt())
            val inset = r * 0.55f
            car.setBounds((cx - inset).toInt(), (cy - inset).toInt(), (cx + inset).toInt(), (cy + inset).toInt())
            car.draw(c)
        }
        return out
    }

    private fun manager(ctx: Context) = ctx.getSystemService(ShortcutManager::class.java)
}
