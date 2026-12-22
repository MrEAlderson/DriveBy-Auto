package de.marcely.testauto.assistant

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.app.PendingIntent
import android.content.Intent
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.assistant.actions.PhoneActions
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.FileOutputStream
import java.io.IOException

/**
 * The microphone the Google app listens through, as Android Auto's `GhMicrophoneContentProvider`
 * gives it: opening `/mic` returns a pipe of 16 kHz mono 16 bit samples, until either end closes.
 */
class AssistantMicProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri) = "audio/l16"

    /**
     * :aahook asks from inside the Google app whether a session of ours is under way: only then does
     * it stand in for Android Auto where the real one is installed too.
     */
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (!fromGoogleApp()) return null
        return when (method) {
            "session" -> Bundle().apply { putBoolean("running", sessionRunning) }
            // What the module puts in what it tells our assistant screen: only the Google app knows it.
            "token" -> Bundle().apply { putString("token", TOKEN) }
            // The players Gemini may control ("next song"), where the Google app can't list them itself.
            "media" -> {
                val ctx = context ?: return null
                if (!sessionRunning) return null
                val sessions = runCatching {
                    ctx.getSystemService(android.media.session.MediaSessionManager::class.java)
                        .getActiveSessions(android.content.ComponentName(ctx, de.marcely.testauto.SessionAccessService::class.java))
                        .map { it.sessionToken }
                }.getOrNull() ?: return null
                Bundle().apply { putParcelableArrayList("sessions", ArrayList(sessions)) }
            }
            // "Hey Google": the Google app may open our assistant instead of its own, with this.
            "hotword" -> Bundle().apply {
                val ctx = context ?: return null
                if (!CarRail.Settings.hotwordCarStyle(ctx) || sessionRunning) return@apply
                val start = Intent(ctx, AssistantActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putParcelable("start", PendingIntent.getActivity(ctx, HOTWORD_REQUEST, start,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    // On the real screen, not on a car app's virtual display (AssistantController).
                    android.app.ActivityOptions.makeBasic().setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY).toBundle()))
            }
            // The phone's timers and alarms, as Google Clock's would be (:aahook's ClockHooks), so
            // Gemini can stop or snooze them: during our session, when they go to the phone.
            "clock" -> {
                val ctx = context ?: return null
                if (!sessionRunning || PhoneActions.target(ctx) != PhoneActions.Target.PHONE) return null
                val items = de.marcely.testauto.assistant.actions.NotifSyncBridge.clock(ctx)
                Bundle().apply {
                    putByteArray("timers", de.marcely.testauto.assistant.actions.ClockContext.timers(items))
                    putByteArray("alarms", de.marcely.testauto.assistant.actions.ClockContext.alarms(items))
                }
            }
            // The navigation under way, as Google Maps would tell it (:aahook's MapStateHook). Blocks.
            "map_state" -> {
                val ctx = context ?: return null
                if (!sessionRunning) return null
                Bundle().apply { putByteArray("state", MapState.now(ctx)) }
            }
            // The languages the driver speaks, where chosen in our settings (:aahook's SpokenLanguages).
            "languages" -> Bundle().apply {
                putStringArrayList("languages", ArrayList(CarRail.Settings.voiceLanguages(context ?: return null)))
            }
            // How a text message of the assistant goes out (:aahook's PhoneActionHooks): during our session only.
            "sms_route" -> Bundle().apply {
                val ctx = context ?: return null
                putString("route", if (sessionRunning) PhoneActions.smsRoute(ctx) else "local")
            }
            // The message itself, to go out through the connected phone. Blocks the module's own thread.
            "sms" -> {
                val ctx = context ?: return null
                if (!sessionRunning) return null
                val to = extras?.getString("to") ?: return null
                val text = extras.getString("text") ?: return null
                Bundle().apply { putString("result", PhoneActions.sendSms(ctx, to, text).name) }
            }
            else -> null
        }
    }

    /** The copy of the Google app the assistant runs in, and none other. */
    private fun fromGoogleApp(): Boolean {
        val caller = callingPackage ?: return false
        return GoogleApps.isGoogleApp(caller) && caller == GoogleApps.chosen(context ?: return false)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val context = context ?: return null
        // A microphone for the Google app's assistant only, not for whoever asks.
        if (!fromGoogleApp()) throw SecurityException("not for $callingPackage")
        // Only while our assistant listens, never behind the user's back.
        val session = owner ?: throw SecurityException("no session")
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "no microphone permission")
            return null
        }
        testSpeech(context)?.let { return it }
        val pipe = ParcelFileDescriptor.createPipe()
        val sink = FileOutputStream(pipe[1].fileDescriptor)
        Thread({
            val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) * 4, 8192)
            @Suppress("MissingPermission")
            val record = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
            } catch (e: Exception) {
                Log.w(TAG, "no microphone", e)
                runCatching { pipe[1].close() }
                return@Thread
            }
            val recording = Recording(session, record)
            try {
                // Over already, it is not begun.
                if (!recording.begin()) return@Thread
                Log.i(TAG, "recording")
                val buffer = ByteArray(1024)
                // Not past its session, also where the Google app keeps its end open.
                while (owner === session) {
                    val n = record.read(buffer, 0, buffer.size)
                    if (n <= 0) break
                    sink.write(buffer, 0, n)
                }
            } catch (_: IOException) {
                // the reader is done
            } catch (e: Exception) {
                // The microphone failed (taken, or gone): the assistant hears the end of it.
                Log.w(TAG, "recording failed", e)
            } finally {
                recording.release()
                runCatching { sink.close() }
                runCatching { pipe[1].close() }
            }
        }, "assistant-mic").start()
        return pipe[0]
    }

    /**
     * For trying the assistant without speaking: in a debug build, `files/assistant-test.pcm`
     * (16 kHz mono 16 bit) is heard once in place of the microphone.
     */
    private fun testSpeech(context: android.content.Context): ParcelFileDescriptor? {
        if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return null
        val file = java.io.File(context.filesDir, "assistant-test.pcm").takeIf { it.isFile } ?: return null
        val speech = file.readBytes()
        file.delete()
        val pipe = ParcelFileDescriptor.createPipe()
        Thread({
            runCatching {
                FileOutputStream(pipe[1].fileDescriptor).use { sink ->
                    // In pieces and at the pace of speech, then silence, as a microphone would.
                    val piece = 3200
                    val silent = ByteArray(piece)
                    var at = 0
                    while (at < speech.size + 40 * piece) {
                        if (at < speech.size) sink.write(speech, at, minOf(piece, speech.size - at))
                        else sink.write(silent)
                        at += piece
                        Thread.sleep(100)
                    }
                }
            }
            runCatching { pipe[1].close() }
        }, "assistant-test-speech").start()
        return pipe[0]
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        private const val HOTWORD_REQUEST = 7
        /** Made anew in each run of this app ([call] "token"). */
        val TOKEN: String = java.util.UUID.randomUUID().toString()
        private const val TAG = "AssistantMic"
        private const val RATE = 16000
        const val AUTHORITY = "de.marcely.testauto.assistant.mic"
        val URI: Uri = Uri.parse("content://$AUTHORITY/mic")

        /**
         * The session under way, null while there is none. Each has its own: a screen that closes
         * late must not end the session of the next one.
         */
        @Volatile private var owner: Any? = null
        private val recordings = HashSet<Recording>()

        val sessionRunning: Boolean get() = owner != null

        /** [AssistantActivity] is the assistant on show from now on, known by [session]. */
        fun begin(session: Any) {
            owner = session
            // One left over from the session before has nobody listening any more.
            stopRecordings { it !== session }
        }

        /** The end of [session]; nothing if another one has taken over. */
        fun end(session: Any) {
            if (owner === session) owner = null
            stopRecordings { it === session }
        }

        private fun stopRecordings(of: (Any) -> Boolean) =
            synchronized(recordings) { recordings.filter { of(it.session) } }.forEach { it.stop() }
    }

    /** A recorder in use. Released by the thread that reads it, and never stopped after that. */
    private class Recording(val session: Any, private val record: AudioRecord) {
        private var released = false

        /** False if the session has ended meanwhile. */
        @Synchronized fun begin(): Boolean {
            synchronized(recordings) { recordings.add(this) }
            if (owner !== session) return false
            record.startRecording()
            return true
        }

        /** Stops listening at once, also where the writing is stuck on an app that doesn't read. */
        @Synchronized fun stop() {
            if (!released) runCatching { record.stop() }
        }

        @Synchronized fun release() {
            synchronized(recordings) { recordings.remove(this) }
            stop()
            released = true
            record.release()
        }
    }
}
