@file:SuppressLint("RestrictedApi")

package de.marcely.testauto.carapp

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.car.app.media.CarAudioCallbackDelegate
import androidx.car.app.media.CarAudioRecord
import androidx.car.app.media.OpenMicrophoneRequest
import androidx.car.app.media.OpenMicrophoneResponse
import androidx.car.app.serialization.Bundleable
import java.io.IOException
import java.io.OutputStream
import kotlin.concurrent.thread

/**
 * The car's microphone, which is the phone's: what a car app's CarAudioRecord reads from. The app
 * gets one end of a pipe, which is fed 16 kHz mono 16-bit PCM until it stops, or the host does.
 *
 * It only records while [allowed], which the host makes the car screen's being in front, and says
 * through [onChange] when it starts and stops, so that the screen can show that it is listening.
 * May be called from any thread.
 */
internal class CarMicrophone(
    private val onChange: () -> Unit,
    /** The app asked, but this app may not record yet. */
    private val onNoPermission: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var current: Session? = null

    var allowed = false
        @Synchronized set(value) {
            field = value
            if (!value) stop()
        }

    val isRecording: Boolean
        @Synchronized get() = current != null

    /**
     * Answers the app's request ([request], an [OpenMicrophoneRequest]). Null where there is no
     * microphone for it: the library then hands the app a recording that is over at once.
     */
    @Synchronized
    fun open(context: Context, request: Bundleable?): Bundleable? {
        if (!allowed) return null
        val app = try {
            (request?.get() as? OpenMicrophoneRequest)?.carAudioCallbackDelegate
        } catch (e: Exception) {
            Log.w(TAG, "unreadable request", e)
            null
        } ?: return null
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onNoPermission()
            return null
        }
        stop()
        // Asked on the app's binder call; the recording is ours.
        val identity = Binder.clearCallingIdentity()
        try {
            return start(app)
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    /** Ends the recording from this side, and tells the app. */
    @Synchronized
    fun stop() {
        current?.end(tellApp = true)
    }

    // The caller has checked the permission.
    @SuppressLint("MissingPermission")
    private fun start(app: CarAudioCallbackDelegate): Bundleable? {
        var record: AudioRecord? = null
        var pipe: Array<ParcelFileDescriptor>? = null
        return try {
            val rate = CarAudioRecord.AUDIO_CONTENT_SAMPLING_RATE
            val format = AudioFormat.ENCODING_PCM_16BIT
            val least = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, format)
            val opened = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                AudioFormat.CHANNEL_IN_MONO, format, maxOf(least * 4, BUFFER_BYTES))
            record = opened
            opened.startRecording()
            check(opened.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "the microphone did not start" }
            val ends = ParcelFileDescriptor.createPipe()
            pipe = ends
            val session = Session(opened, app)
            val response = OpenMicrophoneResponse.Builder { synchronized(this) { session.end(tellApp = false) } }
                .setCarMicrophoneDescriptor(ends[0])
                .build()
            val answer = Bundleable.create(response)
            current = session
            session.feed(ParcelFileDescriptor.AutoCloseOutputStream(ends[1]))
            // The app's copy is made when the answer is sent, right after this returns. Ours must
            // go then: while it is open, writing doesn't fail once the app has closed its own.
            main.postDelayed({ closeQuietly(ends[0]) }, HAND_OVER_MS)
            main.postDelayed(session.limit, MAX_RECORDING_MS)
            onChange()
            answer
        } catch (e: Exception) {
            Log.w(TAG, "can't record", e)
            current?.end(tellApp = false)
            record?.release()
            pipe?.forEach(::closeQuietly)
            null
        }
    }

    private inner class Session(private val record: AudioRecord, private val app: CarAudioCallbackDelegate) {
        private var ended = false

        /** An app that never stops must not keep the microphone. */
        val limit = Runnable { synchronized(this@CarMicrophone) { end(tellApp = true) } }

        /** With the microphone's lock held. */
        fun end(tellApp: Boolean) {
            if (ended) return
            ended = true
            if (current === this) current = null
            main.removeCallbacks(limit)
            // Stops listening at once, also where the writing is stuck on an app that doesn't read.
            try { record.stop() } catch (e: IllegalStateException) { Log.w(TAG, "stop", e) }
            // Off this thread and outside the lock: the app may itself be waiting for us.
            if (tellApp) thread(name = "car-mic-stop") {
                try { app.onStopRecording() } catch (e: Exception) { Log.w(TAG, "can't tell the app", e) }
            }
            onChange()
        }

        fun feed(out: OutputStream) {
            thread(name = "car-mic") {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
                val chunk = ByteArray(CarAudioRecord.AUDIO_CONTENT_BUFFER_SIZE)
                try {
                    while (true) {
                        val read = record.read(chunk, 0, chunk.size)
                        if (read <= 0) break
                        out.write(chunk, 0, read)
                    }
                } catch (_: IOException) {
                    // The app closed its end.
                } finally {
                    // Waits for a stop under way, so that the recorder isn't released under it.
                    synchronized(this@CarMicrophone) { end(tellApp = true) }
                    record.release()
                    try { out.close() } catch (_: IOException) {}
                }
            }
        }
    }

    private fun closeQuietly(end: ParcelFileDescriptor) {
        try { end.close() } catch (_: IOException) {}
    }

    private companion object {
        const val TAG = "CarMicrophone"
        // A second: a host that reads late would otherwise make the recorder drop audio.
        const val BUFFER_BYTES = 32768
        const val HAND_OVER_MS = 2000L
        const val MAX_RECORDING_MS = 60_000L
    }
}
