@file:SuppressLint("RestrictedApi")

package de.marcely.testauto.carapp

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.widget.ImageView
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarIconSpan
import androidx.car.app.model.CarText
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.DurationSpan
import androidx.car.app.model.ForegroundCarColorSpan
import androidx.core.graphics.drawable.IconCompat
import de.marcely.testauto.media.MediaAccent
import de.marcely.testauto.R
import java.text.DateFormat
import java.util.Date
import java.util.TimeZone
import java.util.concurrent.Executors

/** Android Auto's dark-theme rendering of Car App Library colors, texts and icons. */
object CarModel {

    private const val WHITE = 0xFFFFFFFF.toInt()
    private val pool = iconThreads("car-icon")
    /** For pictures an app serves: a provider that doesn't answer must not hold up the others. */
    private val served = iconThreads("car-icon-uri")
    private val main = Handler(Looper.getMainLooper())

    private fun iconThreads(name: String) =
        Executors.newFixedThreadPool(2) { r -> Thread(r, name).apply { isDaemon = true } }

    private fun loader(icon: IconCompat?) = when (runCatching { icon?.type }.getOrNull()) {
        IconCompat.TYPE_URI, IconCompat.TYPE_URI_ADAPTIVE_BITMAP -> served
        else -> pool
    }

    fun color(c: CarColor?, fallback: Int = WHITE): Int = when (c?.type) {
        null -> fallback
        CarColor.TYPE_CUSTOM -> MediaAccent.readable(c.color, c.colorDark) ?: fallback
        CarColor.TYPE_PRIMARY -> 0xFF8AB4F8.toInt()
        CarColor.TYPE_SECONDARY -> 0xFFC58AF9.toInt()
        CarColor.TYPE_RED -> 0xFFF28B82.toInt()
        CarColor.TYPE_GREEN -> 0xFF5AC06C.toInt()
        CarColor.TYPE_BLUE -> 0xFF8AB4F8.toInt()
        CarColor.TYPE_YELLOW -> 0xFFFDD663.toInt()
        else -> fallback
    }

