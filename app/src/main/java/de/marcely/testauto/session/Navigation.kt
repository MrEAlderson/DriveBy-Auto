package de.marcely.testauto.session

import android.content.Context
import android.os.SystemClock
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.ui.CarRail

/**
 * "Take me there" from a car screen (a fuel station in Fuelio, say). As in Android Auto, it goes
 * to the car screen of one navigation app, the standard one, never to a phone app.
 */
object Navigation {

    /** `androidx.car.app.CarContext.ACTION_NAVIGATE`. */
    const val ACTION_NAVIGATE = "androidx.car.app.action.NAVIGATE"

    private const val GEO = "geo:"
    private const val GOOGLE = "google.navigation:"

    /** A destination waits only this long for its app's screen: later it would be a surprise. */
    private const val PENDING_MS = 60_000L

    private class Pending(val packageName: String, val destination: String, val since: Long)

    private var pending: Pending? = null

    /** Whether a car app asking to start this wants to be navigated somewhere. */
    fun isRequest(action: String?, destination: String?): Boolean =
        action == ACTION_NAVIGATE || destination != null && isDestination(destination)

    fun isDestination(uri: String) = uri.startsWith(GEO) || uri.startsWith(GOOGLE)

    /** The apps that can be the standard one: those with a car screen of their own showing a map. */
    fun apps(ctx: Context): List<MediaApp> = among(MediaApp.discover(ctx))

    /** The same, out of apps already looked up. */
    fun among(apps: List<MediaApp>): List<MediaApp> =
        apps.filter { it.projection || it.carAppCategory == MediaApp.CATEGORY_NAVIGATION }

    /** The standard one among [apps]; null if none was chosen or it is gone. */
    fun standard(ctx: Context, apps: List<MediaApp>): MediaApp? {
        val chosen = CarRail.Settings.navigationApp(ctx) ?: return null
        return apps.firstOrNull { it.packageName == chosen }
    }

    /** Keeps [destination] for the car screen of [packageName], which is about to be shown. */
    fun send(packageName: String, destination: String) {
        pending = Pending(packageName, destination, SystemClock.elapsedRealtime())
    }

    fun isWaiting(packageName: String) = pending?.packageName == packageName

    /** The destination waiting for [packageName]'s screen, handed out once. */
    fun take(packageName: String): String? {
        val p = pending?.takeIf { it.packageName == packageName } ?: return null
        pending = null
        return p.destination.takeIf { SystemClock.elapsedRealtime() - p.since < PENDING_MS }
    }

    /** [destination] as Car App Library navigation apps take it: a `geo:` address. */
    fun forCarApp(destination: String): String {
        if (!destination.startsWith(GOOGLE)) return destination
        val query = parameter(destination.removePrefix(GOOGLE).trimStart('/', '?'), "q") ?: return destination
        return "geo:0,0?q=$query"
    }

    /** [destination] as Maps' car screen starts guidance to it. Encoded parts stay as they are. */
    fun forMaps(destination: String): String {
        if (!destination.startsWith(GEO)) return destination
        val rest = destination.removePrefix(GEO)
        // A query says more precisely what is meant than the point before it, which may be 0,0.
        val query = parameter(rest.substringAfter('?', ""), "q")?.let(::withoutLabel)
        val point = rest.substringBefore('?').substringBefore(';')
        val target = query?.takeIf { it.isNotEmpty() }
            ?: point.takeIf { it.isNotEmpty() && it != "0,0" }
            ?: return destination
        return "google.navigation:q=$target"
    }

    private fun parameter(query: String, name: String): String? =
        query.split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')

    private val LABELLED_POINT = Regex("""^(-?[\d.]+(?:,|%2C)-?[\d.]+)(?:\(|%28).*""", RegexOption.IGNORE_CASE)

    /** `lat,lng(Name)` is a point with a name for it: guidance wants the point alone. */
    private fun withoutLabel(query: String) = LABELLED_POINT.matchEntire(query)?.groupValues?.get(1) ?: query
}
