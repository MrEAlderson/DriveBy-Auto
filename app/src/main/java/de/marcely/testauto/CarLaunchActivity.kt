package de.marcely.testauto

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import de.marcely.testauto.projection.CarProjectionActivity

/**
 * Entry point for the separately installed car apps ([CarAppPackages]): they send their car
 * screen's `testauto://car/…` address here, and we open that screen in its own task.
 * Only car-screen addresses are accepted.
 */
class CarLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data = intent?.data
        val target = when {
            data == null -> null
            data.pathSegments.firstOrNull() == MediaApp.MAPS_PACKAGE && data.getQueryParameter("svc").isNullOrEmpty() ->
                Intent(Intent.ACTION_VIEW, data, this, CarProjectionActivity::class.java)
            else -> MediaApp.fromIntent(this, intent)?.let { Shortcuts.launchIntent(this, it) }
        }
        if (target == null) {
            Toast.makeText(this, R.string.shortcut_app_missing, Toast.LENGTH_LONG).show()
        } else {
            startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }
}
