@file:SuppressLint("RestrictedApi") // Material's colour utilities are public classes marked library-group only.

package de.marcely.testauto

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.QuantizerCelebi
import com.google.android.material.color.utilities.Score
import com.google.android.material.color.utilities.TonalPalette
import java.util.concurrent.Executors

/**
 * The colours of Android Auto's playback view (play pill, progress wave, now-playing button).
 *
 * Gearhead 18 builds a Material tonal palette (`ComposeMediaPalette`) seeded from the current
 * track's artwork; a `KEY_MEDIA_ACCENT_COLOR` in the track metadata overrides it. Without art we
 * fall back to `colorAccent` of the app's car theme, as gearhead's media package info does.
 */
class MediaAccent(val color: Int) {
    private val palette: TonalPalette = Hct.fromInt(color).let { TonalPalette.fromHueAndChroma(it.hue, maxOf(it.chroma, 48.0)) }

    /** Fills on dark backgrounds (play pill, progress wave). Measured on AA 18.1: tone ~85. */
    val light: Int get() = palette.tone(85)
    /** Content on [light] (the play/pause glyph). Measured: tone ~20. */
    val onLight: Int get() = palette.tone(20)
    /** The now-playing button. Measured: tone ~45. */
    val strong: Int get() = palette.tone(45)

    companion object {
        private const val KEY_ACCENT = "androidx.car.app.mediaextensions.KEY_MEDIA_ACCENT_COLOR"
        private const val KEY_ACCENT_DARK = "androidx.car.app.mediaextensions.KEY_MEDIA_ACCENT_COLOR_DARK"
        private const val META_CAR_THEME = "com.google.android.gms.car.application.theme"
        /** Used when nothing else gives a colour (Android Auto's blue). */
        const val DEFAULT = 0xFF8AB4F8.toInt()

        /** Order: metadata override, artwork seed, app car-theme accent, default. */
        @Suppress("DEPRECATION")
        fun resolve(ctx: Context, pkg: String, artSeed: Int? = null, vararg extras: Bundle?): MediaAccent {
            for (e in extras) {
                if (e == null) continue
                for (k in listOf(KEY_ACCENT_DARK, KEY_ACCENT)) {
                    (e[k] as? Number)?.toInt()?.let { return MediaAccent(it) }
                }
            }
            return MediaAccent(artSeed ?: themeAccent(ctx, pkg) ?: DEFAULT)
        }

        /**
         * Android Auto's now-playing button: the app's own colour (car-theme accent), never the
         * artwork's, so it stays the same across tracks (e.g. always YT Music red).
         */
        fun forApp(ctx: Context, pkg: String): MediaAccent = MediaAccent(themeAccent(ctx, pkg) ?: DEFAULT)

        private val worker = Executors.newSingleThreadExecutor()
        private val main = Handler(Looper.getMainLooper())
        private val seeds = LruCache<Int, Int>(64)

        /** Material's seed extraction (Celebi quantizer + Score) on a small copy of the art; result on the main thread. */
        fun seedFromArt(art: Bitmap, onSeed: (Int?) -> Unit) {
            val id = System.identityHashCode(art)
            seeds.get(id)?.let { onSeed(it); return }
            worker.execute {
                val seed = try {
                    val small = Bitmap.createScaledBitmap(art, 112, 112, true)
                    val px = IntArray(112 * 112)
                    small.getPixels(px, 0, 112, 0, 0, 112, 112)
                    if (small !== art) small.recycle()
                    Score.score(QuantizerCelebi.quantize(px, 128), 1, 0, true).firstOrNull()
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
        private fun themeAccent(ctx: Context, pkg: String): Int? = themeCache.getOrPut(pkg) {
            try {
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
