package de.marcely.testauto.projection

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Trip
import de.marcely.testauto.carapp.CarAppNavigationEvents
import de.marcely.testauto.carapp.CarAppNavigationListener
import kotlin.math.roundToInt

/**
 * Turns Car App Library [Trip] updates from hosted navigation apps (OsmAnd, TomTom, etc.) into the
 * same state map [MapsNavigation] produces, so [NavigationService] can forward them too.
 */
internal object CarAppNavigation : ProjectionNavigationSource, CarAppNavigationListener {

    override val id: String = "car_app"
    override val currentState: Map<String, Any> get() = told

    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashMap<Any, (Map<String, Any>) -> Unit>()

    private var activePackage: String? = null
    private var active = false
    private var trip: Trip? = null
    @Volatile private var told: Map<String, Any> = mapOf("active" to false)

    init {
        CarAppNavigationEvents.addListener(this)
    }

    override fun onNavigationActive(packageName: String, active: Boolean) {
        setActive(packageName, active)
    }

    override fun onTrip(packageName: String, trip: Trip) {
        onTripInternal(packageName, trip)
    }

    override fun onNavigationEnded(packageName: String) {
        ended(packageName)
    }

    fun setActive(pkg: String, isActive: Boolean) {
        main.post {
            if (isActive) {
                activePackage = pkg
                active = true
            } else if (activePackage == null || activePackage == pkg) {
                active = false
                trip = null
                activePackage = null
            }
            publish()
        }
    }

    private fun onTripInternal(pkg: String, trip: Trip) {
        main.post {
            activePackage = pkg
            active = true
            this.trip = trip
            publish()
        }
    }

    fun ended(pkg: String) = setActive(pkg, false)

    override fun addListener(context: Context, key: Any, listener: (Map<String, Any>) -> Unit) {
        main.post {
            listeners[key] = listener
            listener(told)
        }
    }

    override fun removeListener(key: Any) {
        main.post { listeners.remove(key) }
    }

    private fun publish() {
        val next = carAppTripState(active, trip)
        if (next == told) return
        told = next
        listeners.values.toList().forEach { it(next) }
    }
}

internal fun carAppTripState(active: Boolean, trip: Trip?): Map<String, Any> {
    val state = LinkedHashMap<String, Any>()
    state["active"] = active
    if (!active || trip == null) return state
    if (trip.isLoading) {
        if (trip.steps.isEmpty()) {
            state["calculating"] = true
        } else {
            state["rerouting"] = true
        }
    }

    trip.currentRoad?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { state["currentRoad"] = it }

    val step = trip.steps.firstOrNull()
    val maneuver = step?.maneuver
    if (maneuver != null) {
        carAppManeuver(maneuver.type)?.let { (event, side) ->
            state["turnEvent"] = event
            state["turnSide"] = side
            // These name the roundabout's direction with the side: 1 clockwise, 2 anti-clockwise.
            if (event in 11..13) state["roundaboutClockwise"] = side == 1
        }
        val angle = maneuver.roundaboutExitAngle
        if (angle in 1..360) state["turnAngle"] = angle
        val number = maneuver.roundaboutExitNumber
        if (number > 0) state["turnNumber"] = number
    }
    (step?.road?.toString() ?: step?.cue?.toString())?.trim()?.takeIf { it.isNotEmpty() }?.let { state["road"] = it }

    val stepEst = trip.stepTravelEstimates.firstOrNull()
    stepEst?.remainingDistance?.let { d ->
        distanceToMeters(d)?.let { state["meters"] = it }
        if (d.displayUnit > 0) state["distanceUnit"] = d.displayUnit
    }

    val destinations = trip.destinations
    val destEstimates = trip.destinationTravelEstimates
    val stops = maxOf(destinations.size, destEstimates.size)
    if (stops > 0) {
        state["stopsLeft"] = stops
    }
    destEstimates.lastOrNull()?.let { last ->
        last.remainingDistance?.let { d ->
            distanceToMeters(d)?.let { state["metersLeft"] = it }
            if ("distanceUnit" !in state && d.displayUnit > 0) state["distanceUnit"] = d.displayUnit
        }
        val sec = last.remainingTimeSeconds
        if (sec >= 0) state["secondsLeft"] = sec
    }
    destinations.lastOrNull()?.let { last ->
        val name = last.name?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: last.address?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        if (name != null) state["destination"] = name
    }
    return state
}

