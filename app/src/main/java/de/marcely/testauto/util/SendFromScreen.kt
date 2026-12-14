package de.marcely.testauto.util

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * [PendingIntent.send] for something the user has just tapped. From Android 14 on, a screen has
 * to say that it lends its right to come to the front: without that, what another app's intent
 * would open is dropped without a word. Only an intent that opens a screen is given it.
 */
fun PendingIntent.sendFromScreen(context: Context? = null, fillIn: Intent? = null) {
    // Before Android 12 there is no telling what an intent opens: those send as they did.
    val options = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && isActivity) {
        ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
            } else {
                @Suppress("DEPRECATION")
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            },
        ).toBundle()
    } else null
    send(context, 0, fillIn, null, null, null, options)
}
