package de.marcely.testauto.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import de.marcely.testauto.R

/**
 * Runs [start], which opens a screen of the system's or of another app. Head units and trimmed
 * systems lack some of them (settings pages, the file picker), or don't let us open them: then the
 * user is told instead. False if it didn't open. May be called on any thread.
 */
fun launchSafely(ctx: Context, start: () -> Unit): Boolean {
    val failure = try {
        start()
        return true
    } catch (e: ActivityNotFoundException) {
        e
    } catch (e: SecurityException) {
        e
    }
    Log.w("SafeStart", "can't open it", failure)
    val app = ctx.applicationContext
    ContextCompat.getMainExecutor(app).execute {
        Toast.makeText(app, R.string.cannot_open, Toast.LENGTH_LONG).show()
    }
    return false
}

/** [Context.startActivity] by way of [launchSafely]. */
fun Context.startSafely(intent: Intent): Boolean = launchSafely(this) { startActivity(intent) }
