package de.marcely.testauto.voice.dictation

import android.animation.ArgbEvaluator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import java.util.Locale
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlin.math.max
import kotlin.math.min
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import de.marcely.testauto.R
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.ui.CarSearch

/**
 * Dictation in Android Auto's style: the phone's speech recognizer without its own screen, and
 * the car screen's own: the rail goes black with a way out on top, a glow at the edge of the
 * app area follows the voice, and what is understood so far shows at the bottom. A tap anywhere
 * stops listening and takes what was said; the cross on top drops it.
 *
 * One per activity. [start] says false where this can't be done (no recognizer on the phone);
 * the caller then falls back to the recognizer's own screen.
 */
class VoiceInput(
    private val activity: ComponentActivity,
    /** The app under the screen sinks a little while listening; not where Android Auto leaves it as it is. */
    private val dimsApp: Boolean = true,
) : DefaultLifecycleObserver {

    private class Request(
        val onResult: (String) -> Unit,
        /** Once, at the end, whatever came of it. True if it went wrong, not merely unheard. */
        val onEnd: (failed: Boolean) -> Unit,
        /** Dictation of a message, not a search: the recognizer is told, for it hears them differently. */
        val freeForm: Boolean,
    )

    private var recognizer: SpeechRecognizer? = null
    private var overlay: Overlay? = null
    private var current: Request? = null
    private var awaitingPermission: Request? = null

    private val permission = activity.activityResultRegistry.register(
        "voice_input_permission_${keys.getAndIncrement()}", ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val request = awaitingPermission ?: return@register
        awaitingPermission = null
        if (granted) begin(request) else request.onEnd(true)
    }

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = cancel()
    }

    init {
        activity.lifecycle.addObserver(this)
        activity.onBackPressedDispatcher.addCallback(activity, back)
    }

    override fun onCreate(owner: LifecycleOwner) {
        // The language model only where there are languages to tell apart: loaded ahead then, so
        // that the first listening doesn't wait for it (one for the whole app: every car screen
        // runs in this process); not kept otherwise.
        if (severalLanguages(languages())) {
            LanguageId.warm(activity)
            VoiceActivity.warm(activity)
        } else {
            LanguageId.release()
        }
        // The start/end sounds are read from another app's resources: not on the first listening's
        // way, and not on the main thread.
        val sounds = earcons
        Thread({ sounds.preload() }, "VoiceInput-earcons").start()
    }

    val isListening: Boolean get() = current != null

    /**
     * Names the recognizer should expect (artists, contacts, places ...): it then prefers them
     * where they sound like something else. Android 13 and up; read at each [start].
     */
    @Volatile var biasing: List<String> = emptyList()

    /**
     * The other readings of the last result, surest first (the first is what [start]'s onResult got),
     * for matching against what the app knows. Empty where there is only the one, or the result
     * was put together from several parts. Valid inside onResult.
     */
    var lastAlternatives: List<String> = emptyList()
        private set

    /** The language the last result was understood in. */
    var lastLanguage: String? = null
        private set
    /** How long the last result took once speech was over, in ms; -1 if not known. */
    var lastWaitMs = -1L
        private set
    /** When (uptime) speech was over; 0 while it isn't. */
    private var speechEndedAt = 0L

    val isAvailable: Boolean get() = CarRail.Settings.voiceStyle(activity) && SpeechRecognizer.isRecognitionAvailable(activity)

    /**
     * Starts listening. False if that can't be done here; nothing was shown then, and [onEnd]
     * won't be called.
     */
    fun start(
        onResult: (String) -> Unit,
        onEnd: (failed: Boolean) -> Unit,
        freeForm: Boolean = false,
    ): Boolean {
        if (current != null || awaitingPermission != null) return true
        // A second request right behind the end of a first is the same tap, heard twice.
        if (SystemClock.uptimeMillis() - endedAt < AGAIN_MS) return true
        // Another VoiceInput of this process (several screens have one) already listening.
        if (active != null && active !== this) return true
        if (!isAvailable) return false
        val request = Request(onResult, onEnd, freeForm)
        if (ContextCompat.checkSelfPermission(activity, android.Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            begin(request)
        } else {
            awaitingPermission = request
            permission.launch(android.Manifest.permission.RECORD_AUDIO)
        }
        return true
    }

    /** Stops without a result. */
    fun cancel() = cancel(immediate = false)

    /** [immediate]: the screen goes at once, with no fade (the activity is leaving). */
    private fun cancel(immediate: Boolean) {
        val request = current ?: return
        current = null
        finish(null, immediate)
        request.onEnd(false)
    }

    private val ui = Handler(Looper.getMainLooper())
    // Made on first use: not before the activity has a context.
    private var made: Earcons? = null
    private val earcons: Earcons get() = made ?: Earcons(activity).also { made = it }
    // Not before the activity has a context: this is made while the activity is.
    private val audio by lazy { activity.getSystemService(AudioManager::class.java) }
    private var focus: AudioFocusRequest? = null
    /** A failing try is made once more (another way, if it was the network) before giving up. */
    private var endedAt = -AGAIN_MS
    private var retried = false
    private var offline = false
    /** A retry is waiting to start: the recognizer being given up speaks no more. */
    private var retryPending = false
    /** The listening is being ended by a tap: that has no sound. */
    private var stoppedByHand = false
    /** The last text shown while listening. */
    private var lastPartial: String? = null

    private val listen = Runnable { listen() }

    private fun begin(request: Request) {
        current = request
        active = this
        retried = false
        offline = false
        // One left from before (it should not be) must not stay under the new one.
        overlay?.dismiss(immediate = true)
        stoppedByHand = false
        lastPartial = null
        lastAlternatives = emptyList()
        speechEndedAt = 0L
        overlay = Overlay(
            activity, dimsApp,
            onStop = {
                // Stopped by hand: what was said is taken, but with no sound.
                stoppedByHand = true
                if (multi) {
                    stopLive()
                } else {
                    recognizer?.stopListening()
                    current?.let(::watchSingle)
                }
            },
            onClose = ::cancel,
        )
            .also { it.show() }
        back.isEnabled = true
        // Media and navigation voices out of the way: in a car, the music is what the recognizer
        // would mostly hear.
        takeFocus()
        languages = languages()
        multi = severalLanguages(languages) && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU
        // One language now (the settings changed): the model isn't needed any more.
        if (!multi) LanguageId.release()
        android.util.Log.d("VoiceInput", "begin languages=$languages multi=$multi")
        if (multi) {
            // Here the recognizer doesn't open the microphone (the audio is ours), so it plays no
            // sound: ours. The microphone opens at once, so that nothing said right after the
            // sound is missed (opening it takes a moment); what it hears of the sound is dropped.
            discardUntil = SystemClock.uptimeMillis() + earcons.startMs() + SETTLE_MS + OUTPUT_LATENCY_MS
            earcons.play(Earcons.START)
            ui.post(listen)
        } else {
            // No start sound of our own: the recognizer plays its own (the very same one) as it
            // opens the microphone, and two of them in a row were heard as a stutter.
            ui.post(listen)
        }
    }

    private fun listen() {
        retryPending = false
        val request = current ?: return
        if (multi) {
            if (startMulti(request)) return
            // No microphone of our own to be had: the first language alone, as with one.
            multi = false
        }
        recognizer?.let {
            it.setRecognitionListener(null)
            it.destroy()
        }
        recognizer = null
        val speech = try {
            SpeechRecognizer.createSpeechRecognizer(activity)
        } catch (_: RuntimeException) {
            null
        }
        if (speech == null) {
            fail(request)
            return
        }
        recognizer = speech
        speech.setRecognitionListener(listener)
        try {
            speech.startListening(intent(request, languages.first(), null, partial = true))
        } catch (_: RuntimeException) {
            fail(request)
        }
    }

    /** The languages chosen in the settings (the first is listened for live), else the phone's. */
    private fun languages(): List<String> {
        val chosen = CarRail.Settings.voiceLanguages(activity)
        val tags = chosen.ifEmpty {
            android.os.LocaleList.getDefault().let { list -> (0 until list.size()).map { list[it].toLanguageTag() } } + "en-US"
        }
        return tags.distinct().ifEmpty { listOf(Locale.getDefault().toLanguageTag()) }
    }

    /**
     * More than one language among [tags], not merely variants of one (English of the UK and of
     * the US): only then is there a language to tell, and the microphone ours. With one, Google
     * listens on its own, in the first.
     */
    private fun severalLanguages(tags: List<String>) =
        tags.map { Locale.forLanguageTag(it).language }.distinct().size > 1

    private fun intent(request: Request, language: String, source: ParcelFileDescriptor?, partial: Boolean) =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                if (request.freeForm) RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                else RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, partial)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, MAX_RESULTS)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, offline)
            // No silence lengths: given (as the Int they must be), Speech Services listens in its
            // continuous mode, which ends with an empty final result.
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, activity.packageName)
            .apply {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    // What was said is not to be starred out (messages), and a message gets its
                    // punctuation; a search has no use for the formatting.
                    putExtra(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS, false)
                    putExtra(RecognizerIntent.EXTRA_HIDE_PARTIAL_TRAILING_PUNCTUATION, true)
                    if (request.freeForm) {
                        putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
                    }
                    val names = biasing.filter { it.isNotBlank() }.distinct().take(MAX_BIASING)
                    if (names.isNotEmpty()) putExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(names))
                }
                if (source != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, source)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, CAPTURE_RATE)
                    // With an audio source of its own, the recognizer hands over what it heard in
                    // segments (onSegmentResults) and ends when the audio does
                    // (onEndOfSegmentedSession); its final result stays empty.
                    putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                }
            }

    // ------------------------------------------------------------ several languages

    /*
     * Speech Services can't listen for several languages at once on this Android: its
     * multi-language mode hands an app no final result, language detection needs Android 14 and
     * Android System Intelligence, and it runs one listening at a time. So with several languages
     * the microphone is ours. Google listens live in the language most likely spoken (the one
     * heard last time), so that the text shows at once, while a language model on the phone ([LanguageId])
     * tells from the first moments of the voice which language it really is. Is it another,
     * Google starts over in that one: it is given what was said so far, faster than it was
     * spoken so that it catches up, and listens on live.
     */

    private var languages: List<String> = emptyList()
    /** Several languages: the microphone is read here. */
    private var multi = false
    private var recorder: AudioRecord? = null
    @Volatile private var capturing = false
    /** Everything said so far, 16-bit PCM; only the capture thread writes, up to [size]. */
    private var audio16 = EMPTY_AUDIO
    @Volatile private var size = 0
    /** Where in [audio16] the voice began; -1 before. */
    @Volatile private var voiceStart = -1
    /** Until when (uptime) the microphone hears the start sound: dropped. */
    @Volatile private var discardUntil = 0L
    /** Google's end of the audio: what it was given so far, and the stream. */
    private class Feed(val out: java.io.OutputStream) {
        @Volatile var sent = 0
        @Volatile var closed = false
    }
    @Volatile private var feed: Feed? = null
    /** Our end of the pipe to Google's current listening: let go once Google has its own. */
    private var readEnd: ParcelFileDescriptor? = null
    /** The feeding thread sleeps on this until there is audio (or a stop) to see to. */
    private val feedLock = Object()
    /** Where in [audio16] the voice was last heard; -1 before. */
    @Volatile private var voiceEnd = -1
    /** How many times the language was looked at while speaking, and whether that settled it. */
    @Volatile private var earlyRuns = 0
    @Volatile private var earlyDecided = false
    /** The odds of the last look while speaking. */
    private var earlyOdds: Map<String, Float>? = null
    /** Restarts after an error that goes away by itself (busy, network), in one listening. */
    private var errorRetries = 0
    /** Another language was tried because Google doesn't have the one asked for. */
    private var languageSwapped = false
    /** Offline was given up again (the language isn't on the phone): once. */
    private var offlineDropped = false
    /** How sure Google was of [fallback]. */
    private var fallbackConfidence = -1f
    /** The other readings of the one and only result so far; see [lastAlternatives]. */
    private var alternatives: List<String> = emptyList()
    private var alternativeResults = 0
    /** Changes with every listening, so that what is left of an old one does nothing. */
    @Volatile private var generation = 0
    /** Changes with every recognizer started, so that a replaced one is not listened to. */
    private var session = 0
    private val passToken = Any()
    /** The language Google is listening in. */
    private var listeningIn = ""
    /**
     * The language model has had its last say, on all that was said (or there is nothing to say it on);
     * until then no result is taken.
     */
    private var identified = false
    @Volatile private var identifying = false
    /** The end of speech came while the language model was busy: once more after, on all of it. */
    private var finalWanted = false
    /** How much of the recording the language model last looked at; 0 before. */
    private var identifiedUpTo = 0
    /** A result that came before the language model had spoken: taken once it agrees. */
    private var pending: String? = null
    private var pendingReady = false
    private val segments = ArrayList<String>()
    private var partialText = ""
    /**
     * What earlier listenings of this one understood. Speech Services, given our audio, stops at
     * the first pause in it; while there is more to come it is started again from there, and what
     * each heard is put together.
     */
    private val parts = ArrayList<String>()
    /** How sure Google was of each of [parts]; -1 where it didn't say. */
    private val partConfidences = ArrayList<Float>()
    private var continuations = 0
    /** The language model's odds on all that was said, once speech is over. */
    private var finalOdds: Map<String, Float>? = null
    /** Google was started over in another language after speech: once at most. */
    private var switchedAtEnd = false
    /** What was understood before that, and in which language: taken if the other hears nothing. */
    private var fallback: Pair<String, String>? = null
    private var fallbackAlternatives: List<String> = emptyList()

    /** Google's text has stopped changing: that was all. */
    private val textEnd: Runnable = Runnable {
        // Google's text can lag behind the voice (a slow network, a recognizer being restarted
        // after a pause): while somebody is still speaking, that is not the end.
        val last = lastVoiceAt
        if (last > 0 && SystemClock.uptimeMillis() - last < VOICE_RECENT_MS) {
            ui.postDelayed(textEnd, VOICE_RECENT_MS)
        } else {
            stopLive()
        }
    }
    /** When (uptime) the voice was last heard while capturing; 0 before. */
    @Volatile private var lastVoiceAt = 0L

    private fun startMulti(request: Request): Boolean {
        if (!LanguageId.available(activity)) return false
        identified = false
        identifying = false
        parts.clear()
        partConfidences.clear()
        continuations = 0
        finalOdds = null
        switchedAtEnd = false
        fallback = null
        fallbackConfidence = -1f
        finalWanted = false
        identifiedUpTo = 0
        pending = null
        pendingReady = false
        // Starts with some silence (zeros, already in the fresh buffer): a recognizer given a word
        // that begins at the very first sample misses its onset ("Bremen" becomes "cremen").
        size = LEAD_PAD_BYTES
        synchronized(gapLock) { gaps.clear() }
        openGapStart = -1
        voiceStart = -1
        voiceEnd = -1
        earlyRuns = 0
        earlyDecided = false
        earlyOdds = null
        errorRetries = 0
        languageSwapped = false
        offlineDropped = false
        alternatives = emptyList()
        alternativeResults = 0
        speechEndedAt = 0L
        audio16 = ByteArray(captureBytes(request) + LEAD_PAD_BYTES)
        LanguageId.warm(activity)
        VoiceActivity.warm(activity)
        if (!startCapture()) return false
        val first = lastHeard(activity)?.takeIf { it in languages } ?: languages.first()
        if (!listenIn(request, first)) {
            stopCapture()
            return false
        }
        startFeeding()
        return true
    }

    /** Silences in the recording, long enough to be a pause between phrases: [start, end) in bytes. */
    private val gaps = ArrayList<IntArray>()
    private val gapLock = Any()
    /** Where the silence now going on began (it has no end yet); -1 while there is voice. */
    @Volatile private var openGapStart = -1

    /** Called by the capture thread when the voice is back after a silence. */
    private fun noteGap(start: Int, end: Int) {
        if (end - start < MIN_GAP_BYTES) return
        synchronized(gapLock) { gaps += intArrayOf(start, end) }
    }

    /**
     * Where Google, stopped at a pause, is started again from: the end of the silence it stopped
     * in (a little before it), the latest one that began before [from], what it had been given.
     * Neither a word is cut in two that way, nor one heard twice. Null where there was no such
     * silence in the recording; a fixed way back is taken then.
     */
    private fun resumePoint(from: Int): Int? {
        val open = openGapStart
        // Still silent: everything said is in what Google understood; the silence is all that is left.
        if (open in 0..from && size - open >= MIN_GAP_BYTES) return open and 1.inv()
        synchronized(gapLock) {
            val gap = gaps.lastOrNull { it[0] <= from } ?: return null
            return max(gap[0], gap[1] - VOICE_PAD_BYTES / 2) and 1.inv()
        }
    }

    private fun maxSpeechMs(request: Request) = if (request.freeForm) MAX_SPEECH_FREE_MS else MAX_SPEECH_MS
    private fun endpointMs(request: Request) = if (request.freeForm) ENDPOINT_FREE_MS else ENDPOINT_MS
    private fun textPauseMs(request: Request) = if (request.freeForm) TEXT_PAUSE_FREE_MS else TEXT_PAUSE_MS
    /** All that may be said, and some more for the start sound and the pause that ends it. */
    private fun captureBytes(request: Request) = ((maxSpeechMs(request) + 5000L) * CAPTURE_RATE * 2 / 1000).toInt()

    /**
     * Text put together from [pieces]. Languages that write without spaces (Japanese, Chinese,
     * Thai ...) are put together as they are.
     */
    private fun joinText(pieces: List<String>): String {
        val spaceless = Locale.forLanguageTag(listeningIn).language in SPACELESS
        val used = pieces.filter { it.isNotBlank() }
        if (spaceless) return used.joinToString("").trim()
        val joined = StringBuilder()
        for (piece in used) {
            val text = if (joined.isEmpty()) piece.trim() else withoutRepeat(joined.toString(), piece.trim())
            if (text.isBlank()) continue
            if (joined.isNotEmpty()) joined.append(' ')
            joined.append(text)
        }
        return joined.toString()
    }

    /**
     * [next] without its start where that repeats the end of [before]: a phrase Google was given
     * twice, at the seam of two listenings. Two words at least, or "very" "very good" would lose
     * one of them.
     */
    private fun withoutRepeat(before: String, next: String): String {
        val a = before.split(' ').filter { it.isNotEmpty() }
        val b = next.split(' ').filter { it.isNotEmpty() }
        fun norm(word: String) = word.lowercase().filter { it.isLetterOrDigit() }
        for (k in min(MAX_OVERLAP_WORDS, min(a.size, b.size)) downTo 2) {
            if ((0 until k).all { norm(a[a.size - k + it]) == norm(b[it]) }) return b.drop(k).joinToString(" ")
        }
        return next
    }

    /** The one reading's other alternatives are kept while there is only one result. */
    private fun noteAlternatives(bundle: Bundle?) {
        val list = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() } ?: return
        alternatives = if (alternativeResults == 0) list else emptyList()
        alternativeResults++
    }

    /**
     * Google (again) in [language], given what was said from byte [from] on (everything, for a
     * new language) and then the rest live. [keep]: what was understood before stays (Google
     * goes on after a pause); otherwise it is dropped (another language starts over).
     */
    private fun listenIn(
        request: Request, language: String, retry: Boolean = true, from: Int = 0, keep: Boolean = false,
        /** Google has just finished a listening of its own (at a pause): the same recognizer is used again. */
        reuse: Boolean = false,
    ): Boolean {
        val mine = ++session
        if (!keep) {
            parts.clear()
            partConfidences.clear()
            alternatives = emptyList()
            alternativeResults = 0
        }
        val startedAt = SystemClock.uptimeMillis()
        val old = recognizer
        recognizer = null
        // The pipe of the one before: with our end closed, a writer stuck on it fails instead.
        readEnd?.let(::closeQuietly)
        readEnd = null
        feed?.let { closeQuietly(it.out) }
        feed = null
        segments.clear()
        partialText = ""
        pending = null
        pendingReady = false
        listeningIn = language
        val speech = if (reuse && old != null) {
            old.setRecognitionListener(null)
            old
        } else {
            old?.let {
                it.setRecognitionListener(null)
                it.cancel()
                it.destroy()
            }
            try {
                SpeechRecognizer.createSpeechRecognizer(activity)
            } catch (_: RuntimeException) {
                return false
            }
        }
        val read: ParcelFileDescriptor
        val write: ParcelFileDescriptor
        try {
            val ends = ParcelFileDescriptor.createPipe()
            read = ends[0]
            write = ends[1]
        } catch (_: java.io.IOException) {
            // Out of file descriptors, most likely.
            speech.destroy()
            return false
        }
        speech.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            // A pause Google hears is not the end: it goes on (see ended); the end is ours to tell.
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {
                if (mine != session) return
                partialText = heard(partialResults).orEmpty()
                shown()
            }
            override fun onSegmentResults(segmentResults: Bundle) {
                if (mine != session) return
                best(segmentResults)?.first?.takeIf { it.isNotBlank() }?.let {
                    segments += it
                    noteAlternatives(segmentResults)
                }
                partialText = ""
                shown()
            }
            override fun onEndOfSegmentedSession() {
                if (mine == session) ended(request, null)
            }
            override fun onResults(results: Bundle?) {
                if (mine == session) ended(request, results)
            }
            override fun onError(error: Int) {
                if (mine != session) return
                android.util.Log.d("VoiceInput", "error $error in $language")
                // Right after a change of language, Speech Services reports the cancelling of the
                // one before as this one's error (SERVER_DISCONNECTED, 11): not what was said. Once
                // more, a moment later; it is given everything said again.
                val atStart = SystemClock.uptimeMillis() - startedAt < RESTART_WITHIN_MS &&
                    segments.isEmpty() && partialText.isBlank()
                if (retry && atStart) {
                    ui.postDelayed({
                        if (mine == session && current === request &&
                            !listenIn(request, language, retry = false, from = from, keep = true)
                        ) {
                            ended(request, null, error)
                        }
                    }, RESTART_AFTER_MS)
                    return
                }
                // Busy, or the network gone for a moment: not the end of what is being said.
                // What was understood is kept; on from where Google was given audio (a little
                // before, as what it was given but hadn't read is lost with it).
                val transient = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error in NETWORK_ERRORS
                if (transient && errorRetries < MAX_ERROR_RETRIES && current === request) {
                    errorRetries++
                    if (error in NETWORK_ERRORS) offline = true
                    val sofar = joinText(segments + partialText)
                    if (sofar.isNotBlank()) {
                        parts += sofar
                        partConfidences += -1f
                    }
                    segments.clear()
                    partialText = ""
                    val resume = max(0, (feed?.sent ?: from) - REWIND_BYTES)
                    ui.postDelayed({
                        if (mine == session && current === request &&
                            !listenIn(request, language, retry = false, from = resume, keep = true)
                        ) {
                            ended(request, null, error)
                        }
                    }, ERROR_RETRY_MS)
                    return
                }
                // Offline was asked for after the network failed, and this language isn't on the
                // phone: that is no reason to listen in another one. Online again, once.
                if (error == ERROR_LANGUAGE_UNAVAILABLE && offline && !offlineDropped) {
                    offlineDropped = true
                    offline = false
                    ui.post {
                        if (mine == session && current === request &&
                            !listenIn(request, language, retry = false, from = from, keep = true)
                        ) {
                            ended(request, null, error)
                        }
                    }
                    return
                }
                // Google doesn't have this language (or not now): another of the chosen, once.
                if ((error == ERROR_LANGUAGE_NOT_SUPPORTED || error == ERROR_LANGUAGE_UNAVAILABLE) && !languageSwapped) {
                    val other = languages.firstOrNull { it != language }
                    if (other != null) {
                        languageSwapped = true
                        ui.post {
                            if (mine == session && current === request && !listenIn(request, other)) {
                                ended(request, null, error)
                            }
                        }
                        return
                    }
                }
                ended(request, null, error)
            }
        })
        try {
            speech.startListening(intent(request, language, read, partial = true))
        } catch (_: RuntimeException) {
            speech.destroy()
            closeQuietly(read)
            closeQuietly(write)
            return false
        }
        recognizer = speech
        readEnd = read
        // Google has its own end of the pipe by then; ours must go, or writing doesn't fail once
        // Google has closed its own.
        ui.postDelayed({
            closeQuietly(read)
            if (readEnd === read) readEnd = null
        }, HAND_OVER_MS)
        feed = Feed(ParcelFileDescriptor.AutoCloseOutputStream(write)).also { it.sent = from }
        synchronized(feedLock) { feedLock.notifyAll() }
        android.util.Log.d("VoiceInput", "listening in $language from ${from / 32} ms")
        return true
    }

    /** What Google has understood so far, at the bottom; and, once it stops changing, the end. */
    private fun shown() {
        val text = understood()
        if (text.isBlank()) return
        overlay?.caption(text)
        val request = current
        if (capturing && request != null) {
            ui.removeCallbacks(textEnd)
            ui.postDelayed(textEnd, textPauseMs(request))
        }
    }

    /**
     * Google is done with the audio it was given: at a pause in it, or at its end. A pause, with
     * more said or to be given after it, and Google goes on from there; at the end, all that was
     * understood is the result.
     */
    private fun ended(request: Request, results: Bundle?, error: Int? = null, last: Boolean = false) {
        if (current !== request) return
        val final = best(results)
        // What Google finally says is better than the partial before it (corrected, punctuated).
        val text = (final?.first?.takeIf { it.isNotBlank() } ?: joinText(segments + partialText))
        if (final != null && final.first.isNotBlank()) noteAlternatives(results)
        val confidence = final?.second ?: -1f
        val pause = error == null || error == SpeechRecognizer.ERROR_NO_MATCH ||
            error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
        val from = feed?.sent ?: size
        if (!last && pause && (capturing || from < size) && continuations < MAX_CONTINUATIONS) {
            val added = text.isNotBlank()
            if (added) {
                parts += text
                partConfidences += confidence
            }
            continuations++
            android.util.Log.d("VoiceInput", "Google stopped at a pause (${text.length} chars, $confidence): on from ${from / 32} ms")
            // What was given but not yet read goes with the recognizer: from a little before.
            val atSilence = resumePoint(from)
            val resume = atSilence ?: max(0, from - REWIND_BYTES)
            android.util.Log.d("VoiceInput", "resuming from ${resume / 32} ms (${if (atSilence != null) "a silence" else "a fixed way back"})")
            if (listenIn(request, listeningIn, from = resume, keep = true, reuse = true)) {
                // Speech is over and Google is still catching up: the wait starts anew.
                if (!capturing) waitAtMost(request)
                return
            }
            if (added) {
                parts.removeAt(parts.lastIndex)
                partConfidences.removeAt(partConfidences.lastIndex)
            }
        }
        if (text.isNotBlank()) {
            parts += text
            partConfidences += confidence
        }
        if (capturing) stopLive()
        pending = joinText(parts)
        pendingReady = true
        pendingError = error
        settle(request)
    }

    private var pendingError: Int? = null

    /** What Google has understood in this listening so far. */
    private fun understood() = joinText(parts + segments + partialText)

    /** How sure Google is of what it understood: the mean of what it said; -1 if it didn't. */
    private fun googleConfidence(): Float {
        // Weighed by the length of each part: a word said in passing is not worth as much as a sentence.
        var sum = 0.0
        var weight = 0.0
        for (i in partConfidences.indices) {
            val c = partConfidences[i]
            if (c < 0f) continue
            val w = parts.getOrNull(i)?.length?.coerceAtLeast(1)?.toDouble() ?: 1.0
            sum += c * w
            weight += w
        }
        return if (weight > 0) (sum / weight).toFloat() else -1f
    }

    /**
     * [base], raised for a short stretch of voice: the language model is least reliable on a
     * second or two, and then it must be surer to be believed.
     */
    private fun needed(base: Float, voiceBytes: Int): Float {
        val short = when {
            voiceBytes < LID_SHORT_BYTES -> 0.5f
            voiceBytes < LID_MEDIUM_BYTES -> 0.25f
            else -> 0f
        }
        return base + (1f - base) * short
    }

    /** How much voice there was, in bytes; 0 where there was none. */
    private fun voiceBytes() = if (voiceStart >= 0 && voiceEnd > voiceStart) voiceEnd - voiceStart else 0

    /**
     * The result is taken once Google has given it and the language model had its say. Should
     * the model be fairly sure of another language, and Google unsure of what it heard (or have
     * heard nothing), Google hears it all once more in that one; whatever comes of it, what was
     * understood before is kept to fall back on.
     */
    private fun settle(request: Request) {
        if (current !== request || !pendingReady || !identified) return
        var text = pending.orEmpty()
        var language = listeningIn
        val confidence = googleConfidence()
        val voice = voiceBytes()
        val finalBar = needed(FINAL_SWITCH, voice)
        val unknownBar = needed(FINAL_SWITCH_UNKNOWN, voice)
        // The language model is no judge of under a second of voice (one word): there it may
        // not overrule Google, which would otherwise hear "Bremen" as an English word.
        val trusted = voice >= LID_TRUST_BYTES || text.isBlank()
        val otherPick = finalOdds?.takeIf { trusted }?.let { odds ->
            val now = Locale.forLanguageTag(listeningIn).language
            odds.filter { it.key != now && it.value >= finalBar }.maxByOrNull { it.value }
        }
        val nowLanguage = Locale.forLanguageTag(listeningIn).language
        val other = otherPick?.let { pick -> languages.firstOrNull { Locale.forLanguageTag(it).language == pick.key } }
            // Nothing understood although somebody spoke: the model's odds don't matter (or it
            // had too little voice to give any); the other language is the best chance left.
            ?: if (text.isBlank() && voiceStart >= 0) {
                languages.firstOrNull { Locale.forLanguageTag(it).language != nowLanguage }
            } else null
        // Google often doesn't say how sure it is (-1): then only a model that is very sure
        // outweighs it, but then it does, or nothing would ever correct a wrong language.
        val unsure = text.isBlank() || (confidence in 0f..GOOGLE_UNSURE) ||
            (confidence < 0f && (otherPick?.value ?: 0f) >= unknownBar)
        if (!switchedAtEnd && other != null && unsure) {
            switchedAtEnd = true
            if (text.isNotBlank()) {
                fallback = text to listeningIn
                fallbackConfidence = confidence
                fallbackAlternatives = alternatives
            }
            android.util.Log.d("VoiceInput", "${text.length} chars in $listeningIn ($confidence) unsure; once more in $other")
            overlay?.clearCaption()
            val before = listeningIn
            if (listenIn(request, other)) {
                waitAtMost(request)
                return
            }
            // The other language can't be had: what there was stands, in its own language.
            listeningIn = before
        }
        // The second try is no better than the first if it is surer of itself: only then taken.
        val firstWasSurer = fallback != null && confidence >= 0f && fallbackConfidence > confidence
        if (text.isBlank() || (switchedAtEnd && firstWasSurer)) fallback?.let { (t, l) ->
            text = t
            language = l
            alternatives = fallbackAlternatives
        }
        val error = pendingError
        current = null
        android.util.Log.d("VoiceInput", "result in $language: ${text.length} chars (Google $confidence, error $error)")
        if (text.isNotBlank()) {
            rememberHeard(activity, language)
            lastLanguage = language
        }
        lastAlternatives = if (text.isNotBlank()) alternatives.filter { it != text } else emptyList()
        // (The first of them is not repeated: it is what onResult gets.)
        lastWaitMs = if (speechEndedAt > 0) SystemClock.uptimeMillis() - speechEndedAt else -1
        val unheard = error == null || error == SpeechRecognizer.ERROR_NO_MATCH ||
            error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || text.isNotBlank()
        CarSearch.listeningFailed = !unheard
        finish(
            when {
                stoppedByHand -> null
                text.isNotBlank() -> Earcons.SUCCESS
                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || voiceStart < 0 -> Earcons.NO_INPUT
                else -> Earcons.FAIL
            },
        )
        if (text.isNotBlank()) request.onResult(text)
        request.onEnd(!unheard)
    }

    /**
     * The language model on what was said so far, from the start of listening (at most the last
     * [LID_MAX_SECONDS]). Early, while speaking: Google starts over in another language only if the model is
     * very sure and Google hasn't understood anything yet. [final]ly, on all of it: its odds are
     * weighed against Google's own certainty in [settle].
     */
    private fun identify(request: Request, final: Boolean) {
        if (identified) return
        if (identifying) {
            if (final) finalWanted = true
            return
        }
        if (!final) {
            // While speaking: once, and once more with more of the voice if that settled nothing.
            if (earlyDecided || earlyRuns >= 2) return
            if (earlyRuns == 1 && voiceStart >= 0 && size - voiceStart < LID_SECOND_BYTES) return
        } else if (earlyAgrees()) {
            // The model was already sure, and of the language Google has been in: no second look,
            // which would only make the result wait.
            finalOdds = earlyOdds
            identified = true
            settle(request)
            return
        }
        // Of what was said only: not the silence before it or after it (the start sound's tail
        // and the pause that ended it), which tell the model nothing.
        val to = (if (final && voiceEnd >= 0) min(size, voiceEnd + VOICE_PAD_BYTES) else size) and 1.inv()
        val nothingNew = final && identifiedUpTo > 0 && to - identifiedUpTo < LID_AGAIN_BYTES
        if (voiceStart < 0 || to - voiceStart < LID_MIN_BYTES || nothingNew) {
            if (final) {
                if (nothingNew) finalOdds = earlyOdds
                identified = true
                settle(request)
            }
            return
        }
        identifying = true
        val start = max(max(0, voiceStart - VOICE_PAD_BYTES), to - LID_MAX_SECONDS * CAPTURE_RATE * 2) and 1.inv()
        val pcm = audio16
        val gen = generation
        val codes = languages.map { Locale.forLanguageTag(it).language }.distinct()
        // Read and turned into samples on the language model's own thread: the audio up to [to] no
        // longer changes.
        LanguageId.identify(activity, pcm, start, to, codes) { odds, ms ->
            ui.post {
                if (gen != generation || current !== request) return@post
                identifying = false
                identifiedUpTo = to
                android.util.Log.d("VoiceInput",
                    "Language${if (final) " (all)" else ""}: $odds in $ms ms (${(to - start) / 32} ms of audio)")
                if (final) finalOdds = odds
                if (!final) {
                    earlyRuns++
                    earlyOdds = odds
                    val heard = (to - max(voiceStart, 0)).coerceAtLeast(0)
                    earlyDecided = odds?.values?.any { it >= needed(EARLY_SWITCH, heard) } == true
                    val now = Locale.forLanguageTag(listeningIn).language
                    // Google has understood nothing yet: the model need only be sure. Understood
                    // something, in the wrong language: it must be very sure. Less voice, surer still.
                    val bar = needed(if (understood().isBlank()) EARLY_SWITCH else EARLY_SWITCH_HARD, heard)
                    val sure = odds?.filter { it.key != now && it.value >= bar }?.maxByOrNull { it.value }?.key
                    languages.firstOrNull { Locale.forLanguageTag(it).language == sure }?.let { tag ->
                        overlay?.clearCaption()
                        val before = listeningIn
                        // The new one is given everything; past the end of speech, the end of it too.
                        // Should it not start, Google goes on in the one it was in.
                        if (!listenIn(request, tag) && !listenIn(request, before)) {
                            ended(request, null, SpeechRecognizer.ERROR_CLIENT, last = true)
                        }
                    }
                }
                when {
                    finalWanted -> {
                        finalWanted = false
                        identify(request, final = true)
                    }
                    final -> {
                        identified = true
                        settle(request)
                    }
                    // Speech ended while this ran: its odds are those on all of it.
                    !capturing && to >= (size and 1.inv()) -> {
                        finalOdds = odds
                        identified = true
                        settle(request)
                    }
                    !capturing -> identify(request, final = true)
                }
            }
        }
    }

    /** The model was sure while speaking, of the language Google is in now. */
    private fun earlyAgrees(): Boolean {
        val odds = earlyOdds ?: return false
        if (!earlyDecided) return false
        return (odds[Locale.forLanguageTag(listeningIn).language] ?: 0f) >= EARLY_SWITCH
    }

    /** Opens the microphone; false if it can't be had. */
    @android.annotation.SuppressLint("MissingPermission") // asked for in start()
    private fun startCapture(): Boolean {
        val min = AudioRecord.getMinBufferSize(CAPTURE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, CAPTURE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, CAPTURE_RATE))
        } catch (_: RuntimeException) {
            return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }
        try {
            record.startRecording()
        } catch (_: IllegalStateException) {
            record.release()
            return false
        }
        recorder = record
        capturing = true
        lastVoiceAt = 0L
        val gen = generation
        val request = current
        val pcm = audio16
        // Null while the model isn't loaded: this listening then goes by loudness alone.
        val vadStream = VoiceActivity.open()
        val endpoint = request?.let(::endpointMs) ?: ENDPOINT_MS
        val maxSpeech = request?.let(::maxSpeechMs) ?: MAX_SPEECH_MS
        Thread({
            // Behind the language model and the recognizer for the processor, the microphone
            // would lose audio (its buffer is half a second).
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            val chunk = ByteArray(CAPTURE_RATE / 10 * 2) // 100 ms
            var floor = Double.NaN
            var chunks = 0
            val started = SystemClock.uptimeMillis()
            var lastVoice = 0L
            var over = false
            var failures = 0
            var vad = vadStream
            var vadVoiced = false
            var gapStart = -1
            // The recorder is released here, by the thread that reads it: released from another
            // while a read is under way is not safe. stopCapture() only stops it.
            try {
            while (capturing && gen == generation) {
                // Before the read, so that these also hold where reads keep failing.
                val tick = SystemClock.uptimeMillis()
                val end = (lastVoice > 0 && tick - lastVoice > endpoint) ||
                    (lastVoice == 0L && tick - started > NO_SPEECH_MS) || tick - started > maxSpeech
                if (end && !over) {
                    over = true
                    android.util.Log.d("VoiceInput", "end of speech (voice=${lastVoice > 0})")
                    ui.post { if (gen == generation) stopLive() }
                }
                val n = try {
                    record.read(chunk, 0, chunk.size)
                } catch (_: RuntimeException) {
                    -1
                }
                if (n <= 0) {
                    if (!capturing) break
                    // The microphone is gone (taken by another app, switched off): reads fail at
                    // once, over and over. Not spun on; given up after about a second.
                    if (++failures >= MAX_READ_FAILURES) {
                        android.util.Log.w("VoiceInput", "microphone read failed ($n)")
                        if (request != null) {
                            ui.post {
                                if (gen == generation) ended(request, null, SpeechRecognizer.ERROR_AUDIO, last = true)
                            }
                        }
                        break
                    }
                    try {
                        Thread.sleep(READ_FAILURE_SLEEP_MS)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }
                failures = 0
                val now = SystemClock.uptimeMillis()
                // The start sound, heard by the microphone: not what was said. A chunk that ends
                // after it keeps its part after it (it is read when complete, so it ends about now).
                var off = 0
                val until = discardUntil
                if (until > 0 && now < until + n / 32) {
                    val keepMs = now - until
                    if (keepMs <= 0) continue
                    off = n - (keepMs * 32).toInt()
                }
                off = off.coerceIn(0, n) and 1.inv()
                if (off >= n) continue
                val len = n - off
                val room = pcm.size - size
                if (room > 0) {
                    val k = min(len, room)
                    System.arraycopy(chunk, off, pcm, size, k)
                    size += k
                    synchronized(feedLock) { feedLock.notifyAll() }
                }
                // The microphone's level differs a lot between head units: loudness is measured
                // above the room (the quietest of late, slowly let rise), 30 dB filling the scale.
                // The microphone's first moments are often pure digital silence: not the room, and
                // taken for it everything would seem loud for a long while. Nor is any room
                // quieter than ROOM_MIN_DB.
                // It starts from a usual room, not from the first sound heard (which may well be
                // the voice already), follows anything quieter at once, and anything louder fast
                // until the voice was heard. The voice itself is not the room: while it is heard
                // the room's level hardly rises (or a long sentence would wear its own voice away).
                val dbfs = levelOf(chunk, off, len)
                if (floor.isNaN()) floor = ROOM_START_DB
                val speaking = lastVoice > 0 && dbfs - floor > QUIET_DB
                if (dbfs > SILENCE_DB) {
                    floor = if (dbfs < floor) max(dbfs, ROOM_MIN_DB)
                        else floor + when {
                            lastVoice == 0L -> FLOOR_RISE_EARLY_DB
                            speaking -> FLOOR_RISE_VOICE_DB
                            else -> FLOOR_RISE_DB
                        }
                }
                val above = max(0.0, dbfs - floor)
                if (++chunks % 10 == 0) android.util.Log.d("VoiceInput", "level ${"%.0f".format(dbfs)} dBFS, room ${"%.0f".format(floor)}")
                val level = (above / 30.0 * 12 - 2).toFloat()
                ui.post { if (gen == generation) overlay?.level(level) }
                // The voice: said by the voice activity model (it is not fooled by a bump or an
                // indicator); without it, clearly above the room, and quiet again only well below
                // that. Either way, once heard, a lower bar keeps it from flickering off.
                if (vad != null) {
                    val p = vad.feed(chunk, off, len)
                    if (vad.broken) vad = null
                    else if (p >= 0f) vadVoiced = p >= (if (lastVoice > 0) VAD_STAY else VAD_START)
                }
                val voiced = if (vad != null) vadVoiced
                    else above > VOICE_DB || (lastVoice > 0 && above > QUIET_DB)
                if (voiced) {
                    if (voiceStart < 0) voiceStart = max(0, size - len)
                    voiceEnd = size
                    lastVoice = now
                    lastVoiceAt = now
                    if (gapStart >= 0) {
                        noteGap(gapStart, max(0, size - len))
                        gapStart = -1
                        openGapStart = -1
                    }
                } else if (lastVoice > 0 && gapStart < 0) {
                    // A silence after the voice: where Google can be started again from, later.
                    gapStart = max(0, size - len)
                    openGapStart = gapStart
                }
                // Enough of the voice to tell the language.
                if (voiceStart >= 0 && size - voiceStart >= LID_AFTER_BYTES && request != null &&
                    !identifying && !earlyDecided && earlyRuns < 2
                ) {
                    ui.post { if (gen == generation) identify(request, final = false) }
                }
            }
            } finally {
                record.release()
            }
        }, "VoiceInput-capture").start()
        return true
    }

    /**
     * Gives Google what it hasn't had yet: as it comes when live, and four times faster than
     * spoken when catching up (all at once overflows its buffer). Once speech is over and all is
     * given, the end of the audio tells it so.
     */
    private fun startFeeding() {
        val gen = generation
        val pcm = audio16
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
            while (gen == generation) {
                val f = feed
                var behind = false
                if (f != null && !f.closed) {
                    val available = size - f.sent
                    if (available > 0) {
                        val n = min(available, FEED_STEP_BYTES)
                        try {
                            f.out.write(pcm, f.sent, n)
                            f.sent += n
                            behind = available > n
                        } catch (_: java.io.IOException) {
                            f.closed = true
                        }
                    } else if (!capturing) {
                        // Some silence after the last sample too: a stop by hand or by time limit
                        // leaves no pause after the word, and the recognizer then cuts its end off.
                        try {
                            f.out.write(TRAIL_SILENCE)
                        } catch (_: java.io.IOException) {
                        }
                        f.closed = true
                        closeQuietly(f.out)
                    }
                }
                try {
                    if (behind) {
                        // Catching up: at a pace Google can take.
                        Thread.sleep(FEED_EVERY_MS)
                    } else {
                        // Live: until the microphone has more (or something else changed).
                        synchronized(feedLock) { feedLock.wait(FEED_IDLE_MS) }
                    }
                } catch (_: InterruptedException) {
                    break
                }
            }
        }, "VoiceInput-feed").start()
    }

    /** The loudness of [n] bytes of 16-bit audio from [from], in dB below full scale. */
    private fun levelOf(pcm: ByteArray, from: Int, n: Int): Double {
        var sum = 0.0
        var count = 0
        var i = from
        val end = from + n
        while (i + 1 < end) {
            val v = ((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort().toDouble()
            sum += v * v
            count++
            i += 2
        }
        if (count == 0) return -100.0
        return 10 * kotlin.math.log10(sum / count / (32768.0 * 32768.0) + 1e-10)
    }

    /** Speech is over: the microphone goes; Google gets the end of the audio once it has it all. */
    private fun stopLive() {
        if (!capturing) return
        speechEndedAt = SystemClock.uptimeMillis()
        ui.removeCallbacks(textEnd)
        stopCapture()
        overlay?.thinking()
        val request = current ?: return
        // Which language, now on all that was said.
        identify(request, final = true)
        waitAtMost(request)
    }

    /** Should Google not answer, it is not waited for longer than this: what it has is taken. */
    private fun waitAtMost(request: Request) {
        ui.removeCallbacksAndMessages(passToken)
        // Google is still being given what it has missed, four times faster than it was said:
        // that time is added, or a long text is cut off in its middle.
        val catchUp = max(0, size - (feed?.sent ?: 0)) / 32L / CATCH_UP_FACTOR
        ui.postAtTime({ if (current === request) ended(request, null, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, last = true) },
            passToken, SystemClock.uptimeMillis() + PASS_TIMEOUT_MS + catchUp)
    }

    /**
     * The recognizer's own listening is over, but no result has come: it is not waited for
     * forever. What was understood so far is taken, as with a timeout error.
     */
    private fun watchSingle(request: Request) {
        ui.removeCallbacksAndMessages(passToken)
        ui.postAtTime({
            if (current === request && !multi) {
                android.util.Log.d("VoiceInput", "no result from the recognizer: giving up")
                listener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            }
        }, passToken, SystemClock.uptimeMillis() + SINGLE_RESULT_TIMEOUT_MS)
    }

    private fun stopCapture() {
        capturing = false
        synchronized(feedLock) { feedLock.notifyAll() }
        // Only stopped here (that ends a read under way); the capture thread releases it.
        recorder?.let {
            try {
                it.stop()
            } catch (_: IllegalStateException) {
            }
        }
        recorder = null
    }

    private fun closeQuietly(c: java.io.Closeable) {
        try {
            c.close()
        } catch (_: java.io.IOException) {
        }
    }

    private fun closePipes() {
        feed?.let { closeQuietly(it.out) }
        feed = null
        readEnd?.let(::closeQuietly)
        readEnd = null
    }

    private fun fail(request: Request) {
        CarSearch.listeningFailed = true
        current = null
        finish(Earcons.FAIL)
        request.onEnd(true)
    }

    /** Takes the screen down and lets the recognizer go. [sound] says how it ended; null if by hand. */
    private fun finish(sound: Int?, immediate: Boolean = false) {
        ui.removeCallbacks(listen)
        ui.removeCallbacksAndMessages(passToken)
        generation++
        ui.removeCallbacks(textEnd)
        stopCapture()
        closePipes()
        synchronized(feedLock) { feedLock.notifyAll() }
        audio16 = EMPTY_AUDIO
        retryPending = false
        endedAt = SystemClock.uptimeMillis()
        if (active === this) active = null
        back.isEnabled = false
        overlay?.dismiss(immediate)
        overlay = null
        recognizer?.let {
            it.setRecognitionListener(null)
            it.destroy()
        }
        recognizer = null
        // Once per ending: two in a row (a recognizer reporting twice, or two tries failing at
        // once) sound like one that stutters.
        val now = SystemClock.elapsedRealtime()
        if (sound != null && now - lastEndSound > END_SOUND_GAP_MS) {
            lastEndSound = now
            android.util.Log.d("VoiceInput", "end sound $sound")
            earcons.play(sound)
        } else if (sound != null) {
            android.util.Log.d("VoiceInput", "end sound $sound skipped: one just played")
        }
        focus?.let { audio.abandonAudioFocusRequest(it) }
        focus = null
    }

    private fun takeFocus() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            // Something else takes the audio (a call, say): what is heard then is not for us.
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    ui.post { if (current != null) cancel() }
                }
            }
            .build()
        if (audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = request
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onRmsChanged(rmsdB: Float) {
            overlay?.level(rmsdB)
        }

        override fun onEndOfSpeech() {
            speechEndedAt = SystemClock.uptimeMillis()
            overlay?.thinking()
            current?.let(::watchSingle)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            heard(partialResults)?.let {
                lastPartial = it
                overlay?.caption(it)
            }
        }

        override fun onResults(results: Bundle?) {
            val request = current ?: return
            current = null
            val final = heard(results)
            val text = if (final.isNullOrBlank()) lastPartial else final
            if (!text.isNullOrBlank()) lastLanguage = languages.firstOrNull()
            lastAlternatives = if (final.isNullOrBlank()) emptyList() else
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    .filter { it.isNotBlank() && it != text }
            lastWaitMs = if (speechEndedAt > 0) SystemClock.uptimeMillis() - speechEndedAt else -1
            CarSearch.listeningFailed = false
            finish(if (stoppedByHand) null else if (text.isNullOrBlank()) Earcons.FAIL else Earcons.SUCCESS)
            if (!text.isNullOrBlank()) request.onResult(text)
            request.onEnd(false)
        }

        override fun onError(error: Int) {
            val request = current ?: return
            if (retryPending) return
            if (!retried) {
                val busy = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                val network = error in NETWORK_ERRORS
                if (busy || network) {
                    retried = true
                    retryPending = true
                    if (network) offline = true
                    ui.removeCallbacksAndMessages(passToken)
                    recognizer?.cancel()
                    ui.postDelayed(listen, RETRY_MS)
                    return
                }
            }
            current = null
            // Not hearing anything isn't a failure, though it sounds like one.
            val unheard = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            android.util.Log.d("VoiceInput", "error $error")
            // What was understood while speaking is not thrown away because the end wasn't clean.
            val partial = lastPartial
            if (unheard && !partial.isNullOrBlank()) {
                lastLanguage = languages.firstOrNull()
                lastAlternatives = emptyList()
                lastWaitMs = if (speechEndedAt > 0) SystemClock.uptimeMillis() - speechEndedAt else -1
                CarSearch.listeningFailed = false
                finish(if (stoppedByHand) null else Earcons.SUCCESS)
                request.onResult(partial)
                request.onEnd(false)
                return
            }
            CarSearch.listeningFailed = !unheard
            finish(
                if (stoppedByHand) null
                else if (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) Earcons.NO_INPUT else Earcons.FAIL,
            )
            request.onEnd(!unheard)
        }
    }

    /** Of what was understood, the surest, with how sure (-1 if the recognizer doesn't say). */
    private fun best(bundle: Bundle?): Pair<String, Float>? {
        val all = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.takeIf { it.isNotEmpty() } ?: return null
        val scores = bundle.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
        // Speech Services often fills the scores with 0 where it has none: that is "not said",
        // not "not sure at all".
        if (scores == null || scores.size != all.size || scores.all { it <= 0f }) return all.first() to -1f
        // The recognizer's own order is its best guess; another is taken only if clearly surer.
        val i = all.indices.maxByOrNull { scores[it] } ?: 0
        val pick = if (scores[i] - scores[0] < CONFIDENCE_MARGIN) 0 else i
        return all[pick] to scores[pick]
    }

    /** Of what was understood, the one the recognizer is surest of. */
    private fun heard(bundle: Bundle?): String? = best(bundle)?.first

    override fun onStop(owner: LifecycleOwner) {
        // Listening goes on only while it can be seen. The screen goes at once: a fade doesn't
        // run (or finish) in a window that is gone, and what is left would cover the activity
        // and take its touches when it returns.
        cancel(immediate = true)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        awaitingPermission = null
        cancel(immediate = true)
        permission.unregister()
        made?.release()
    }

    private companion object {
        /** An activity can have several of these, and one registry key serves one callback. */
        val keys = java.util.concurrent.atomic.AtomicInteger()
        const val RETRY_MS = 250L
        /** Another reading is taken over the recognizer's first only if this much surer. */
        const val CONFIDENCE_MARGIN = 0.25f
        /** Silence given to Google before the first sample and after the last (0.3 s each). */
        const val LEAD_PAD_BYTES = 16000 * 2 * 3 / 10
        val TRAIL_SILENCE = ByteArray(16000 * 2 * 3 / 10)
        /** Less voice than this (1 s) and the language model may not overrule Google. */
        const val LID_TRUST_BYTES = 16000 * 2
        /** Less voice than this (2 s) or this (3.5 s): the language model must be surer. */
        const val LID_SHORT_BYTES = 16000 * 2 * 2
        const val LID_MEDIUM_BYTES = 16000 * 2 * 7 / 2
        /** A silence this long (0.25 s) is a pause between phrases, where Google may be started again. */
        const val MIN_GAP_BYTES = 16000 * 2 / 4
        /** The most words of a phrase that can be heard again at the start of the next. */
        const val MAX_OVERLAP_WORDS = 4
        /** Speech probability from which the voice begins, and below which it has stopped. */
        const val VAD_START = 0.5f
        const val VAD_STAY = 0.35f
        /** Failed microphone reads in a row (this far apart) before it is given up. */
        const val MAX_READ_FAILURES = 50
        const val READ_FAILURE_SLEEP_MS = 20L
        /** Voice heard this recently: somebody is still speaking, whatever the text says. */
        const val VOICE_RECENT_MS = 500L
        /** The recognizer's own listening: this long after the end of it, with no result, what there is is taken. */
        const val SINGLE_RESULT_TIMEOUT_MS = 8000L
        /** What the recognizer is told to expect: no more than this many names. */
        const val MAX_BIASING = 100
        /** Speech Services' errors that only newer SDKs name. */
        const val ERROR_SERVER_DISCONNECTED = 11
        const val ERROR_LANGUAGE_NOT_SUPPORTED = 12
        const val ERROR_LANGUAGE_UNAVAILABLE = 13
        const val MAX_ERROR_RETRIES = 2
        const val ERROR_RETRY_MS = 300L
        /** Languages written without spaces between the words. */
        val SPACELESS = setOf("ja", "zh", "th", "lo", "km", "my")
        /** Audio given to Google but not yet read when it stopped: given again from this far before. */
        const val REWIND_BYTES = 16000 * 2 * 3 / 10
        /** Speech Services has its own end of a pipe by then. */
        const val HAND_OVER_MS = 3000L
        /** Around the voice that the language model is given, 0.2 s each side. */
        const val VOICE_PAD_BYTES = 16000 * 2 / 5
        /** A second look while speaking, if the first settled nothing: with this much voice (2.5 s). */
        const val LID_SECOND_BYTES = 16000 * 2 * 5 / 2
        /** The start sound is heard a little after it is played: its tail is dropped too. */
        const val OUTPUT_LATENCY_MS = 60L
        /** Catching up is this much faster than speaking (see FEED_STEP_BYTES). */
        const val CATCH_UP_FACTOR = 4
        const val FEED_IDLE_MS = 200L
        /** Shortest time between two end sounds, whichever listening they end. */
        const val END_SOUND_GAP_MS = 1500L
        @Volatile var lastEndSound = 0L
        /** The one listening now, whichever screen's. */
        @Volatile var active: VoiceInput? = null
        const val AGAIN_MS = 500L
        const val MAX_RESULTS = 5
        /** A pause this long after the voice ends the speech. */
        const val ENDPOINT_MS = 750L
        /** Dictating a message: people stop to think. */
        const val ENDPOINT_FREE_MS = 1700L
        const val MAX_SPEECH_FREE_MS = 60000L
        /** No voice for this long: nobody is speaking. */
        const val NO_SPEECH_MS = 6000L
        /** Never longer than this. */
        const val MAX_SPEECH_MS = 20000L
        /** The voice: this far above the room; it is over once below [QUIET_DB] again. */
        const val VOICE_DB = 15.0
        const val QUIET_DB = 9.0
        /** How fast the room's level is let rise, per 100 ms, after something louder. */
        const val FLOOR_RISE_DB = 0.3
        /** As fast before any voice was heard: the room is still being found. */
        const val FLOOR_RISE_EARLY_DB = 1.0
        /** While the voice is heard: so slowly that a long sentence doesn't wear itself away. */
        const val FLOOR_RISE_VOICE_DB = 0.08
        /** Where the room is taken to be before anything was heard. */
        const val ROOM_START_DB = -62.0
        /** Quieter than this is digital silence (a microphone not yet started), not a room. */
        const val SILENCE_DB = -90.0
        /** No room is quieter than this: the voice is measured from here at least. */
        const val ROOM_MIN_DB = -75.0
        /** Google's text unchanged this long while speaking: that was all. */
        const val TEXT_PAUSE_MS = 1300L
        const val TEXT_PAUSE_FREE_MS = 2200L
        /** At most this many times Google goes on after a pause, in one listening. */
        const val MAX_CONTINUATIONS = 30
        /** This much of the voice (1.2 s) is enough to tell the language. */
        const val LID_AFTER_BYTES = 16000 * 2 * 12 / 10
        /** While speaking, Google starts over in another language only if the model is this sure. */
        const val EARLY_SWITCH = 0.9f
        /** The same, where Google has already put something on the screen (in the wrong language). */
        const val EARLY_SWITCH_HARD = 0.97f
        /** After speaking, where Google doesn't say how sure it is. */
        const val FINAL_SWITCH_UNKNOWN = 0.88f
        /**
         * After speaking, Google hears it all again in another language only if the model is this
         * sure of it, and Google of what it understood no more than [GOOGLE_UNSURE].
         */
        const val FINAL_SWITCH = 0.75f
        const val GOOGLE_UNSURE = 0.6f
        /** An error this soon after starting is the one before's, being cancelled. */
        const val RESTART_WITHIN_MS = 800L
        const val RESTART_AFTER_MS = 150L
        /**
         * The language model is given no more than the last this many seconds: past about five it
         * learns little, and the wait after speech grows with what it is given.
         */
        const val LID_MAX_SECONDS = 6
        /** Less voice than this (0.4 s) says nothing about the language. */
        const val LID_MIN_BYTES = 16000 * 2 * 4 / 10
        /** The check on all of it is skipped if less than this (0.5 s) was said since. */
        const val LID_AGAIN_BYTES = 16000 * 2 / 2
        /** 100 ms of audio per 25 ms: four times its pace when catching up. */
        const val FEED_STEP_BYTES = 16000 / 10 * 2
        const val FEED_EVERY_MS = 25L
        /** Starting with the language heard last time saves a change of language mostly. */
        fun lastHeard(context: Context): String? =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_HEARD, null)
        fun rememberHeard(context: Context, tag: String) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAST_HEARD, tag).apply()
        const val PREFS = "voice_input"
        const val KEY_LAST_HEARD = "last_heard"
        val EMPTY_AUDIO = ByteArray(0)
        /** Between the start sound dying away and the microphone opening. */
        const val SETTLE_MS = 20L
        const val CAPTURE_RATE = 16000
        /** How long a language may take to answer once speech is over. */
        const val PASS_TIMEOUT_MS = 4000L
        /** The recognizer couldn't reach its server: network timeout, network, server, disconnected. */
        val NETWORK_ERRORS = setOf(
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_SERVER, ERROR_SERVER_DISCONNECTED,
        )
    }

    /**
     * The sounds of Android Auto's listening: a tone as it starts, one when something was
     * understood, one when nothing was said and it stopped by itself, one when something went
     * wrong. Cancelling has none.
     *
     * They are the recognizer's own, played from Speech Services (or the Google app), whichever
     * is installed: read from there as they are, not copied into this app. Without either, short
     * bells made here stand in for them.
     */
    private class Earcons(private val context: Context) {
        private class Clip(val pcm: ShortArray, val rate: Int)

        /**
         * The sound being played, if any. Each sound gets a track of its own, released when it is
         * done: a static track stopped, rewound and played again can repeat or stutter.
         */
        private var active: AudioTrack? = null
        private val handler = Handler(Looper.getMainLooper())

        /** The installed app's sounds, read once; empty if there is none (or it changed). */
        private val installed: Map<Int, Clip> by lazy(::readInstalled)

        /** Reads the installed sounds now (on whichever thread this is called from). */
        fun preload() {
            try {
                installed
            } catch (_: Exception) {
            }
        }

        /** How long the start sound lasts. */
        fun startMs(): Long = clip(START).let { it.pcm.size * 1000L / it.rate }

        fun play(kind: Int) {
            release()
            val clip = clip(kind)
            val track = try {
                build(clip)
            } catch (_: RuntimeException) {
                return
            }
            active = track
            try {
                track.play()
            } catch (_: IllegalStateException) {
                release()
                return
            }
            // Once it has sounded, the track goes (unless another sound has taken its place).
            handler.postDelayed({
                if (active === track) release()
            }, clip.pcm.size * 1000L / clip.rate + RELEASE_AFTER_MS)
        }

        fun release() {
            active?.let {
                try {
                    it.stop()
                } catch (_: IllegalStateException) {
                }
                it.release()
            }
            active = null
        }

        private fun clip(kind: Int): Clip = installed[kind] ?: synthesize(NOTES.getValue(kind))

        /** Their sounds are bare 16-bit mono PCM at 16 kHz, a few thousand samples each. */
        private fun readInstalled(): Map<Int, Clip> {
            for ((pkg, names) in SOURCES) {
                try {
                    val res = context.createPackageContext(pkg, 0).resources
                    val clips = HashMap<Int, Clip>()
                    for ((kind, name) in names) {
                        val id = res.getIdentifier(name, "raw", pkg)
                        if (id == 0) break
                        val bytes = res.openRawResource(id).use { it.readBytes() }
                        // Whatever is in there, not more than a short sound.
                        if (bytes.size < 2 || bytes.size > MAX_BYTES) break
                        val pcm = ShortArray(bytes.size / 2) { i ->
                            ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort()
                        }
                        clips[kind] = Clip(pcm, SOURCE_RATE)
                    }
                    if (clips.size == names.size) return clips
                } catch (_: Exception) {
                    // Not installed, or not as expected: the next one, or ours.
                }
            }
            return emptyMap()
        }

        private fun synthesize(notes: List<Pair<Double, Int>>): Clip {
            val pcm = ShortArray(notes.sumOf { it.second } * RATE / 1000)
            var at = 0
            for ((hz, ms) in notes) {
                val n = ms * RATE / 1000
                for (i in 0 until n) {
                    val t = i / RATE.toDouble()
                    val attack = min(1.0, i / (RATE * 0.004))
                    val decay = exp(-t * 14.0)
                    val wave = sin(2 * PI * hz * t) + 0.25 * sin(4 * PI * hz * t)
                    pcm[at + i] = (wave * attack * decay * 0.55 * Short.MAX_VALUE).toInt().toShort()
                }
                at += n
            }
            return Clip(pcm, RATE)
        }

        private fun build(clip: Clip): AudioTrack =
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(clip.rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(clip.pcm.size * 2)
                .build().also { it.write(clip.pcm, 0, clip.pcm.size) }

        companion object {
            const val START = 0
            const val SUCCESS = 1
            const val FAIL = 2
            const val NO_INPUT = 3
            private const val RATE = 44100
            private const val SOURCE_RATE = 16000
            private const val MAX_BYTES = 256 * 1024
            private const val RELEASE_AFTER_MS = 300L
            /** Where the sounds are, and what each is called there. */
            private val SOURCES = listOf(
                "com.google.android.tts" to mapOf(
                    START to "open", SUCCESS to "success", NO_INPUT to "no_input", FAIL to "failure"),
                "com.google.android.googlequicksearchbox" to mapOf(
                    START to "earcon_open", SUCCESS to "earcon_success",
                    NO_INPUT to "earcon_noinput", FAIL to "earcon_failure"),
            )
            private val NOTES = mapOf(
                START to listOf(659.3 to 80, 987.8 to 130),
                SUCCESS to listOf(784.0 to 70, 1046.5 to 70, 1318.5 to 140),
                FAIL to listOf(987.8 to 90, 659.3 to 90, 493.9 to 140),
                NO_INPUT to listOf(740.0 to 120, 520.0 to 160),
            )
        }
    }

    // ---------------------------------------------------------------- the screen

    /**
     * The car screen while listening. The rail, if there is one, is covered black with the cross
     * on top; the rest of the app area stays as it is, with the glow along its edge.
     */
    private class Overlay(
        private val activity: ComponentActivity,
        dimsApp: Boolean,
        private val onStop: () -> Unit,
        onClose: () -> Unit,
    ) : FrameLayout(activity) {

        private val glow = Glow(activity)
        private val caption: TextView
        private val close: ImageButton
        private val rail: View
        private val dp = resources.displayMetrics.density
        private var shown = false

        init {
            // Not clickable: a touch on anything but the cross goes through to what is under it
            // (see onTouchEvent), which is still usable.
            isClickable = false
            isFocusable = false
            // The screen under it sinks a little, as in Android Auto's media apps.
            if (dimsApp) setBackgroundColor(DIM)

            rail = View(activity).apply { setBackgroundColor(ContextCompat.getColor(activity, R.color.car_rail)) }
            addView(rail, LayoutParams(0, 0))
            addView(glow, LayoutParams(-1, -1))

            caption = TextView(activity).apply {
                // As bg_toast, but in code: its colours come from the car screens' theme, which
                // other screens (the settings, with their test) don't have.
                background = GradientDrawable().apply {
                    setColor(themeColor(R.attr.carToastColor, TOAST_FALLBACK))
                    setStroke((2 * dp).toInt(), themeColor(R.attr.carToastEdge, TOAST_EDGE_FALLBACK))
                    cornerRadius = 20 * dp
                }
                setTextColor(ContextCompat.getColor(activity, R.color.car_text))
                textSize = 26f
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.START
                setPadding((28 * dp).toInt(), (14 * dp).toInt(), (28 * dp).toInt(), (14 * dp).toInt())
                elevation = 12 * dp
                // Not before the first word: and then only what was said.
                visibility = INVISIBLE
            }
            addView(caption, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))

            close = ImageButton(activity).apply {
                setImageResource(R.drawable.ic_close)
                scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFF2B2B2B.toInt())
                }
                contentDescription = activity.getString(R.string.voice_cancel)
                setOnClickListener { onClose() }
            }
            addView(close, LayoutParams((56 * dp).toInt(), (56 * dp).toInt(), Gravity.TOP or Gravity.START))
        }

        /**
         * A touch anywhere ends the listening, and goes on to what is under it: false, so that
         * the views beneath take it (the search box then opens its keyboard).
         */
        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            if (shown && event.actionMasked == android.view.MotionEvent.ACTION_DOWN) onStop()
            return false
        }

        fun show() {
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            content.addView(this, LayoutParams(-1, -1))
            alpha = 0f
            animate().alpha(1f).setDuration(180).start()
            // The geometry of the screen underneath, once it is laid out.
            post { place(content) }
            shown = true
        }

        /** Where the rail is (a column, or a bar along the bottom) decides what goes where. */
        private fun place(content: View) {
            val own = IntArray(2).also { getLocationOnScreen(it) }
            val railView = activity.findViewById<View>(R.id.rail)
            val box = Rect()
            val hasRail = railView != null && railView.isShown && railView.getGlobalVisibleRect(box)
            box.offset(-own[0], -own[1])
            val margin = (16 * dp).toInt()
            var areaLeft = 0
            if (hasRail) {
                rail.layoutParams = LayoutParams(box.width(), box.height()).also {
                    (it as LayoutParams).leftMargin = box.left
                    it.topMargin = box.top
                }
                val column = box.height() > box.width()
                if (column) areaLeft = box.right
                // On top of the rail in a column, as in Android Auto; otherwise top left.
                val size = if (column) (box.width() * 0.79f).toInt() else (56 * dp).toInt()
                (close.layoutParams as LayoutParams).apply {
                    width = size
                    height = size
                    leftMargin = if (column) box.left + (box.width() - size) / 2 else margin
                    topMargin = margin
                }
                close.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(RAIL_BUTTON)
                }
                close.elevation = 0f
            } else {
                rail.isVisible = false
                // Over the app itself, which can be of any colour: lifted off it like a toast, by
                // its edge and shadow (black with the OLED option), and larger than on the rail.
                val size = (64 * dp).toInt()
                (close.layoutParams as LayoutParams).apply {
                    width = size
                    height = size
                    leftMargin = margin
                    topMargin = margin
                }
                close.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(themeColor(R.attr.carToastColor, TOAST_FALLBACK))
                    setStroke((2 * dp).toInt(), themeColor(R.attr.carToastEdge, TOAST_EDGE_FALLBACK))
                }
                close.elevation = 12 * dp
            }
            (caption.layoutParams as LayoutParams).apply {
                leftMargin = areaLeft + margin * 2
                bottomMargin = margin * 2 + (if (hasRail && box.height() < box.width()) box.height() else 0)
                // Never wider than three quarters of the area.
                width = -2
            }
            caption.maxWidth = ((width - areaLeft) * 0.75f).toInt().coerceAtLeast((200 * dp).toInt())
            // Android Auto draws it at the very left of the screen, on the rail, not at the app's edge.
            glow.edge = 0f
            requestLayout()
        }

        /** [attr] of the activity's theme, or [fallback] where the theme has none. */
        private fun themeColor(attr: Int, fallback: Int): Int {
            val value = android.util.TypedValue()
            if (!activity.theme.resolveAttribute(attr, value, true)) return fallback
            return if (value.type in android.util.TypedValue.TYPE_FIRST_COLOR_INT..android.util.TypedValue.TYPE_LAST_COLOR_INT) {
                value.data
            } else if (value.resourceId != 0) {
                ContextCompat.getColor(activity, value.resourceId)
            } else {
                fallback
            }
        }

        fun level(rmsDb: Float) = glow.target(rmsDb)

        fun thinking() = glow.target(-2f)

        fun clearCaption() {
            caption.animate().cancel()
            caption.visibility = INVISIBLE
        }

        fun caption(text: String) {
            if (text.isBlank()) return
            caption.text = text
            if (caption.visibility != VISIBLE) {
                caption.alpha = 0f
                caption.visibility = VISIBLE
                caption.animate().alpha(1f).setDuration(120).start()
            }
        }

        private companion object {
            /** What the screen sinks into while listening. */
            const val DIM = 0x59000000
            /** The cross's disc on the rail, as Android Auto draws it. */
            const val RAIL_BUTTON = 0xFF303030.toInt()
            /** The car toast's colours (car_toast in the theme), for screens without that theme. */
            const val TOAST_FALLBACK = 0xFF2B2B2B.toInt()
            const val TOAST_EDGE_FALLBACK = 0x33FFFFFF
        }

        fun dismiss(immediate: Boolean = false) {
            if (!shown) return
            shown = false
            glow.stop()
            // Fading out, it must not take touches: they belong to what is under it, or to the
            // next listening.
            setOnClickListener(null)
            isClickable = false
            val remove = Runnable { (parent as? ViewGroup)?.removeView(this) }
            if (immediate || !isAttachedToWindow || windowVisibility != VISIBLE) {
                animate().cancel()
                remove.run()
                return
            }
            animate().alpha(0f).setDuration(160).withEndAction(remove).start()
            // Should the fade never end, it is not left behind.
            postDelayed(remove, 400)
        }
    }

    /**
     * The glow at the edge of the app area: it swells and whitens with the voice, and breathes
     * a little while there is none.
     */
    private class Glow(context: Context) : View(context) {
        /** Left edge of the app area, in this view's pixels. */
        var edge = 0f
            set(value) { field = value; invalidate() }

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var goal = 0f
        private var shownLevel = 0f
        private var running = true
        private val dp = resources.displayMetrics.density

        /**
         * The glow's fills, from quiet to loud, made once: a radius of one that the canvas scales,
         * so that nothing is allocated while it is drawn, which is every frame.
         */
        private val fills = arrayOfNulls<Shader>(STEPS)

        /** The recognizer's level is about -2..10 dB; this makes it 0..1. */
        fun target(rmsDb: Float) {
            goal = ((rmsDb + 2f) / 16f).coerceIn(0f, 1f)
        }

        fun stop() {
            running = false
        }

        override fun onDetachedFromWindow() {
            running = false
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val rise = if (goal > shownLevel) 0.35f else 0.10f
            shownLevel += (goal - shownLevel) * rise
            val breath = 0.5f + 0.5f * sin(SystemClock.uptimeMillis() / 450.0).toFloat()
            val level = max(shownLevel, 0.10f + 0.08f * breath)
            val step = (min(1f, shownLevel * 1.4f) * (STEPS - 1)).toInt()

            // The glow, only on the app's side of the edge (the rail is covered black). It grows,
            // reaches further and lightens with the voice: faint when quiet, strong when loud;
            // blue throughout.
            val radius = height * (0.15f + 0.22f * level)
            val reach = (10f + 52f * level) * dp
            paint.shader = fills[step] ?: fill(step).also { fills[step] = it }
            // At most about 80 % opaque: strong when loud, never a solid block.
            paint.alpha = (55 + 150 * min(1f, level * 1.15f)).toInt()
            canvas.save()
            canvas.clipRect(edge, 0f, width.toFloat(), height.toFloat())
            canvas.translate(edge, height / 2f)
            canvas.scale(reach, radius)
            canvas.drawCircle(0f, 0f, 1f, paint)
            canvas.restore()

            // The bar along the edge: a short piece at the middle when quiet, longer and thicker
            // the louder it gets, as in Android Auto. Its colours flow along it and whiten.
            val thick = (BAR_MIN_DP + (BAR_MAX_DP - BAR_MIN_DP) * level) * dp
            val half = height * (0.10f + 0.09f * level)
            val cy = height / 2f
            // The gradient is one unit tall, mirrored; moving it by one period (4 halves) per
            // cycle makes the colours drift seamlessly.
            val drift = (SystemClock.uptimeMillis() % FLOW_MS) / FLOW_MS.toFloat() * 4f * half
            barMatrix.setScale(1f, half)
            barMatrix.postTranslate(0f, cy - drift)
            barShader.setLocalMatrix(barMatrix)
            paint.alpha = 255
            paint.shader = barShader
            canvas.drawRoundRect(edge - thick, cy - half, edge + thick, cy + half, thick, thick, paint)
            // Whitening towards the loud end: a lighter core over it.
            paint.shader = null
            paint.color = Color.argb((190 * level).toInt().coerceIn(0, 190), 255, 255, 255)
            val core = thick * 0.55f
            canvas.drawRoundRect(edge - core, cy - half * 0.9f, edge + core, cy + half * 0.9f, core, core, paint)
            if (running) postInvalidateOnAnimation()
        }

        private val barMatrix = android.graphics.Matrix()
        private val barShader: android.graphics.LinearGradient = android.graphics.LinearGradient(
            0f, -1f, 0f, 1f,
            intArrayOf(0xFF4285F4.toInt(), 0xFF35C9F2.toInt(), 0xFF9B7BF7.toInt(), 0xFF4285F4.toInt()),
            floatArrayOf(0f, 0.35f, 0.7f, 1f), Shader.TileMode.MIRROR,
        )

        private fun fill(step: Int): Shader {
            val color = ArgbEvaluator().evaluate(step / (STEPS - 1f), QUIET, LOUD) as Int
            val (r, g, b) = Triple(Color.red(color), Color.green(color), Color.blue(color))
            // Full strength here: the paint's alpha sets how much of it shows.
            return RadialGradient(
                0f, 0f, 1f,
                intArrayOf(Color.argb(255, r, g, b), Color.argb(110, r, g, b), Color.argb(0, r, g, b)),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
            )
        }

        private companion object {
            const val STEPS = 16
            const val FLOW_MS = 3500L
            const val BAR_MIN_DP = 2.5f
            const val BAR_MAX_DP = 3.5f
            /** The glow: a deep blue when quiet, a brighter but still saturated blue when loud. */
            val QUIET = 0xFF1A73E8.toInt()
            val LOUD = 0xFF4C8DF6.toInt()
        }
    }
}
