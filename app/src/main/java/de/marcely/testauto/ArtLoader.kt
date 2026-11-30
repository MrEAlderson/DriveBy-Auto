package de.marcely.testauto

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.support.v4.media.MediaDescriptionCompat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Process-wide artwork loader. One memory cache and one small thread pool are shared by every
 * car screen, so having several "apps" open does not multiply the memory use.
 */
object ArtLoader {
    private const val MAX_BYTES = 8 * 1024 * 1024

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
    private val main = Handler(Looper.getMainLooper())

    fun load(view: ImageView, desc: MediaDescriptionCompat?, sizePx: Int, placeholder: Int, skeleton: Boolean = true) {
        load(view, desc?.iconBitmap, desc?.iconUri, sizePx, placeholder, skeleton)
    }

    /**
     * [onBitmap] receives the artwork once shown (null when there is none). While a [uri] is still
     * loading the view shows a shimmering [SkeletonDrawable] when [skeleton] is set (and there is a
     * placeholder at all); [placeholder] is only shown when there is no artwork or it failed.
     */
    fun load(
        view: ImageView, bitmap: Bitmap?, uri: Uri?, sizePx: Int, placeholder: Int,
        skeleton: Boolean = true, onBitmap: ((Bitmap?) -> Unit)? = null,
    ) {
        if (bitmap != null) {
            view.tag = null
            view.setImageBitmap(bitmap)
            onBitmap?.invoke(bitmap)
            return
        }
        if (uri == null) {
            view.tag = null
            view.setImageResource(placeholder)
            onBitmap?.invoke(null)
            return
        }
        val key = "$uri@$sizePx"
        view.tag = key
        cache.get(key)?.let { view.setImageBitmap(it); onBitmap?.invoke(it); return }
        if (skeleton && placeholder != 0) view.setImageDrawable(SkeletonDrawable()) else view.setImageResource(placeholder)
        val appCtx = view.context.applicationContext
        pool.execute {
            val bmp = try { decode(appCtx, uri, sizePx) } catch (_: Throwable) { null }
                ?: proxiedWebUri(uri)?.let { try { decode(appCtx, it, sizePx) } catch (_: Throwable) { null } }
            if (bmp != null) cache.put(key, bmp)
            main.post {
                // The view may have been recycled for another item meanwhile.
                if (view.tag == key) {
                    if (bmp != null) view.setImageBitmap(bmp) else view.setImageResource(placeholder)
                    onBitmap?.invoke(bmp)
                }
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

    /** App icon, as the launcher shows it, rendered to a bitmap, used for shortcuts and the recents entry. */
    fun appIcon(ctx: Context, pkg: String, sizePx: Int): Bitmap? {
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
