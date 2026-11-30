package de.marcely.testauto.carapp.map

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.sinh
import kotlin.math.tan
import kotlin.math.cos

/** A place on the Web Mercator world, both axes running from 0 to 1 (west to east, north to south). */
data class WorldPoint(val x: Double, val y: Double) {

    val latitude: Double get() = Math.toDegrees(atan(sinh(PI * (1 - 2 * y))))
    val longitude: Double get() = x * 360 - 180

    companion object {
        /** The projection's edge: nothing nearer a pole is on the map. */
        private const val MAX_LATITUDE = 85.05112878

        fun of(latitude: Double, longitude: Double): WorldPoint {
            val lat = Math.toRadians(latitude.coerceIn(-MAX_LATITUDE, MAX_LATITUDE))
            return WorldPoint((longitude + 180) / 360, (1 - ln(tan(lat) + 1 / cos(lat)) / PI) / 2)
        }
    }
}

/** What a map shows: [center] lies in the middle of its view, magnified by [zoom] (tile levels). */
data class MapCamera(val center: WorldPoint, val zoom: Double) {

    /**
     * The camera [t] of the way (0 to 1) from this one to [to]. The zoom changes evenly; the
     * middle moves with the scale, so that places on screen glide straight instead of swinging.
     */
    fun toward(to: MapCamera, t: Double): MapCamera {
        val zoom = zoom + (to.zoom - zoom) * t
        fun span(z: Double) = Math.pow(2.0, -z)
        val change = span(to.zoom) - span(this.zoom)
        val share = if (Math.abs(change) < 1e-12) t else (span(zoom) - span(this.zoom)) / change
        return MapCamera(
            WorldPoint(center.x + (to.center.x - center.x) * share, center.y + (to.center.y - center.y) * share), zoom)
    }

    companion object {
        const val MIN_ZOOM = 3.0
        const val MAX_ZOOM = 19.0
        /** How close a single place is shown. */
        private const val SINGLE_ZOOM = 15.0
        /** Places close together aren't magnified beyond this. */
        private const val FIT_MAX_ZOOM = 16.0

        /**
         * The camera showing all [points] within the part of a view from ([left], [top]) to
         * ([right], [bottom]), which need not be its middle. [world] is the whole world's width
         * in view pixels at zoom 0.
         */
        fun fit(
            points: List<WorldPoint>, viewWidth: Int, viewHeight: Int,
            left: Float, top: Float, right: Float, bottom: Float, world: Double,
        ): MapCamera? {
            if (points.isEmpty() || right <= left || bottom <= top) return null
            val minX = points.minOf { it.x }
            val maxX = points.maxOf { it.x }
            val minY = points.minOf { it.y }
            val maxY = points.maxOf { it.y }
            fun zoomFor(room: Float, span: Double) = if (span <= 0) Double.MAX_VALUE else log2(room / (span * world))
            val closest = minOf(zoomFor(right - left, maxX - minX), zoomFor(bottom - top, maxY - minY))
            val zoom = if (closest == Double.MAX_VALUE) SINGLE_ZOOM else closest.coerceIn(MIN_ZOOM, FIT_MAX_ZOOM)
            val size = world * Math.pow(2.0, zoom)
            // The places' middle goes to the free part's middle.
            val offsetX = (left + right) / 2.0 - viewWidth / 2.0
            val offsetY = (top + bottom) / 2.0 - viewHeight / 2.0
            return MapCamera(WorldPoint((minX + maxX) / 2 - offsetX / size, (minY + maxY) / 2 - offsetY / size), zoom)
        }
    }
}
