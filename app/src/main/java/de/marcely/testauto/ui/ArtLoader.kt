package de.marcely.testauto.ui

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.graphics.drawable.TransitionDrawable
import android.support.v4.media.MediaDescriptionCompat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import de.marcely.testauto.apps.AppIdentity

/**
 * Process-wide artwork loader. One memory cache and one small thread pool are shared by every
 * car screen, so having several "apps" open does not multiply the memory use.
 */
object ArtLoader {
    /** As a placeholder: the skeleton stays, also when there is no picture at all. */
    const val SKELETON = -1
    private const val FADE_MS = 150
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val FAILURE_MS = 10_000L
    private val WEB_SCHEMES = setOf("http", "https")

    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val threadId = AtomicInteger()
    private val pool = Executors.newFixedThreadPool(3) { r ->
        Thread(r, "art-${threadId.incrementAndGet()}").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    /** A view waiting for the picture it asked for under [key]. */
    private class Waiter(val view: ImageView, val key: String, val placeholder: Int, val onBitmap: ((Bitmap?) -> Unit)?) {
        /** The view may have been recycled for another item meanwhile. */
        val stillWanted: Boolean get() = view.tag == key
    }

    /** Pictures waiting for their turn or under way, each with those waiting for it. Guarded by itself. */
    private val jobs = HashMap<String, MutableList<Waiter>>()
    /** When (uptime) web pictures failed. */
    private val failedAt = LruCache<String, Long>(200)

    /** For other work off the main thread, which may take long: the pictures don't wait behind it. */
    private val work = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "work-${threadId.incrementAndGet()}").apply { isDaemon = true }
    }
    /** For what is on the device already: it mustn't wait behind slow downloads in [pool]. */
    private val local = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "art-local-${threadId.incrementAndGet()}").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    fun load(view: ImageView, desc: MediaDescriptionCompat?, sizePx: Int, placeholder: Int) {
        load(view, desc?.iconBitmap, desc?.iconUri, sizePx, placeholder)
    }

    /**
     * [onBitmap] receives the artwork once shown (null when there is none). While a [uri] is still
     * loading the view shows a shimmering [SkeletonDrawable], from which the picture fades in;
     * [placeholder] is only shown when there is no artwork or it failed. A [placeholder] of 0
     * shows nothing at all, [SKELETON] keeps the skeleton.
     */
    fun load(
        view: ImageView, bitmap: Bitmap?, uri: Uri?, sizePx: Int, placeholder: Int,
        reject: ((Bitmap) -> Boolean)? = null,
        onBitmap: ((Bitmap?) -> Unit)? = null,
    ) {
        if (bitmap != null) {
            view.tag = null
            view.setImageBitmap(bitmap)
            onBitmap?.invoke(bitmap)
            return
        }
        if (uri == null) {
            view.tag = null
            showPlaceholder(view, placeholder)
            onBitmap?.invoke(null)
            return
        }
        val key = "$uri@$sizePx"
        // Already on its way to this view.
        if (view.tag == key && view.drawable is SkeletonDrawable) return
        view.tag = key
        cache.get(key)?.let { view.setImageBitmap(it); onBitmap?.invoke(it); return }
        // A web picture that has just failed isn't fetched again at once: on a weak connection
        // those tries hold up everything else. Not where asking again is how it is waited for.
        val remembered = reject == null && placeholder != SKELETON && uri.scheme?.lowercase() in WEB_SCHEMES
        if (remembered && failedAt.get(key)?.let { SystemClock.uptimeMillis() - it < FAILURE_MS } == true) {
            showPlaceholder(view, placeholder)
            onBitmap?.invoke(null)
            return
        }
        view.setImageDrawable(if (placeholder != 0) SkeletonDrawable() else null)
        val waiter = Waiter(view, key, placeholder, onBitmap)
        val job = "$key|${reject != null}"
        synchronized(jobs) {
            jobs[job]?.let { waiting ->
                waiting.removeAll { it.view === view }
                waiting += waiter
                return
            }
            jobs[job] = mutableListOf(waiter)
        }
        val appCtx = view.context.applicationContext
        // Guarded: what a pool thread throws would end the app.
        pool.execute { guarded { fetch(appCtx, job, key, uri, sizePx, reject, remembered) } }
    }

    private fun fetch(
        ctx: Context, job: String, key: String, uri: Uri, sizePx: Int,
        reject: ((Bitmap) -> Boolean)?, remembered: Boolean,
    ) {
        // Scrolled past while it waited for its turn: not fetched at all.
        synchronized(jobs) {
            if (jobs[job]?.any { it.stillWanted } != true) {
                jobs.remove(job)
                return
            }
        }
        var bmp: Bitmap? = null
        try {
            bmp = (try { decode(ctx, uri, sizePx) } catch (_: Throwable) { null }
                ?: proxiedWebUri(uri)?.let { try { decode(ctx, it, sizePx) } catch (_: Throwable) { null } })
                // Counts as not there yet: not kept, so that asking again reads it anew.
                ?.takeUnless { reject?.invoke(it) == true }
            bmp?.let { cache.put(key, it) }
        } finally {
            val result = bmp
            main.post {
                if (result == null && remembered) failedAt.put(key, SystemClock.uptimeMillis())
                synchronized(jobs) { jobs.remove(job).orEmpty() }.filter { it.stillWanted }.forEach { show(it, result) }
            }
        }
    }

    private fun show(waiter: Waiter, bmp: Bitmap?) {
        val view = waiter.view
        if (bmp != null) {
            fadeIn(view, BitmapDrawable(view.resources, bmp), fromSkeleton = waiter.placeholder != 0)
        } else {
            // So that asking again tries again.
            if (waiter.placeholder == SKELETON) view.tag = null
            showPlaceholder(view, waiter.placeholder)
        }
        waiter.onBitmap?.invoke(bmp)
    }

    /** Gives memory back when the system asks for it. */
    fun trimMemory() {
        cache.trimToSize(cache.maxSize() / 2)
        lastMade.trimToSize(lastMade.maxSize() / 2)
    }

    /**
     * Whether [bitmap] is not a cover but the picture an app puts in while it has none yet. Shown,
     * it flickers for a moment before the real cover, so the player skips it.
     *
     * Meant are these two, and only grey pictures count (one coloured pixel makes it a cover):
     * - A see-through picture with a grey sign on it, of any size. Spotify sends its disc like
     *   this: `app/src/androidTest/assets/standins/spotify_disc.png`.
     * - A flat, dark grey tile with a small grey sign (a music note) in its middle.
     *
     * A new kind of stand-in: add its picture next to the disc and a case to `StandInTest`.
     */
    fun isStandIn(bitmap: Bitmap): Boolean = try {
        val grid = 32
        val edge = 5
        /** A pixel's shade of grey; -1 see-through, null coloured. */
        fun shade(x: Int, y: Int): Int? {
            val p = bitmap.getPixel((x * 2 + 1) * bitmap.width / (grid * 2), (y * 2 + 1) * bitmap.height / (grid * 2))
            if (Color.alpha(p) < 32) return -1
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            return if (maxOf(r, g, b) - minOf(r, g, b) > 14) null else g
        }
        fun standIn(): Boolean {
            val ground = shade(0, 0) ?: return false
            if (ground > 110) return false
            var sign = 0
            for (y in 0 until grid) for (x in 0 until grid) {
                val v = shade(x, y) ?: return false
                val apart = if ((v < 0) != (ground < 0)) 255 else kotlin.math.abs(v - ground)
                // On a see-through ground the sign may go anywhere: no cover looks like that.
                val atEdge = x < edge || y < edge || x >= grid - edge || y >= grid - edge
                if (ground >= 0 && atEdge && apart > 8) return false
                if (apart > 24) sign++
            }
            val most = if (ground < 0) 60 else 30
            return sign * 100 in grid * grid * 2..grid * grid * most
        }
        standIn()
    } catch (_: Exception) {
        false
    }

    private fun showPlaceholder(view: ImageView, placeholder: Int) {
        if (placeholder != SKELETON) view.setImageResource(placeholder)
        else if (view.drawable !is SkeletonDrawable) view.setImageDrawable(SkeletonDrawable())
    }

    /** A quick fade from the skeleton (or from nothing) to a picture that has just arrived. */
    fun fadeIn(view: ImageView, picture: Drawable, fromSkeleton: Boolean) {
        // A tint would colour the skeleton's surface too.
        val from = if (fromSkeleton && view.imageTintList == null) SkeletonDrawable.BASE else Color.TRANSPARENT
        val fade = TransitionDrawable(arrayOf(ColorDrawable(from), picture))
        fade.isCrossFadeEnabled = true
        view.setImageDrawable(fade)
        fade.startTransition(FADE_MS)
    }

    /** Fades [to] in over [from] in a square, centre-cropping view. */
    fun crossFade(view: ImageView, from: Bitmap, to: Bitmap, ms: Int) {
        // Both cut square first: layers of different shapes would be stretched to one.
        fun square(b: Bitmap): Drawable {
            val side = minOf(b.width, b.height)
            val cut = Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side)
            return BitmapDrawable(view.resources, cut)
        }
        // Without cross-fade the old one stays solid below: the same picture again shows no change.
        val fade = TransitionDrawable(arrayOf(square(from), square(to)))
        view.setImageDrawable(fade)
        fade.startTransition(ms)
    }

    /** Runs [task] off the main thread. What it throws is logged: uncaught, it would end the app. */
    fun background(task: () -> Unit) = work.execute { guarded(task) }

    /** The same for reading a picture that is on the device, which mustn't wait behind other work. */
    fun picture(task: () -> Unit) = local.execute { guarded(task) }

    private fun guarded(task: () -> Unit) {
        try {
            task()
        } catch (e: Throwable) {
            android.util.Log.e("ArtLoader", "background work failed", e)
        }
    }

    /** The last picture made for each slot, to show while it is made again. */
    private val lastMade = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 16).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    /**
     * Makes a picture off the main thread. [onBitmap] gets the previous one of [slot] at once if
     * there is one, and the new one later if it differs; `arrived` is set for a first picture.
     */
    private fun make(slot: String, make: () -> Bitmap?, onBitmap: (bitmap: Bitmap?, arrived: Boolean) -> Unit) {
        val known = lastMade[slot]
        if (known != null) onBitmap(known, false)
        local.execute {
            val bmp = try { make() } catch (_: Throwable) { null }
            if (bmp != null) lastMade.put(slot, bmp) else lastMade.remove(slot)
            main.post { if (known == null || bmp !== known) onBitmap(bmp, known == null) }
        }
    }

    /** Shows a picture made off the main thread, over a skeleton until it is there. */
    fun into(view: ImageView, slot: String, make: () -> Bitmap?) {
        view.tag = slot
        if (lastMade[slot] == null) view.setImageDrawable(SkeletonDrawable())
        make(slot, make) { bmp, arrived ->
            if (view.tag != slot) return@make
            if (bmp != null && arrived) fadeIn(view, BitmapDrawable(view.resources, bmp), fromSkeleton = true)
            else view.setImageBitmap(bmp)
        }
    }

    private fun appSlot(pkg: String, sizePx: Int) = "app:$pkg@$sizePx"

    /** Shows [pkg]'s icon in [view]. */
    fun appIcon(view: ImageView, pkg: String, sizePx: Int) {
        val ctx = view.context.applicationContext
        into(view, appSlot(pkg, sizePx)) { appIconBlocking(ctx, pkg, sizePx) }
    }

    /** [pkg]'s icon for other uses; see [make] for when [onIcon] is called. */
    fun appIcon(ctx: Context, pkg: String, sizePx: Int, onIcon: (Bitmap?) -> Unit) {
        val app = ctx.applicationContext
        make(appSlot(pkg, sizePx), { appIconBlocking(app, pkg, sizePx) }) { bmp, _ -> onIcon(bmp) }
    }

    /** Pictures of notification [Icon]s, for as long as their notification is around. */
    private val notificationIcons = WeakHashMap<Icon, Drawable.ConstantState>()

    /** Shows a notification's [icon], or [fallback] if it yields nothing. */
    fun icon(view: ImageView, icon: Icon, fallback: Drawable?) {
        view.tag = icon
        notificationIcons[icon]?.let { view.setImageDrawable(it.newDrawable(view.resources)); return }
        view.setImageDrawable(SkeletonDrawable())
        val ctx = view.context.applicationContext
        local.execute {
            val d = try { icon.loadDrawable(ctx) } catch (_: Throwable) { null }
            main.post {
                d?.constantState?.let { notificationIcons[icon] = it }
                if (view.tag !== icon) return@post
                if (d != null) fadeIn(view, d, fromSkeleton = true) else view.setImageDrawable(fallback)
            }
        }
    }

    private fun decode(ctx: Context, uri: Uri, sizePx: Int): Bitmap? {
        // Apps often point at their own (vector) drawables, which BitmapFactory cannot decode.
        if (uri.scheme.equals(ContentResolver.SCHEME_ANDROID_RESOURCE, true)) resourceBitmap(ctx, uri, sizePx)?.let { return it }
        val bytes = open(ctx, uri)?.use { readLimited(it) } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= sizePx && bounds.outHeight / (sample * 2) >= sizePx) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** `android.resource://pkg/type/name` or `android.resource://pkg/id`, rasterised at [sizePx]. */
    private fun resourceBitmap(ctx: Context, uri: Uri, sizePx: Int): Bitmap? {
        val pkg = uri.authority ?: return null
        val res = ctx.packageManager.getResourcesForApplication(pkg)
        val seg = uri.pathSegments
        val id = when (seg.size) {
            1 -> seg[0].toIntOrNull()
            2 -> @Suppress("DiscouragedApi") res.getIdentifier(seg[1], seg[0], pkg)
            else -> null
        }?.takeIf { it != 0 } ?: return null
        @Suppress("DEPRECATION")
        val d = res.getDrawableForDensity(id, ctx.resources.displayMetrics.densityDpi, null) ?: return null
        val w = if (d.intrinsicWidth > 0) d.intrinsicWidth else sizePx
        val h = if (d.intrinsicHeight > 0) d.intrinsicHeight else sizePx
        val scale = sizePx.toFloat() / maxOf(w, h)
        val bw = maxOf(1, (w * scale).toInt())
        val bh = maxOf(1, (h * scale).toInt())
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, bw, bh)
        d.draw(Canvas(bmp))
        return bmp
    }

    /**
     * Some apps (SoundCloud's `imageProvider`) wrap a web image in their own content URI, with the
     * original host and scheme appended as `_HOST_`/`_PROTOCOL_` query params. Their provider only
     * serves the real Android Auto, so for us it yields nothing; rebuild the web URL instead.
     */
    private fun proxiedWebUri(uri: Uri): Uri? {
        if (!uri.scheme.equals(ContentResolver.SCHEME_CONTENT, true) || uri.isOpaque) return null
        val host = uri.getQueryParameter("_HOST_")?.takeIf { it.isNotBlank() } ?: return null
        val scheme = uri.getQueryParameter("_PROTOCOL_")?.lowercase()?.takeIf { it == "http" || it == "https" } ?: "https"
        // The original query is kept percent-encoded as one parameter, e.g. `q%3D…%26theme%3Ddark`.
        val query = uri.encodedQuery.orEmpty().split('&')
            .filter { it.isNotEmpty() && !it.startsWith("_HOST_=") && !it.startsWith("_PROTOCOL_=") }
            .joinToString("&") { Uri.decode(it) }
        return Uri.Builder().scheme(scheme).encodedAuthority(host).encodedPath(uri.encodedPath)
            .encodedQuery(query.ifEmpty { null }).build()
    }

    private fun open(ctx: Context, uri: Uri): InputStream? = when (uri.scheme?.lowercase()) {
        "http", "https" -> (URL(uri.toString()).openConnection() as HttpURLConnection).run {
            connectTimeout = 8000
            readTimeout = 8000
            instanceFollowRedirects = true
            if (responseCode in 200..299) inputStream else { disconnect(); null }
        }
        else -> ctx.contentResolver.openInputStream(uri)
    }

    private fun readLimited(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_BYTES) return null
        }
        return out.toByteArray()
    }

    /**
     * App icon, as the launcher shows it, rendered to a bitmap. Loads it on the calling thread:
     * not for the main thread.
     */
    fun appIconBlocking(ctx: Context, pkg: String, sizePx: Int): Bitmap? {
        val key = "icon:${AppIdentity.iconKey(ctx, pkg)}@$sizePx"
        cache.get(key)?.let { return it }
        val d = AppIdentity.icon(ctx, pkg) ?: return null
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, sizePx, sizePx)
        d.draw(Canvas(bmp))
        cache.put(key, bmp)
        return bmp
    }
}
