package de.marcely.testauto

import android.animation.ArgbEvaluator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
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

/**
 * Dictation in Android Auto's style: the phone's speech recognizer without its own screen, and
 * the car screen's own: the rail goes black with a way out on top, a glow at the edge of the
 * app area follows the voice, and what is understood so far shows at the bottom. A tap anywhere
 * stops listening and takes what was said; the cross on top drops it.
 *
 * One per activity. [start] says false where this can't be done (no recognizer on the phone);
 * the caller then falls back to the recognizer's own screen.
 */
class VoiceInput(private val activity: ComponentActivity) : DefaultLifecycleObserver {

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

    val isListening: Boolean get() = current != null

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

    private val listen = Runnable { listen() }

    private fun begin(request: Request) {
        current = request
        retried = false
        offline = false
        // One left from before (it should not be) must not stay under the new one.
        overlay?.dismiss(immediate = true)
        overlay = Overlay(activity, onStop = { recognizer?.stopListening() }, onClose = ::cancel)
            .also { it.show() }
        back.isEnabled = true
        // Media and navigation voices out of the way: in a car, the music is what the recognizer
        // would mostly hear.
        takeFocus()
        // The sound first, and listening once it has died away: or the microphone would hear it.
        android.util.Log.d("VoiceInput", "begin")
        earcons.play(Earcons.START)
        ui.postDelayed(listen, earcons.startMs() + SETTLE_MS)
    }

    private fun listen() {
        retryPending = false
        val request = current ?: return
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
            speech.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        if (request.freeForm) RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                        else RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, MAX_RESULTS)
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, offline)
                    // In noise the end of speech is hard to tell: a little more patience.
                    .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS)
                    .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS)
                    .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, activity.packageName),
            )
        } catch (_: RuntimeException) {
            fail(request)
        }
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
        retryPending = false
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
            .setOnAudioFocusChangeListener { }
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
            overlay?.thinking()
        }

        override fun onPartialResults(partialResults: Bundle?) {
            heard(partialResults)?.let { overlay?.caption(it) }
        }

        override fun onResults(results: Bundle?) {
            val request = current ?: return
            current = null
            val text = heard(results)
            CarSearch.listeningFailed = false
            finish(if (text.isNullOrBlank()) Earcons.FAIL else Earcons.SUCCESS)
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
                    recognizer?.cancel()
                    ui.postDelayed(listen, RETRY_MS)
                    return
                }
            }
            current = null
            // Not hearing anything isn't a failure, though it sounds like one.
            val unheard = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            android.util.Log.d("VoiceInput", "error $error")
            CarSearch.listeningFailed = !unheard
            finish(if (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) Earcons.NO_INPUT else Earcons.FAIL)
            request.onEnd(!unheard)
        }
    }

    /** Of what was understood, the one the recognizer is surest of. */
    private fun heard(bundle: Bundle?): String? {
        val all = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return null
        val scores = bundle.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
        if (scores == null || scores.size != all.size) return all.firstOrNull()
        return all.indices.maxByOrNull { scores[it] }?.let(all::get)
    }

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
        /** Between the start sound dying away and the microphone opening. */
        const val SETTLE_MS = 60L
        /** An activity can have several of these, and one registry key serves one callback. */
        val keys = java.util.concurrent.atomic.AtomicInteger()
        const val RETRY_MS = 250L
        /** Shortest time between two end sounds, whichever listening they end. */
        const val END_SOUND_GAP_MS = 1500L
        @Volatile var lastEndSound = 0L
        const val AGAIN_MS = 500L
        const val MAX_RESULTS = 5
        const val SILENCE_MS = 1800L
        /** The recognizer couldn't reach its server: network timeout, network, server, disconnected. */
        val NETWORK_ERRORS = setOf(
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_SERVER, 11,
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
        onStop: () -> Unit,
        onClose: () -> Unit,
    ) : FrameLayout(activity) {

        private val glow = Glow(activity)
        private val caption: TextView
        private val close: ImageButton
        private val rail: View
        private val dp = resources.displayMetrics.density
        private var shown = false

        init {
            isClickable = true
            isFocusable = false
            // The screen under it sinks a little, as in Android Auto.
            setBackgroundColor(DIM)
            // Anywhere on the screen: that was all there was to say.
            setOnClickListener { onStop() }

            rail = View(activity).apply { setBackgroundColor(ContextCompat.getColor(activity, R.color.car_rail)) }
            addView(rail, LayoutParams(0, 0))
            addView(glow, LayoutParams(-1, -1))

            caption = TextView(activity).apply {
                setBackgroundResource(R.drawable.bg_toast)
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
                    setColor(themeColor(R.attr.carToastColor))
                    setStroke((2 * dp).toInt(), themeColor(R.attr.carToastEdge))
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
            glow.edge = areaLeft.toFloat()
            requestLayout()
        }

        private fun themeColor(attr: Int): Int {
            val value = android.util.TypedValue()
            activity.theme.resolveAttribute(attr, value, true)
            return value.data
        }

        fun level(rmsDb: Float) = glow.target(rmsDb)

        fun thinking() = glow.target(-2f)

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
            goal = ((rmsDb + 2f) / 12f).coerceIn(0f, 1f)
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

            val radius = height * (0.16f + 0.20f * level)
            val reach = (14f + 56f * level) * dp
            paint.shader = fills[step] ?: fill(step).also { fills[step] = it }
            canvas.save()
            canvas.translate(edge, height / 2f)
            canvas.scale(reach, radius)
            canvas.drawCircle(0f, 0f, 1f, paint)
            canvas.restore()
            if (running) postInvalidateOnAnimation()
        }

        private fun fill(step: Int): Shader {
            val color = ArgbEvaluator().evaluate(step / (STEPS - 1f), QUIET, LOUD) as Int
            val (r, g, b) = Triple(Color.red(color), Color.green(color), Color.blue(color))
            return RadialGradient(
                0f, 0f, 1f,
                intArrayOf(Color.argb(255, r, g, b), Color.argb(150, r, g, b), Color.argb(0, r, g, b)),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
            )
        }

        private companion object {
            const val STEPS = 16
            val QUIET = 0xFF2F6BFF.toInt()
            val LOUD = 0xFFEAF1FF.toInt()
        }
    }
}
