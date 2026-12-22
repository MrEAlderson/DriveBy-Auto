package de.marcely.testauto.media

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import de.marcely.testauto.SessionAccessService
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.apps.SwitcherLists
import de.marcely.testauto.session.CarSession
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.voice.CarScreen
import de.marcely.testauto.voice.CarScreens
import de.marcely.testauto.voice.VoiceRedirect

/**
 * Changes the universal app to the media app that starts playing, whoever started it: the
 * assistant, the app itself, or another device controlling it. Only a start counts. What plays
 * on is left alone, so that the user can look at another app meanwhile. Only a window showing a
 * media app follows, and only to an app its switcher offers: no map gives way to music.
 *
 * Runs while the system has [SessionAccessService] connected. Main thread.
 */
object PlaybackFollower : Application.ActivityLifecycleCallbacks {
    private const val TAG = "PlaybackFollower"
    /** Some apps stop for a moment between two tracks: playing on after that is no new start. */
    private const val TRACK_GAP_MS = 3_000L

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private val sessions = HashMap<MediaSession.Token, Session>()

    /** The app that started playing last, and when it stopped. */
    private var lastStarted: String? = null
    private var stoppedAt = 0L

    /** The app to change to, until a window is on show to be changed. */
    private var wanted: MediaApp? = null

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { update(it.orEmpty(), false) }

    /** [playing]: as last seen. */
    private class Session(val controller: MediaController, var playing: Boolean) : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = check(this)
        // Playback moved here from another device, or away to one.
        override fun onAudioInfoChanged(info: MediaController.PlaybackInfo) = check(this)
    }

    fun start(context: Context) {
        stop()
        val ctx = context.applicationContext
        app = ctx
        val access = ComponentName(ctx, SessionAccessService::class.java)
        try {
            val manager = ctx.getSystemService(MediaSessionManager::class.java)
            manager.addOnActiveSessionsChangedListener(sessionsListener, access, main)
            // What plays already did not start now.
            update(manager.getActiveSessions(access), true)
        } catch (e: SecurityException) {
            Log.w(TAG, "no access to the media sessions", e)
        }
    }

    fun stop() {
        app?.getSystemService(MediaSessionManager::class.java)?.removeOnActiveSessionsChangedListener(sessionsListener)
        sessions.values.forEach { it.controller.unregisterCallback(it) }
        sessions.clear()
        wanted = null
        app = null
    }

    private fun update(active: List<MediaController>, already: Boolean) {
        if (app == null) return
        val tokens = active.mapTo(HashSet()) { it.sessionToken }
        for (token in sessions.keys.filter { it !in tokens }) {
            val gone = sessions.remove(token) ?: continue
            gone.controller.unregisterCallback(gone)
            if (gone.playing) stopped(gone)
        }
        for (controller in active) {
            if (controller.sessionToken in sessions) continue
            val session = Session(controller, already && isPlaying(controller, false))
            sessions[controller.sessionToken] = session
            controller.registerCallback(session, main)
            check(session)
        }
    }

    /** Playing on this device; between states that say neither, as it was [before]. */
    private fun isPlaying(controller: MediaController, before: Boolean): Boolean {
        // Shown here but heard elsewhere (Spotify Connect, casting).
        if (controller.playbackInfo?.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) return false
        return when (controller.playbackState?.state) {
            PlaybackState.STATE_PLAYING -> true
            null, PlaybackState.STATE_NONE, PlaybackState.STATE_STOPPED, PlaybackState.STATE_PAUSED,
            PlaybackState.STATE_ERROR -> false
            else -> before // buffering, skipping, winding
        }
    }

    private fun check(session: Session) {
        val playing = isPlaying(session.controller, session.playing)
        if (playing == session.playing) return
        session.playing = playing
        if (playing) started(session.controller.packageName) else stopped(session)
    }

    private fun stopped(session: Session) {
        if (session.controller.packageName == lastStarted) stoppedAt = SystemClock.elapsedRealtime()
    }

    private fun started(pkg: String) {
        val ctx = app ?: return
        val goesOn = pkg == lastStarted && SystemClock.elapsedRealtime() - stoppedAt < TRACK_GAP_MS
        lastStarted = pkg
        if (goesOn || !CarRail.Settings.followPlayback(ctx)) return
        wanted = null
        Thread({
            // It goes through every installed app. None: nothing with a car screen (a video, say).
            val target = try {
                MediaApp.discover(ctx).firstOrNull { it.packageName == pkg && VoiceRedirect.isMedia(it) }
            } catch (e: Exception) {
                Log.w(TAG, "can't look for $pkg", e)
                null
            } ?: return@Thread
            main.post {
                // Another one may have started meanwhile.
                if (lastStarted != pkg) return@post
                wanted = target
                follow()
            }
        }, "playback-follower").start()
    }

    private fun follow() {
        val ctx = app ?: return
        val target = wanted ?: return
        if (sessions.values.none { it.playing && it.controller.packageName == target.packageName }) {
            wanted = null
            return
        }
        val screens = CarScreens.seen(0)
        if (screens.any { it.screen.shownApp?.packageName == target.packageName }) {
            wanted = null
            return
        }
        val universal = screens.filter { CarSession.entryOf(it.activity.intent) == CarSession.UNIVERSAL }
        // None on show: the next one that comes up follows.
        if (universal.isEmpty()) return
        wanted = null
        val lists = SwitcherLists.inUse(ctx)
        val window = universal.filter { entry ->
            val shown = entry.screen.shownApp!!
            entry.screen.offersSwitcher && VoiceRedirect.isMedia(shown) && VoiceRedirect.offers(lists, shown, target)
        }.maxByOrNull { it.resumedAt } ?: return
        Log.i(TAG, "${target.packageName} plays: shown in place of ${window.screen.shownApp?.packageName}")
        window.screen.switchTo(target)
    }

    override fun onActivityStarted(activity: Activity) {
        // After the screen's own onStart has run to its end.
        if (wanted != null && activity is CarScreen) activity.window.decorView.post { follow() }
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
