package de.marcely.testauto.voice

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import de.marcely.testauto.apps.MediaApp

/** A car screen a voice command can be meant for. */
interface CarScreen {
    /** The app on show; null while there is none, or where the screen is only part of another. */
    val shownApp: MediaApp?

    /** Whether its player says something is playing. */
    val isPlayingMedia: Boolean get() = false

    /** Whether it offers the way to another app. */
    val offersSwitcher: Boolean

    /** Shows [app] in this screen's window instead, as the app switcher does. */
    fun switchTo(app: MediaApp)

    /** Takes the destination waiting for its app ([de.marcely.testauto.session.Navigation]). */
    fun takeVoiceDestination() {}

    /** Something was asked for by voice: its playback view comes up once that plays. */
    fun showVoicePlayback() {}

    /** The app is being asked to play something else: its player waits for that track. */
    fun awaitVoiceTrack() {}
}

/**
 * The car screens there are and which of them the user sees. All of them live in this process,
 * and everything here happens on the main thread.
 */
object CarScreens : Application.ActivityLifecycleCallbacks {

    class Entry(val screen: CarScreen, val activity: Activity) {
        var started = false
        var stoppedAt = 0L
        var resumedAt = 0L

        /**
         * On show, or out of sight only since [since] ([SystemClock.elapsedRealtime]), which is
         * when the assistant that asks came up over it. 0: nothing came up over anything.
         */
        fun seen(since: Long) = !activity.isFinishing && !activity.isDestroyed &&
            (started || since > 0 && stoppedAt >= since - SLACK_MS)
    }

    private const val SLACK_MS = 500L

    private val entries = ArrayList<Entry>()

    /** What is to happen to a screen as soon as one that fits is on show. */
    private class Waiting(val since: Long, val action: (Entry) -> Boolean)

    private val waiting = ArrayList<Waiting>()
    private const val WAITING_MS = 60_000L

    fun seen(since: Long): List<Entry> = entries.filter { it.screen.shownApp != null && it.seen(since) }

    /**
     * Runs [action] on the screens on show until it answers true for one, now or, within a
     * minute, as they come back.
     */
    fun whenShown(action: (Entry) -> Boolean) {
        if (entries.filter { it.started }.sortedByDescending { it.resumedAt }.any(action)) return
        waiting.add(Waiting(SystemClock.elapsedRealtime(), action))
    }

    /** A new command: what an earlier one still waits for is over. */
    fun dropWaiting() = waiting.clear()

    private fun entry(activity: Activity) = entries.firstOrNull { it.activity === activity }

    override fun onActivityCreated(activity: Activity, state: Bundle?) {
        if (activity is CarScreen) entries.add(Entry(activity, activity))
    }

    override fun onActivityStarted(activity: Activity) {
        val entry = entry(activity) ?: return
        entry.started = true
        if (waiting.isEmpty()) return
        // After the screen's own onStart has run to its end.
        activity.window.decorView.post {
            if (!entry.started) return@post
            val now = SystemClock.elapsedRealtime()
            waiting.removeAll { now - it.since > WAITING_MS }
            // An action may add another one.
            for (w in waiting.toList()) if (w in waiting && w.action(entry)) waiting.remove(w)
        }
    }

    override fun onActivityResumed(activity: Activity) {
        entry(activity)?.resumedAt = SystemClock.elapsedRealtime()
    }

    override fun onActivityStopped(activity: Activity) {
        val entry = entry(activity) ?: return
        entry.started = false
        entry.stoppedAt = SystemClock.elapsedRealtime()
    }

    override fun onActivityDestroyed(activity: Activity) {
        entries.removeAll { it.activity === activity }
    }

    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
}