    /**
     * Text with the car spans resolved: distances, durations, inline icons and colors. With
     * [narrowColorsOnly], a color is left out where another one covers a part of the same text, as
     * Android Auto does in a place list: of a price in yellow with a distance in blue after it,
     * only the distance is colored.
     */
    fun text(ctx: Context, t: CarText?, narrowColorsOnly: Boolean = false): CharSequence? {
        if (t == null || t.isEmpty) return null
        val raw = t.toString()
        if (t.spans.isEmpty()) return raw
        // Where each one lies in the text as the app sent it.
        val spans = t.spans.map { w ->
            val start = w.start.coerceIn(0, raw.length)
            Triple(start, w.end.coerceIn(start, raw.length), w.carSpan)
        }
        val sb = SpannableStringBuilder(raw)
        // Distances and durations first, from the end so that earlier offsets stay valid. Where each
        // ended and how much longer it made the text.
        val grown = ArrayList<Pair<Int, Int>>()
        for ((start, end, span) in spans.sortedByDescending { it.first }) {
            val value = when (span) {
                is DistanceSpan -> distance(span.distance)
                is DurationSpan -> duration(span.durationSeconds)
                else -> continue
            }
            sb.replace(start, end, value)
            grown.add(end to value.length - (end - start))
        }
        fun moved(at: Int) = at + grown.sumOf { (end, by) -> if (end <= at) by else 0 }
        val colored = spans.filter { it.third is ForegroundCarColorSpan }
        fun coversAnother(start: Int, end: Int) =
            colored.any { it.first >= start && it.second <= end && it.second - it.first < end - start }
        // Colors and icons then, where the text has moved them. The widest first: a color for a part
        // of the text goes over the one for all of it.
        for ((start, end, span) in spans.sortedByDescending { it.second - it.first }) {
            val from = moved(start)
            val to = moved(end)
            when (span) {
                is ForegroundCarColorSpan -> if (!narrowColorsOnly || !coversAnother(start, end)) sb.setSpan(ForegroundColorSpan(color(span.color)), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                is CarIconSpan -> {
                    val d = standardOrLoaded(ctx, span.icon)
                    if (d != null && to > from) {
                        val px = (ctx.resources.displayMetrics.density * 18).toInt()
                        d.setBounds(0, 0, px, px)
                        sb.setSpan(ImageSpan(d, ImageSpan.ALIGN_BASELINE), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            }
        }
        return sb
    }

    fun distance(d: Distance?): String {
        if (d == null) return ""
        val v = d.displayDistance
        val num = when (d.displayUnit) {
            // With one decimal even where it is zero.
            Distance.UNIT_KILOMETERS_P1, Distance.UNIT_MILES_P1 -> "%.1f".format(v)
            // With the decimal the app sends, if it sends one.
            Distance.UNIT_KILOMETERS, Distance.UNIT_MILES -> java.text.DecimalFormat("0.#").format(v)
            else -> "%.0f".format(v)
        }
        val unit = when (d.displayUnit) {
            Distance.UNIT_METERS -> "m"
            Distance.UNIT_KILOMETERS, Distance.UNIT_KILOMETERS_P1 -> "km"
            Distance.UNIT_MILES, Distance.UNIT_MILES_P1 -> "mi"
            Distance.UNIT_FEET -> "ft"
            Distance.UNIT_YARDS -> "yd"
            else -> ""
        }
        return "$num $unit"
    }

    fun duration(seconds: Long): String {
        val m = (seconds + 30) / 60
        return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
    }

    fun time(ctx: Context, t: DateTimeWithZone?): String {
        if (t == null) return ""
        val f = android.text.format.DateFormat.getTimeFormat(ctx) as DateFormat
        f.timeZone = java.util.SimpleTimeZone(t.zoneOffsetSeconds * 1000, t.zoneShortName ?: "")
        return f.format(Date(t.timeSinceEpochMillis))
    }

    /**
     * Loads a car icon into [view]. Standard icons render immediately; app icons are decoded off
     * the main thread (they can be content URIs served by the app).
     */
    fun icon(view: ImageView, icon: CarIcon?, appIcon: Bitmap?, defaultTint: Int? = null, onLoaded: (Drawable?) -> Unit = {}) {
        view.tag = icon
        if (icon == null) { view.setImageDrawable(null); return }
        if (icon.type == CarIcon.TYPE_APP_ICON) { view.setImageBitmap(appIcon); view.imageTintList = null; onLoaded(view.drawable); return }
        val std = standard(view.context, icon.type)
        if (std != null) {
            view.setImageDrawable(std.mutate().apply { setTint(color(icon.tint, defaultTint ?: WHITE)) })
            onLoaded(view.drawable)
            return
        }
        val ctx = view.context.applicationContext
        val key = cacheKey(icon.icon)
        val tint = icon.tint?.let { color(it, defaultTint ?: WHITE) } ?: defaultTint
        fun show(d: Drawable?, arrived: Boolean = false) {
            val shown = d?.let { if (tint != null) it.mutate().apply { setTint(tint) } else it }
            // Glyphs (tinted) fade in from nothing, pictures from their skeleton.
            if (arrived && shown != null) de.marcely.testauto.ui.ArtLoader.fadeIn(view, shown, fromSkeleton = tint == null)
            else view.setImageDrawable(shown)
            onLoaded(shown)
        }
        // Seen before: show it at once, so that re-rendering a screen doesn't blink.
        key?.let { loaded.get(it) }?.let { show(it.newDrawable(view.resources)); return }
        // A bitmap that is already here needs no loading.
        val type = runCatching { icon.icon?.type }.getOrNull()
        if (type == IconCompat.TYPE_BITMAP || type == IconCompat.TYPE_ADAPTIVE_BITMAP) { show(load(ctx, icon.icon)); return }
        view.setImageDrawable(if (tint == null) de.marcely.testauto.ui.SkeletonDrawable() else null)
        loader(icon.icon).execute {
            val d = load(ctx, icon.icon)
            main.post {
                if (key != null) d?.constantState?.let { loaded.put(key, it) }
                if (view.tag === icon) show(d, arrived = true)
            }
        }
    }

    /**
     * What [icon] looks like, equal for another one with the same picture and colour. An app
     * sends its icons anew with each screen, and a bitmap's description tells only its size.
     */
    fun looks(icon: CarIcon?): Any? {
        if (icon == null) return null
        val picture = icon.icon
        val what: Any? = cacheKey(picture) ?: picture?.let {
            runCatching {
                val bitmap = it.bitmap!!
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                listOf(bitmap.width, bitmap.height, pixels.contentHashCode())
            // Of a kind that can't be compared: taken for another one.
            }.getOrDefault(it)
        }
        return listOf(icon.type, icon.tint?.toString(), what)
    }

    /** Bounded by the memory its pictures take, so that long lists and several tabs fit. */
    private val loaded = object : android.util.LruCache<String, Drawable.ConstantState>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Drawable.ConstantState) =
            (value.newDrawable() as? android.graphics.drawable.BitmapDrawable)?.bitmap?.allocationByteCount ?: 4096
    }

    /** Gives memory back when the system asks for it. */
    fun trimMemory() = loaded.trimToSize(loaded.maxSize() / 2)

    /** Only resources and URIs say which picture they are; bitmaps are in memory anyway. */
    private fun cacheKey(icon: IconCompat?): String? = try {
        when (icon?.type) {
            IconCompat.TYPE_RESOURCE -> "res:${icon.resPackage}/${icon.resId}"
            IconCompat.TYPE_URI, IconCompat.TYPE_URI_ADAPTIVE_BITMAP -> icon.uri.toString()
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    private fun standardOrLoaded(ctx: Context, icon: CarIcon): Drawable? =
        standard(ctx, icon.type)?.mutate()?.apply { setTint(color(icon.tint)) }
            ?: icon.icon?.let { within(ctx, it, icon.tint?.let { tint -> color(tint) }) }

    /**
     * An icon that sits within a text. Most are another app's files: unless it was read before,
     * what comes back is empty for now, and filled in once it has been read off the main thread.
     */
    private fun within(ctx: Context, icon: IconCompat, tint: Int?): Drawable? {
        fun tinted(d: Drawable) = if (tint == null) d else d.mutate().apply { setTint(tint) }
        val key = cacheKey(icon)
        key?.let { loaded.get(it) }?.let { return tinted(it.newDrawable(ctx.resources)) }
        val type = runCatching { icon.type }.getOrNull()
        // A bitmap is here already.
        if (type == IconCompat.TYPE_BITMAP || type == IconCompat.TYPE_ADAPTIVE_BITMAP) return load(ctx, icon)?.let(::tinted)
        val later = PendingIcon()
        val app = ctx.applicationContext
        loader(icon).execute {
            val d = load(app, icon)
            main.post {
                if (d == null) return@post
                if (key != null) d.constantState?.let { loaded.put(key, it) }
                later.fill(tinted(d))
            }
        }
        return later
    }

    /** The place of a picture still being read. */
    private class PendingIcon : android.graphics.drawable.DrawableWrapper(null) {
        private val waiting = ArrayList<() -> Unit>()

        fun fill(picture: Drawable) {
            picture.bounds = bounds
            drawable = picture
            waiting.forEach { it() }
            waiting.clear()
        }

        fun whenFilled(then: () -> Unit) {
            if (drawable == null) waiting += then
        }
    }

    /** Runs [redraw] when pictures [text] is still waiting for have arrived. */
    fun whenIconsArrive(text: CharSequence?, redraw: () -> Unit) {
        val spans = (text as? Spanned)?.getSpans(0, text.length, ImageSpan::class.java) ?: return
        for (span in spans) (span.drawable as? PendingIcon)?.whenFilled(redraw)
    }

    private fun standard(ctx: Context, type: Int): Drawable? = when (type) {
        CarIcon.TYPE_BACK -> ctx.getDrawable(R.drawable.ic_back)
        CarIcon.TYPE_ALERT -> ctx.getDrawable(R.drawable.ic_alert)
        CarIcon.TYPE_ERROR -> ctx.getDrawable(R.drawable.ic_error)
        CarIcon.TYPE_PAN -> ctx.getDrawable(R.drawable.ic_pan)
        CarIcon.TYPE_COMPOSE_MESSAGE -> ctx.getDrawable(R.drawable.ic_compose)
        CarIcon.TYPE_MEDIA_PLAYBACK -> ctx.getDrawable(R.drawable.ic_music_note)
        else -> null
    }

    private fun load(ctx: Context, icon: IconCompat?): Drawable? = try {
        icon?.loadDrawable(ctx)
    } catch (_: Throwable) {
        null
    }
}
