package de.marcely.testauto.voice

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import android.widget.Toast
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.media.MediaConnection
import de.marcely.testauto.R

/**
 * Asks a media app to play something, over a connection of its own: the screen that shows the
 * app may still be hidden, or not there yet. Main thread.
 */
object VoicePlayer {
    private const val TAG = "VoicePlayer"
    /** Longer than a cold start takes, with its retries. */
    private const val GIVE_UP_MS = 40_000L
    /** The app stays bound for a while, until its own playback keeps it running. */
    private const val LINGER_MS = 20_000L

    private val main = Handler(Looper.getMainLooper())
    private var current: Request? = null

    /** [app] is a media library ([MediaApp.classicMedia]). */
    fun play(context: Context, app: MediaApp, command: VoiceCommand.Play) {
        current?.end()
        current = Request(context.applicationContext, app, command).also { it.start() }
    }

    private class Request(val ctx: Context, val app: MediaApp, val command: VoiceCommand.Play) : MediaConnection.Listener {
        private val connection = MediaConnection(ctx, app, this)
        private var sent = false
        private val end = Runnable { end() }
        private val giveUp = Runnable {
            Log.w(TAG, "${app.packageName} could not be reached")
            Toast.makeText(ctx, ctx.getString(R.string.voice_commands_failed, app.label), Toast.LENGTH_LONG).show()
            end()
        }

        fun start() {
            main.postDelayed(giveUp, GIVE_UP_MS)
            connection.start()
        }

        fun end() {
            main.removeCallbacks(end)
            main.removeCallbacks(giveUp)
            connection.stop()
            if (current === this) current = null
        }

        private fun send() {
            val controls = connection.controller?.transportControls ?: return
            if (sent) return
            sent = true
            val extras = Bundle()
            for ((key, value) in command.extras) extras.putString(key, value)
            Log.i(TAG, "asking ${app.packageName} to play")
            controls.playFromSearch(command.query, extras)
            CarScreens.seen(0).filter { it.screen.shownApp?.packageName == app.packageName }
                .forEach { it.screen.awaitVoiceTrack() }
            main.removeCallbacks(giveUp)
            main.postDelayed(end, LINGER_MS)
        }

        // Not from within the connection's own callback.
        override fun onBrowseConnected(rootId: String, rootExtras: Bundle?) { main.post { if (current === this) send() } }

        /** Refused as a browser: the app's running session may still be there to ask. */
        override fun onBrowseUnavailable() { main.post { if (current === this) send() } }

        override fun onControllerChanged(controller: MediaControllerCompat?) {}
        override fun onPlaybackState(state: PlaybackStateCompat?) {}
        override fun onMetadata(metadata: MediaMetadataCompat?) {}
        override fun onExtras(extras: Bundle?) {}
    }
}
