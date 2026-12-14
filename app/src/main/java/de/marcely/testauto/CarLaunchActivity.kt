package de.marcely.testauto

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.widget.Toast
import de.marcely.testauto.apps.CarAppPackages
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.apps.Shortcuts
import de.marcely.testauto.apps.UniversalApp
import de.marcely.testauto.session.CarSession
import de.marcely.testauto.ui.CarRail

/**
 * Entry point for the separately installed car apps ([CarAppPackages]) and the universal app
 * ([UniversalApp]): they send their `testauto://car/…` address here, and we open the car screen
 * in its own task. Only car-screen addresses are accepted.
 *
 * A virtual display opens an installed app again whenever it reloads. There the window gets back
 * what it showed last ([CarSession]); on the phone's own screen the app opens as itself. The
 * universal app shows what was picked last everywhere.
 *
 * It shows nothing itself. Finding the screen may mean going through every installed app, which
 * happens off the main thread: see-through until then.
 */
class CarLaunchActivity : Activity() {
    /** The screen this was started for. Read at once: a shared task may be moved to another later. */
    private var displayId = Display.DEFAULT_DISPLAY

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        displayId = windowManager.defaultDisplay.displayId
        val onVirtualDisplay = CarSession.onVirtualDisplay(this)
        Thread {
            val target = try {
                intent?.data?.let { data ->
                    if (data == UniversalApp.URI) universal() else installed(data.toString(), onVirtualDisplay)
                }
            } catch (e: Exception) {
                Log.w("CarLaunchActivity", "can't find the screen to open", e)
                null
            }
            runOnUiThread { open(target) }
        }.start()
    }

    private fun open(target: Intent?) {
        // Left meanwhile: nothing is to come up over what the user went to.
        if (isFinishing || isDestroyed) return
        if (target == null) {
            Toast.makeText(this, R.string.shortcut_app_missing, Toast.LENGTH_LONG).show()
        } else {
            // Pinned to our own screen: with two panes starting together, an app's existing task
            // would otherwise follow whichever display the launch happened to come from.
            startActivity(
                target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle(),
            )
        }
        finish()
    }

    private fun installed(entry: String, onVirtualDisplay: Boolean): Intent? {
        val own = MediaApp.fromIntent(this, intent)?.takeIf(::mayOpen)
        val picked = if (onVirtualDisplay) CarSession.choice(this, entry) else null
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
