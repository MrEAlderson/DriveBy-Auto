package de.marcely.testauto.carapp.map

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * OpenStreetMap's vector tiles: the map's shapes, which the app colours itself. Its servers are
 * free to use on conditions (operations.osmfoundation.org/policies/vector): the app names itself,
 * keeps tiles for at least a week or as long as the server says, fetches no more than is looked
 * at (here at most two at a time), and shows where the map is from ([ATTRIBUTION]).
 */
object OsmTiles {
    const val ATTRIBUTION = "© OpenStreetMap contributors"
    /** Closer views magnify these. */
    const val MAX_ZOOM = 14

    private const val TAG = "OsmTiles"
    private const val URL_BASE = "https://vector.openstreetmap.org/shortbread_v1"
    private const val USER_AGENT = "CarScreenHost/1.0 (Android car screen app)"
    private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
    private const val RETRY_MS = 30_000L
    private const val DISK_LIMIT = 50L * 1024 * 1024
    private const val TIMEOUT_MS = 10_000
    private const val KEPT_IN_MEMORY = 48
    private const val READS_PER_TRIM = 200

    data class Tile(val zoom: Int, val x: Int, val y: Int)

    private class Waiting(val wanted: () -> Boolean, val arrived: () -> Unit)

    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "osm-tiles").apply { isDaemon = true } }
    private val memory = LruCache<Tile, MapTile>(KEPT_IN_MEMORY)

    /** The tiles under way, each with those waiting for it. Guarded by itself. */
    private val loading = HashMap<Tile, MutableList<Waiting>>()
    private val failed = ConcurrentHashMap<Tile, Long>()
    /** Tiles fetched until the folder is looked at again; none yet, so the first read does. */
    private var untilTrim = 0

    /** Gives memory back when the system asks for it; tiles are read from disk again. */
    fun trimMemory() = memory.trimToSize(KEPT_IN_MEMORY / 4)

    /** The tile if it is at hand. */
    fun cached(tile: Tile): MapTile? = memory.get(tile)

    /**
     * Reads [tile] unless that is already under way, and calls [arrived] on the main thread once
     * it is at hand. [wanted] is asked when its turn comes: a map moved on needs it no longer.
     */
    fun request(context: Context, tile: Tile, wanted: () -> Boolean, arrived: () -> Unit) {
        val failure = failed[tile]
        if (failure != null && SystemClock.elapsedRealtime() - failure < RETRY_MS) return
        synchronized(loading) {
            val under = loading[tile]
            // A map drawn anew while the tile is on its way waits for it too.
            if (under != null) {
                under += Waiting(wanted, arrived)
                return
            }
            loading[tile] = mutableListOf(Waiting(wanted, arrived))
        }
        val directory = File(context.applicationContext.cacheDir, "osm-vector")
        pool.execute {
            var read: MapTile? = null
            var tried = false
            try {
                if (synchronized(loading) { loading[tile].orEmpty().any { it.wanted() } }) {
                    tried = true
                    trimNowAndThen(directory)
                    read = load(directory, tile)
                    val arrivedTile = read
                    if (arrivedTile == null) {
                        failed[tile] = SystemClock.elapsedRealtime()
                    } else {
                        failed.remove(tile)
                        memory.put(tile, arrivedTile)
                    }
                }
            } catch (e: Throwable) {
                // Uncaught on this thread it would end the app. The map does without the tile.
                Log.e(TAG, "tile $tile failed", e)
                failed[tile] = SystemClock.elapsedRealtime()
            } finally {
                val waiting = synchronized(loading) { loading.remove(tile).orEmpty() }
                // Also after a failure: the map then asks again, later. One that wasn't tried
                // is asked for again by whoever has come to want it meanwhile.
                val delay = if (tried && read == null) RETRY_MS else 0
                main.postDelayed({ waiting.filter { tried || it.wanted() }.forEach { it.arrived() } }, delay)
            }
        }
    }

    /** From disk while still fresh, else from the server; a stale one rather than none. */
    private fun load(directory: File, tile: Tile): MapTile? {
        // The file's time says until when it is fresh.
        val file = File(directory, "${tile.zoom}-${tile.x}-${tile.y}.mvt")
        val stored = if (file.isFile) parse(tile, runCatching { file.readBytes() }.getOrNull()) else null
        if (stored != null && file.lastModified() > System.currentTimeMillis()) return stored
        return try {
            fetch(tile, file) ?: stored
        } catch (e: Exception) {
            Log.w(TAG, "tile $tile: $e")
            stored
        }
    }

    private fun parse(tile: Tile, bytes: ByteArray?): MapTile? = try {
        bytes?.let(MapTile::read)
    } catch (e: RuntimeException) {
        Log.w(TAG, "tile $tile can't be read: $e")
        null
    }

    private fun fetch(tile: Tile, file: File): MapTile? {
        val connection = URL("$URL_BASE/${tile.zoom}/${tile.x}/${tile.y}.mvt").openConnection() as HttpURLConnection
        try {
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "tile $tile: HTTP ${connection.responseCode}")
                return null
            }
            val bytes = connection.inputStream.use { it.readBytes() }
            val read = parse(tile, bytes) ?: return null
            runCatching {
                file.parentFile?.mkdirs()
                file.writeBytes(bytes)
                file.setLastModified(System.currentTimeMillis() + freshFor(connection.getHeaderField("Cache-Control")))
            }
            return read
        } finally {
            connection.disconnect()
        }
    }

    private fun freshFor(cacheControl: String?): Long {
        val seconds = cacheControl?.let { Regex("max-age=(\\d+)").find(it) }?.groupValues?.get(1)?.toLongOrNull()
        return maxOf(WEEK_MS, (seconds ?: 0) * 1000)
    }

    /** At the first read and every so many after it. */
    @Synchronized
    private fun trimNowAndThen(directory: File) {
        if (untilTrim-- > 0) return
        untilTrim = READS_PER_TRIM
        trim(directory)
    }

    /** The oldest tiles go while the folder is too large. */
    private fun trim(directory: File) {
        // The picture tiles of earlier builds.
        directory.resolveSibling("osm").deleteRecursively()
        val files = directory.listFiles() ?: return
        var size = files.sumOf { it.length() }
        for (file in files.sortedBy { it.lastModified() }) {
            if (size <= DISK_LIMIT) break
            size -= file.length()
            file.delete()
        }
    }
}
