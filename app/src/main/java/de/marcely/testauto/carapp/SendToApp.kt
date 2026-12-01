package de.marcely.testauto.carapp

import android.util.Log

/**
 * Runs [call], which passes something on to a car app through one of the library's delegates.
 * Those throw a [RuntimeException] where the app's process is gone, and what is on screen outlives
 * it for a while: a tap then must not end this app. False if the call didn't go through.
 */
internal inline fun sendToApp(call: () -> Unit): Boolean = try {
    call()
    true
} catch (e: RuntimeException) {
    Log.w("CarAppHost", "the car app can't be reached", e)
    false
}
