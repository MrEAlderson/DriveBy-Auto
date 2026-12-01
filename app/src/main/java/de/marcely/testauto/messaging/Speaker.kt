package de.marcely.testauto.messaging

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log

/**
 * Reads texts aloud, one at a time, asking whatever else plays to turn down meanwhile. Use it on
 * the main thread, which is also where it calls back.
 */
class Speaker(
    private val context: Context,
    /** Speaking didn't work: no engine, or it refused. */
    private val onUnavailable: () -> Unit,
) {
    private class Speech(val id: String, val text: String, val onSpoken: () -> Unit)

    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        // A call, say, takes over: that ends the reading.
        .setOnAudioFocusChangeListener({ change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop()
        }, main)
        .build()

    private var engine: TextToSpeech? = null
    private var ready = false
    /** What is being spoken, or waits for the engine. */
    private var current: Speech? = null
    private var count = 0

    /** Speaks [text] in place of whatever was being spoken. [onSpoken] runs once it has been heard to the end. */
    fun speak(text: String, onSpoken: () -> Unit) {
        val speech = Speech("car-msg-${++count}", text, onSpoken)
        current = speech
        when {
            engine == null -> create()
            ready -> start(speech)
        }
    }

    fun stop() {
        current = null
        engine?.stop()
        audio.abandonAudioFocusRequest(focus)
    }

    fun shutdown() {
        stop()
        discardEngine()
    }

    private fun create() {
        var created: TextToSpeech? = null
        created = TextToSpeech(context) { status ->
            // Posted: without any engine this is called before the constructor has returned.
            main.post { if (created != null && engine === created) onInit(status) }
        }
        engine = created
    }

    private fun onInit(status: Int) {
        val tts = engine ?: return
        if (status != TextToSpeech.SUCCESS) {
            fail()
            return
        }
        ready = true
        tts.setAudioAttributes(attributes)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) = ended(utteranceId, heard = true)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = ended(utteranceId, heard = false)

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = ended(utteranceId, heard = false)
        })
        current?.let(::start)
    }

    private fun start(speech: Speech) {
        // Refused during a call, for one: nothing is read over it.
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            current = null
            return
        }
        if (engine?.speak(speech.text, TextToSpeech.QUEUE_FLUSH, null, speech.id) != TextToSpeech.SUCCESS) fail()
    }

    private fun ended(utteranceId: String?, heard: Boolean) {
        main.post {
            val speech = current?.takeIf { it.id == utteranceId } ?: return@post
            current = null
            audio.abandonAudioFocusRequest(focus)
            if (heard) speech.onSpoken()
        }
    }

    /** The engine is let go, so that the next try starts afresh. */
    private fun fail() {
        Log.w("Speaker", "text-to-speech doesn't work")
        current = null
        audio.abandonAudioFocusRequest(focus)
        discardEngine()
        onUnavailable()
    }

    private fun discardEngine() {
        engine?.shutdown()
        engine = null
        ready = false
    }
}
