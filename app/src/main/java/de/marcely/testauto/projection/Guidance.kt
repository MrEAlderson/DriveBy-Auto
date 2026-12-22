package de.marcely.testauto.projection

import android.app.Notification
import android.content.Context
import de.marcely.testauto.SessionAccessService
import java.util.Locale

/**
 * Whether a navigation app is guiding now, for the assistant: it only offers to stop or change
 * guidance it knows of.
 */
internal object Guidance {
    private val sources: List<ProjectionNavigationSource> = listOf(MapsNavigation, CarAppNavigation)

    /** Keeps the sources listening: they only know while somebody asks them. */
    fun follow(ctx: Context) = sources.forEach { it.addListener(ctx, this) {} }

    /** What is left of the way; nothing where the navigation app doesn't say. */
    fun rest(): RestOfTheWay {
        val state = sources.map { it.currentState }.firstOrNull { it["active"] == true } ?: return RestOfTheWay(0, "", 0)
        return RestOfTheWay.of((state["secondsLeft"] as? Number)?.toLong(), (state["metersLeft"] as? Number)?.toInt(),
            (state["distanceUnit"] as? Number)?.toInt())
    }

    /** On our car screens; or Maps anywhere else, by the notification it guides with. */
    fun isActive(ctx: Context): Boolean =
        sources.any { it.currentState["active"] == true } || isMapsGuiding(ctx)

    private fun isMapsGuiding(ctx: Context): Boolean {
        val maps = CarProjection.projectionPackages(ctx)
        return SessionAccessService.notifications().any {
            it.packageName in maps && it.isOngoing && it.notification.category == Notification.CATEGORY_NAVIGATION
        }
    }
}

/**
 * The seconds left, and the distance as shown to the driver, in [unit] (`androidx.car.app.model.
 * Distance`'s). Zero and empty where unknown.
 */
internal data class RestOfTheWay(val secondsLeft: Long, val distance: String, val unit: Int) {
    companion object {
        private const val METERS = 1
        private const val KILOMETERS = 2
        private const val MILES = 4
        private const val YARDS = 7

        /** [turnUnit]: what the next turn's distance is shown in, for whether the driver has miles or kilometers. */
        fun of(seconds: Long?, meters: Int?, turnUnit: Int?): RestOfTheWay {
            val time = seconds?.coerceAtLeast(0) ?: 0
            return when {
                meters == null || meters < 0 -> RestOfTheWay(time, "", 0)
                turnUnit in MILES..YARDS -> RestOfTheWay(time, inTenths(meters / 1609.344), MILES)
                meters < 1000 -> RestOfTheWay(time, "$meters", METERS)
                else -> RestOfTheWay(time, inTenths(meters / 1000.0), KILOMETERS)
            }
        }

        private fun inTenths(value: Double) = String.format(Locale.ROOT, "%.1f", value)
    }
}
