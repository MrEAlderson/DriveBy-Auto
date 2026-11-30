package de.marcely.testauto.carapp.map

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper

/** Where the phone is. */
object PhoneLocation {

    val PERMISSIONS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    private const val INTERVAL_MS = 1000L
    private const val STEP_M = 3f
    /** After this long a coarser position is taken over a finer one. */
    private const val OUTDATED_MS = 10_000L

    fun allowed(context: Context): Boolean =
        PERMISSIONS.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Where the phone was last found to be. */
    @SuppressLint("MissingPermission")
    fun last(context: Context): WorldPoint? {
        if (!allowed(context)) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        // A provider may need the finer permission, which the user need not have given.
        val newest = manager.getProviders(true)
            .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time } ?: return null
        return WorldPoint.of(newest.latitude, newest.longitude)
    }

    /**
     * Calls [moved] with each new position, on the main thread, until the returned function is
     * called. Null if the position may not be read.
     */
    @SuppressLint("MissingPermission")
    fun watch(context: Context, moved: (WorldPoint) -> Unit): (() -> Unit)? {
        if (!allowed(context)) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        var best: Location? = null
        // Written out: before Android 11 the system calls the older methods too.
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                val held = best
                // Several sources answer. A much coarser one doesn't pull the pin away.
                if (held != null && location.accuracy > held.accuracy * 2 &&
                    location.time - held.time < OUTDATED_MS
                ) return
                best = location
                moved(WorldPoint.of(location.latitude, location.longitude))
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        for (provider in manager.getProviders(true)) {
            if (provider == LocationManager.PASSIVE_PROVIDER) continue
            runCatching { manager.requestLocationUpdates(provider, INTERVAL_MS, STEP_M, listener, Looper.getMainLooper()) }
        }
        return { manager.removeUpdates(listener) }
    }
}
