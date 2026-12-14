@file:SuppressLint("RestrictedApi") // Material's colour utilities are public classes marked library-group only.

package de.marcely.testauto.media

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import com.google.android.material.color.utilities.TonalPalette
import java.util.concurrent.Executors
import de.marcely.testauto.apps.MediaApp

/**
 * The colours of Android Auto's playback view (play pill, progress bar, now-playing button).
 *
 * An app may dictate its accent ([fixed]): `MediaPlaybackStyle.mediaAccentColor` of its playback
 * template, or `KEY_MEDIA_ACCENT_COLOR` in the track metadata. Otherwise gearhead 18 builds a
 * Material tonal palette (`ComposeMediaPalette`) from the current track's artwork; without art we
 * fall back to `colorAccent` of the app's car theme, as gearhead's media package info does.
 */
data class MediaAccent(
    /** Fills on dark backgrounds (play pill, progress bar). */
    val light: Int,
    /** Content on [light] (the play/pause glyph). */
    val onLight: Int,
    /** The now-playing button. */
    val strong: Int,
) {
    companion object {
        private const val KEY_ACCENT = "androidx.car.app.mediaextensions.KEY_MEDIA_ACCENT_COLOR"
        private const val KEY_ACCENT_DARK = "androidx.car.app.mediaextensions.KEY_MEDIA_ACCENT_COLOR_DARK"
        private const val META_CAR_THEME = "com.google.android.gms.car.application.theme"
        /** Used when nothing else gives a colour (Android Auto's blue). */
        const val DEFAULT = 0xFF8AB4F8.toInt()
        private const val BLACK = 0xFF000000.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()
        /** Android Auto's dark panel (`car_panel`). */
        private const val SURFACE = 0xFF232529.toInt()
        private const val MIN_CONTRAST = 3.0

        /** Palette of a seed colour, keeping its chroma. Tones measured on AA 18.1: 85 / 20 / 45. */
        fun tonal(seed: Int): MediaAccent =
            TonalPalette.fromInt(seed).let { MediaAccent(it.tone(85), it.tone(20), it.tone(45)) }

        /** An app-chosen accent, used exactly as given. */
        fun fixed(color: Int): MediaAccent {
            val c = color or BLACK
            return MediaAccent(c, if (contrast(c, BLACK) >= contrast(c, WHITE)) BLACK else WHITE, c)
        }

        /** Order: template style, metadata override, artwork seed, app car-theme accent, default. */
        fun resolve(ctx: Context, pkg: String, styleAccent: Int? = null, artSeed: Int? = null, metadata: Bundle? = null): MediaAccent =
            (styleAccent ?: metadataAccent(metadata))?.let { fixed(it) }
                ?: tonal(artSeed ?: themeAccent(ctx, pkg) ?: DEFAULT)

        private fun metadataAccent(b: Bundle?): Int? {
            @Suppress("DEPRECATION")
            fun color(key: String) = (b?.get(key) as? Number)?.toInt()
            return readable(color(KEY_ACCENT), color(KEY_ACCENT_DARK))
        }

        /**
         * Which variant of an app's light/dark colour pair to draw on the car's dark surfaces. Apps
         * disagree on whether "dark" means "for dark themes" or "the darker colour", so the pair is
         * checked for contrast: the dark variant if it is visible, else whichever is clearer.
         */
        fun readable(light: Int?, dark: Int?): Int? {
            if (light == null || dark == null) return dark ?: light
            val d = contrast(dark, SURFACE)
            return if (d >= MIN_CONTRAST || d >= contrast(light, SURFACE)) dark else light
        }

        private fun contrast(a: Int, b: Int) = ColorUtils.calculateContrast(a or BLACK, b or BLACK)

        /**
         * Android Auto's now-playing button: the app's own colour (car-theme accent), never the
         * artwork's, so it stays the same across tracks (e.g. always YT Music red).
         */
        fun forApp(ctx: Context, pkg: String): MediaAccent = tonal(themeAccent(ctx, pkg) ?: DEFAULT)

        private val worker = Executors.newSingleThreadExecutor()
        private val main = Handler(Looper.getMainLooper())
        private val seeds = LruCache<Int, Int>(64)

        /** The artwork's dominant colour (AndroidX Palette); result on the main thread. */
        fun seedFromArt(art: Bitmap, onSeed: (Int?) -> Unit) {
            val id = System.identityHashCode(art)
            seeds.get(id)?.let { onSeed(it); return }
            worker.execute {
                val seed = try {
                    Palette.from(art).generate().dominantSwatch?.rgb
                } catch (_: Throwable) {
                    null
                }
                if (seed != null) seeds.put(id, seed)
                main.post { onSeed(seed) }
            }
        }

        private val themeCache = HashMap<String, Int?>()

        /**
         * gearhead `mhm`: theme = media service meta-data `com.google.android.gms.car.application.theme`,
         * else the same application meta-data, else the application theme; then its `colorAccent`.
         */
        private fun themeAccent(ctx: Context, pkg: String): Int? {
            // Not getOrPut, which takes a remembered "none" (null) for nothing remembered.
            if (!themeCache.containsKey(pkg)) themeCache[pkg] = readThemeAccent(ctx, pkg)
            return themeCache[pkg]
        }

        /** Has [pkg]'s colour read anew: an update may have changed it. */
        fun forget(pkg: String) {
            themeCache.remove(pkg)
        }

        private fun readThemeAccent(ctx: Context, pkg: String): Int? {
            return try {
                val pm = ctx.packageManager
                val app = pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
                val service = pm.queryIntentServices(Intent(MediaApp.ACTION_BROWSE).setPackage(pkg), PackageManager.GET_META_DATA)
                    .firstOrNull()?.serviceInfo
                val theme = service?.metaData?.getInt(META_CAR_THEME, 0)?.takeIf { it != 0 }
                    ?: app.metaData?.getInt(META_CAR_THEME, 0)?.takeIf { it != 0 }
                    ?: app.theme
                val other = ctx.createPackageContext(pkg, 0)
                if (theme != 0) other.setTheme(theme)
                val a = other.theme.obtainStyledAttributes(intArrayOf(android.R.attr.colorAccent))
                val c = if (a.hasValue(0)) a.getColor(0, 0) else null
                a.recycle()
                c?.takeIf { android.graphics.Color.alpha(it) != 0 }
            } catch (_: Exception) {
                null
            }
        }
    }
}
