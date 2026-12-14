package de.marcely.testauto.apps

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Icon
import androidx.core.content.ContextCompat
import de.marcely.testauto.AndroidAppActivity
import de.marcely.testauto.CarActivity
import de.marcely.testauto.R
import de.marcely.testauto.ui.ArtLoader
import de.marcely.testauto.ui.CarRail

/**
 * Each "car app" is a pinned launcher shortcut into the single [CarActivity]. That gives every
 * media app its own icon and task without generating, signing or installing extra APKs.
 */
object Shortcuts {

    // A media app whose own car screen is known not to run here goes to the media library
    // straight away ([MediaApp.preferredForm]). By way of a screen that only hands over, the
    // library could keep the layout of the other orientation on an upright screen, and lie on
    // its side.
    fun launchIntent(ctx: Context, app: MediaApp): Intent = screenFor(ctx, MediaApp.preferredForm(ctx, app))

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

    /**
     * The id [app] is pinned under, if it is. A media app keeps the shortcut it was pinned with
     * when the settings show it in its other form.
     */
    private fun pinnedId(ctx: Context, app: MediaApp): String? = pinned(manager(ctx).pinnedShortcuts, app)?.id

    private fun pinned(pinned: List<ShortcutInfo>, app: MediaApp): ShortcutInfo? =
        pinned.firstOrNull { it.id == app.shortcutId } ?: pinned.firstOrNull { standsFor(it.id, app) }

    /** Whether the shortcut [id] was pinned for [app]'s other form. */
    private fun standsFor(id: String, app: MediaApp): Boolean = when {
        app.carAppCategory == MediaApp.CATEGORY_MEDIA -> id == "car:${app.packageName}"
        !app.isCarApp && !app.messaging && !app.android -> id.startsWith("cal:${app.packageName}/")
        else -> false
    }

    fun isPinned(ctx: Context, app: MediaApp): Boolean = pinned(manager(ctx).pinnedShortcuts, app)?.isEnabled == true

    /** Asks the launcher to pin the shortcut. Returns false if the launcher doesn't support it. */
    fun requestPin(ctx: Context, app: MediaApp): Boolean {
        val sm = manager(ctx)
        val supported = sm.isRequestPinShortcutSupported
        // Building it draws the app's icon: off the main thread.
        ArtLoader.background {
            val id = pinnedId(ctx, app)
            val info = build(ctx, app, id ?: app.shortcutId)
            if (id != null) {
                sm.enableShortcuts(listOf(id))
                sm.updateShortcuts(listOf(info))
            }
            if (supported) sm.requestPinShortcut(info, null)
        }
        return supported
    }

    /** Refreshes icons/labels/targets of pinned shortcuts and disables those whose app was uninstalled. */
    fun sync(ctx: Context, installed: List<MediaApp>) {
        val sm = manager(ctx)
        val byId = installed.associateBy { it.shortcutId }
        val pinned = sm.pinnedShortcuts.filter { it.id != UniversalApp.SHORTCUT_ID }
        val found = pinned.associate { p -> p.id to (byId[p.id] ?: installed.firstOrNull { standsFor(p.id, it) }) }
        val gone = found.filterValues { it == null }.keys.toList()
        if (gone.isNotEmpty()) sm.disableShortcuts(gone, ctx.getString(R.string.shortcut_app_missing))
        val present = found.mapNotNull { (id, app) -> app?.let { id to it } }
        if (present.isNotEmpty()) {
            sm.enableShortcuts(present.map { it.first })
            sm.updateShortcuts(present.map { (id, app) -> build(ctx, app, id) })
        }
        UniversalApp.refreshShortcut(ctx)
    }

    private fun build(ctx: Context, app: MediaApp, id: String): ShortcutInfo {
        val builder = ShortcutInfo.Builder(ctx, id)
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
        if (!CarRail.Settings.carIconBadge(ctx)) return base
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
