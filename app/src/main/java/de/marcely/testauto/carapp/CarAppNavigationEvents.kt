package de.marcely.testauto.carapp

import androidx.car.app.navigation.model.Trip
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Observer interface for navigation events emitted by a [CarAppHost] session.
 */
interface CarAppNavigationListener {
    fun onNavigationActive(packageName: String, active: Boolean)
    fun onTrip(packageName: String, trip: Trip)
    fun onNavigationEnded(packageName: String)
}

/**
 * Event bus / observer registry allowing navigation telemetry receivers to listen to
 * [CarAppHost] navigation events without tightly coupling [CarAppHost] to concrete receivers.
 */
object CarAppNavigationEvents {
    private val listeners = CopyOnWriteArrayList<CarAppNavigationListener>()

    fun addListener(listener: CarAppNavigationListener) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: CarAppNavigationListener) {
        listeners.remove(listener)
    }

    fun notifyActive(packageName: String, active: Boolean) {
        listeners.forEach { it.onNavigationActive(packageName, active) }
    }

    fun notifyTrip(packageName: String, trip: Trip) {
        listeners.forEach { it.onTrip(packageName, trip) }
    }

    fun notifyEnded(packageName: String) {
        listeners.forEach { it.onNavigationEnded(packageName) }
    }
}