internal fun distanceToMeters(distance: Distance): Int? {
    val v = distance.displayDistance
    if (v < 0 || v.isNaN()) return null
    val factor = when (distance.displayUnit) {
        Distance.UNIT_METERS -> 1.0
        Distance.UNIT_KILOMETERS, Distance.UNIT_KILOMETERS_P1 -> 1000.0
        Distance.UNIT_MILES, Distance.UNIT_MILES_P1 -> 1609.34
        Distance.UNIT_FEET -> 0.3048
        Distance.UNIT_YARDS -> 0.9144
        else -> return null
    }
    return (v * factor).roundToInt()
}

/** Maps Car App Library [Maneuver.type] to Android Auto's `(turnEvent, turnSide)` pair. */
internal fun carAppManeuver(type: Int): Pair<Int, Int>? = when (type) {
    Maneuver.TYPE_DEPART -> 1 to 3
    Maneuver.TYPE_NAME_CHANGE -> 2 to 3
    Maneuver.TYPE_KEEP_LEFT, Maneuver.TYPE_TURN_SLIGHT_LEFT -> 3 to 1
    Maneuver.TYPE_KEEP_RIGHT, Maneuver.TYPE_TURN_SLIGHT_RIGHT -> 3 to 2
    Maneuver.TYPE_TURN_NORMAL_LEFT -> 4 to 1
    Maneuver.TYPE_TURN_NORMAL_RIGHT -> 4 to 2
    Maneuver.TYPE_TURN_SHARP_LEFT -> 5 to 1
    Maneuver.TYPE_TURN_SHARP_RIGHT -> 5 to 2
    Maneuver.TYPE_U_TURN_LEFT, Maneuver.TYPE_ON_RAMP_U_TURN_LEFT -> 6 to 1
    Maneuver.TYPE_U_TURN_RIGHT, Maneuver.TYPE_ON_RAMP_U_TURN_RIGHT -> 6 to 2
    Maneuver.TYPE_ON_RAMP_SLIGHT_LEFT, Maneuver.TYPE_ON_RAMP_NORMAL_LEFT, Maneuver.TYPE_ON_RAMP_SHARP_LEFT -> 7 to 1
    Maneuver.TYPE_ON_RAMP_SLIGHT_RIGHT, Maneuver.TYPE_ON_RAMP_NORMAL_RIGHT, Maneuver.TYPE_ON_RAMP_SHARP_RIGHT -> 7 to 2
    Maneuver.TYPE_OFF_RAMP_SLIGHT_LEFT, Maneuver.TYPE_OFF_RAMP_NORMAL_LEFT -> 8 to 1
    Maneuver.TYPE_OFF_RAMP_SLIGHT_RIGHT, Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT -> 8 to 2
    Maneuver.TYPE_FORK_LEFT -> 9 to 1
    Maneuver.TYPE_FORK_RIGHT -> 9 to 2
    Maneuver.TYPE_MERGE_LEFT -> 10 to 1
    Maneuver.TYPE_MERGE_RIGHT -> 10 to 2
    Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED -> 10 to 3
    Maneuver.TYPE_ROUNDABOUT_ENTER_CW -> 11 to 1
    Maneuver.TYPE_ROUNDABOUT_ENTER_CCW -> 11 to 2
    Maneuver.TYPE_ROUNDABOUT_EXIT_CW -> 12 to 1
    Maneuver.TYPE_ROUNDABOUT_EXIT_CCW -> 12 to 2
    Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW, Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW_WITH_ANGLE -> 13 to 1
    Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW, Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW_WITH_ANGLE -> 13 to 2
    Maneuver.TYPE_STRAIGHT -> 14 to 3
    Maneuver.TYPE_FERRY_BOAT -> 16 to 3
    Maneuver.TYPE_FERRY_BOAT_LEFT -> 16 to 1
    Maneuver.TYPE_FERRY_BOAT_RIGHT -> 16 to 2
    Maneuver.TYPE_FERRY_TRAIN -> 17 to 3
    Maneuver.TYPE_FERRY_TRAIN_LEFT -> 17 to 1
    Maneuver.TYPE_FERRY_TRAIN_RIGHT -> 17 to 2
    Maneuver.TYPE_DESTINATION, Maneuver.TYPE_DESTINATION_STRAIGHT -> 19 to 3
    Maneuver.TYPE_DESTINATION_LEFT -> 19 to 1
    Maneuver.TYPE_DESTINATION_RIGHT -> 19 to 2
    else -> null
}
