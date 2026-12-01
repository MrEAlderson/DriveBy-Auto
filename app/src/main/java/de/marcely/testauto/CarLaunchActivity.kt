package de.marcely.testauto

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/**
 * Entry point for the separately installed car apps ([CarAppPackages]) and the universal app
 * ([UniversalApp]): they send their `testauto://car/…` address here, and we open the car screen
 * in its own task. Only car-screen addresses are accepted.
 *
 * A virtual display opens an installed app again whenever it reloads. There the window gets back
 * what it showed last ([CarSession]); on the phone's own screen the app opens as itself. The
 * universal app shows what was picked last everywhere.
 */
class CarLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = intent?.data?.let { data ->
            if (data == UniversalApp.URI) universal() else installed(data.toString())
        }
        if (target == null) {
            Toast.makeText(this, R.string.shortcut_app_missing, Toast.LENGTH_LONG).show()
        } else {
            startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }

    private fun installed(entry: String): Intent? {
        val own = MediaApp.fromIntent(this, intent)?.takeIf(::mayOpen)
        val picked = if (CarSession.onVirtualDisplay(this)) CarSession.choice(this, entry) else null
        // Opened afresh: what was picked before is over.
        if (picked == null) CarSession.forget(this, entry)
        val app = picked ?: own ?: return null
        return Shortcuts.launchIntent(this, app).putExtra(CarSession.EXTRA_ENTRY, entry)
    }

    /**
     * Any app may send us an address. An ordinary Android app runs by way of root, so only one
     * that the user added, or that is listed anyway as a game for the car, is opened that way.
     */
    private fun mayOpen(app: MediaApp): Boolean = !app.android ||
        app.packageName in CarRail.Settings.androidApps(this) || MediaApp.isParkedGame(this, app.packageName)

    private fun universal(): Intent? {
        val picked = CarSession.choice(this, CarSession.UNIVERSAL)?.takeIf(::mayOpen)
        val app = picked ?: MediaApp.discover(this).firstOrNull() ?: return null
        return Shortcuts.launchIntent(this, app)
            .putExtra(CarSession.EXTRA_ENTRY, CarSession.UNIVERSAL)
            .putExtra(CarSession.EXTRA_SHOW_LAUNCHER, picked == null)
    }
}
