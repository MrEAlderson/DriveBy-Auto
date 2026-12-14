package de.marcely.testauto.ui

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.apps.Shortcuts
import de.marcely.testauto.session.CarSession

/**
 * Brings setting changes to a running car screen: at once where it is on show (beside the
 * settings, or on another display), else as soon as it comes back. Nothing has to be stopped or
 * installed again.
 *
 * Create it in `onCreate`. [apply] gets the keys ([CarRail.Settings]) that changed since the
 * screen last looked, on the main thread, and only while the screen is started.
 */
class LiveSettings(private val activity: ComponentActivity, private val apply: (changed: Set<String>) -> Unit) :
    DefaultLifecycleObserver, SharedPreferences.OnSharedPreferenceChangeListener {

    private val prefs = CarRail.Settings.preferences(activity)
    private var seen: Map<String, Any?> = HashMap(prefs.all)
    private val main = Handler(Looper.getMainLooper())
    /** Several changes made together are taken together. */
    private val check = Runnable { check() }

    init {
        // Only held weakly by the preferences; the lifecycle holds this.
        prefs.registerOnSharedPreferenceChangeListener(this)
        activity.lifecycle.addObserver(this)
    }

    override fun onSharedPreferenceChanged(preferences: SharedPreferences?, key: String?) {
        main.removeCallbacks(check)
        main.post(check)
    }

    override fun onStart(owner: LifecycleOwner) = check()

    override fun onDestroy(owner: LifecycleOwner) {
        main.removeCallbacks(check)
        prefs.unregisterOnSharedPreferenceChangeListener(this)
    }

    private fun check() {
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || activity.isFinishing) return
        val now: Map<String, Any?> = HashMap(prefs.all)
        val changed = (now.keys + seen.keys).filterTo(HashSet()) { now[it] != seen[it] }
        if (changed.isEmpty()) return
        seen = now
        apply(changed)
    }
}

/**
 * A media screen whose app the settings now show in its other form (media library or the app's
 * own car screens) makes way for that one. True if it did.
 */
fun Activity.switchForm(app: MediaApp): Boolean {
    val other = MediaApp.preferredForm(this, app)
    if (other.isCarApp == app.isCarApp) return false
    val next = Shortcuts.launchIntent(this, other).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    CarSession.entryOf(intent)?.let { next.putExtra(CarSession.EXTRA_ENTRY, it) }
    startActivity(next)
    finishAndRemoveTask()
    return true
}
