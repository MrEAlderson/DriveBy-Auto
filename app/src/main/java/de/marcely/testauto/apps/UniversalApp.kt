package de.marcely.testauto.apps

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import java.io.File
import de.marcely.testauto.CarLaunchActivity
import de.marcely.testauto.R
import de.marcely.testauto.session.CarSession
import de.marcely.testauto.ui.ArtLoader

/**
 * The universal app: one car app that is not tied to an app. It opens whatever was picked last in
 * its app drawer, also after a restart ([CarLaunchActivity], [CarSession]). Like the others it can
 * be pinned to the home screen or installed, and it wears an icon of the user's choice.
 */
object UniversalApp {
    val URI: Uri = Uri.parse("testauto://car/${CarSession.UNIVERSAL}")
    const val SHORTCUT_ID = CarSession.UNIVERSAL
    const val PACKAGE = "de.marcely.testauto.car.universal"
    private const val OPEN_ACTION = "de.marcely.testauto.OPEN_CAR"
    private const val ICON_SIZE = 432

    private fun iconFile(ctx: Context) = File(ctx.filesDir, "universal_icon.png")

    fun openIntent(ctx: Context): Intent = Intent(OPEN_ACTION, URI, ctx, CarLaunchActivity::class.java)

    // ---------------------------------------------------------------- icon

    fun hasCustomIcon(ctx: Context): Boolean = iconFile(ctx).isFile

    fun icon(ctx: Context): Bitmap =
        iconFile(ctx).takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) } ?: defaultIcon(ctx)

    /** Another app's icon as a picture, to take over with [save]. */
    fun render(drawable: Drawable): Bitmap {
        val bitmap = createBitmap(ICON_SIZE, ICON_SIZE)
        // The drawable may be shared: its bounds go back as they were.
        val bounds = drawable.copyBounds()
        drawable.setBounds(0, 0, ICON_SIZE, ICON_SIZE)
        drawable.draw(Canvas(bitmap))
        drawable.bounds = bounds
        return bitmap
    }

    /** Takes a picture file, cut to a square from its middle. Throws if it can't be read. Blocking. */
    fun usePicture(ctx: Context, file: Uri) {
        val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, file)) { decoder, info, _ ->
            // Photos are far larger than an icon.
            val shorter = minOf(info.size.width, info.size.height)
            if (shorter > ICON_SIZE) {
                val scale = ICON_SIZE.toFloat() / shorter
                decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1))
            }
            // Drawn onto a canvas below, which hardware bitmaps can't be.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val side = minOf(picture.width, picture.height)
        val left = (picture.width - side) / 2
        val top = (picture.height - side) / 2
        val bitmap = createBitmap(ICON_SIZE, ICON_SIZE)
        Canvas(bitmap).drawBitmap(picture, Rect(left, top, left + side, top + side),
            Rect(0, 0, ICON_SIZE, ICON_SIZE), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        save(ctx, bitmap)
    }

    fun resetIcon(ctx: Context) {
        iconFile(ctx).delete()
    }

    /** Makes [bitmap] the icon. Blocking. */
    fun save(ctx: Context, bitmap: Bitmap) {
        iconFile(ctx).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** A white car on a blue disc. */
    private fun defaultIcon(ctx: Context): Bitmap {
        val bitmap = createBitmap(ICON_SIZE, ICON_SIZE)
        val canvas = Canvas(bitmap)
        val half = ICON_SIZE / 2f
        canvas.drawCircle(half, half, half, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A73E8.toInt() })
        ContextCompat.getDrawable(ctx, R.drawable.ic_car)?.mutate()?.let { car ->
            car.setTint(0xFFFFFFFF.toInt())
            val inset = (ICON_SIZE * 0.22f).toInt()
            car.setBounds(inset, inset, ICON_SIZE - inset, ICON_SIZE - inset)
            car.draw(canvas)
        }
        return bitmap
    }

    // ---------------------------------------------------------------- home screen

    private fun manager(ctx: Context) = ctx.getSystemService(ShortcutManager::class.java)

    private fun shortcut(ctx: Context): ShortcutInfo = ShortcutInfo.Builder(ctx, SHORTCUT_ID)
        .setShortLabel(ctx.getString(R.string.universal_label))
        .setLongLabel(ctx.getString(R.string.universal_label))
        .setIntent(openIntent(ctx))
        .setIcon(Icon.createWithBitmap(icon(ctx)))
        .build()

    fun isPinned(ctx: Context): Boolean = manager(ctx).pinnedShortcuts.any { it.id == SHORTCUT_ID && it.isEnabled }

    /** Asks the launcher to pin it. Returns false if the launcher doesn't support that. */
    fun requestPin(ctx: Context): Boolean {
        val sm = manager(ctx)
        val supported = sm.isRequestPinShortcutSupported
        ArtLoader.background {
            val info = shortcut(ctx)
            refreshShortcut(ctx, info)
            if (supported) sm.requestPinShortcut(info, null)
        }
        return supported
    }

    /** Gives the pinned shortcut the current icon ([info], if it is built already). Blocking. */
    fun refreshShortcut(ctx: Context, info: ShortcutInfo? = null) {
        val sm = manager(ctx)
        if (sm.pinnedShortcuts.none { it.id == SHORTCUT_ID }) return
        sm.enableShortcuts(listOf(SHORTCUT_ID))
        sm.updateShortcuts(listOf(info ?: shortcut(ctx)))
    }

    // ---------------------------------------------------------------- installed app

    fun isInstalled(ctx: Context): Boolean = CarAppPackages.isInstalled(ctx, PACKAGE)

    /** Installs it, or updates the installed one, which is how its icon changes. */
    fun install(activity: Activity) {
        val label = activity.getString(R.string.universal_label)
        CarAppPackages.installStub(activity, PACKAGE, label) { ctx ->
            CarAppPackages.build(ctx, PACKAGE, label, URI.toString(), icon(ctx))
        }
    }

    fun uninstall(activity: Activity) = CarAppPackages.uninstall(activity, PACKAGE)

    /** Brings the pinned shortcut and the installed app up to the icon chosen now. */
    fun applyIcon(activity: Activity) {
        val app = activity.applicationContext
        ArtLoader.background {
            try { refreshShortcut(app) } catch (_: IllegalStateException) {}
        }
        if (isInstalled(activity)) install(activity)
    }
}
