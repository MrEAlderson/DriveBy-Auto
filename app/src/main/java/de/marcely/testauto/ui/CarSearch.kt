package de.marcely.testauto.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import de.marcely.testauto.R
import de.marcely.testauto.voice.dictation.VoiceInput

/**
 * How searching works on every car screen: the bar of `view_search_bar` with live results while
 * typing, dictation, and the user's choice of keyboard or voice ([CarRail.Settings.SearchMode]).
 * One per activity (create it with the activity); [bind] gives a bar its behaviour. What is
 * searched, and what shows the results, is the screen's business.
 */
class CarSearch(private val activity: ComponentActivity) {

    /** The dictation screen is up: the activity under it should keep what it has. */
    var isDictating = false
        private set

    /** Listening with the car screen's own look, before the recognizer's screen is asked for. */
    val voiceInput = VoiceInput(activity)

    /**
     * Names the screen shows (titles, artists ...), asked for when listening starts: the
     * recognizer then prefers them where they sound like something else.
     */
    var biasProvider: () -> List<String> = { emptyList() }

    private var dictatingFor: Bar? = null
    /** When (uptime) the dictation screen was asked for. */
    private var dictatingSince = 0L

    // Registered by hand: bars come and go, long after the activity has started.
    private val dictation = activity.activityResultRegistry.register(
        "car_search_dictation", ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        isDictating = false
        val bar = dictatingFor ?: return@register
        dictatingFor = null
        val query = result.data?.takeIf { result.resultCode == Activity.RESULT_OK }
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (query == null) {
            // An error, or gone sooner than anyone could have closed it: it never got going.
            val neverStarted = SystemClock.uptimeMillis() - dictatingSince < FAILED_WITHIN_MS
            // Then the next bar shows the keyboard's button from the start.
            if (neverStarted) voiceFailed()
            if (neverStarted || result.resultCode >= Activity.RESULT_FIRST_USER) bar.typeInstead()
            return@register
        }
        // Dictation fills the query and submits it, as in Android Auto.
        bar.field.setText(query)
        bar.cancelTyping()
        bar.onSubmit(query)
    }

    fun bind(view: View) = Bar(view)

    inner class Bar(val view: View) {
        val field: EditText = view.findViewById(R.id.search_field)
        private val mic: ImageButton = view.findViewById(R.id.btn_search_mic)

        /** The query as it is being typed, once typing pauses. */
        var onType: (String) -> Unit = {}
        var onSubmit: (String) -> Unit = {}
        /**
         * Dictation that submits, with the recognizer's other readings of it (surest first): for a
         * screen that can match them against what it has. Where unset, [onSubmit] gets the text.
         */
        var onDictated: ((String, List<String>) -> Unit)? = null

        private val typed = Runnable { onType(field.text.toString()) }

        init {
            prepare()
            // Reaching for the field means typing: the button offers the voice at once, not only
            // once the keyboard is up. The touch itself goes on as usual.
            field.setOnTouchListener { _, event ->
                if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) micButton()
                false
            }
            field.setOnEditorActionListener { _, actionId, event ->
                val enter = actionId == EditorInfo.IME_NULL && event?.keyCode == KeyEvent.KEYCODE_ENTER &&
                    event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_SEARCH || enter) {
                    cancelTyping()
                    hideKeyboard()
                    onSubmit(field.text.toString())
                    true
                } else false
            }
            field.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    // Only what the user does: not a bar being emptied while it is out of sight.
                    if (view.visibility != View.VISIBLE) return
                    cancelTyping()
                    field.postDelayed(typed, TYPING_PAUSE_MS)
                }
            })
        }

        fun cancelTyping() {
            field.removeCallbacks(typed)
        }

        /** Whether a search starts with dictation: the setting says so, and there is something to dictate to. */
        private fun voiceFirst() = CarRail.Settings.searchMode(activity) != CarRail.Settings.SearchMode.TEXT &&
            isVoiceAvailable(activity) && !listeningFailed

        /**
         * Gives the button beside the field its role for the search to come, so that a bar is
         * never seen with one that then changes. Call before the bar shows.
         */
        fun prepare() {
            if (voiceFirst()) keyboardButton() else micButton()
        }

        /**
         * Starts a search the way the settings say. TEXT: the keyboard, with a mic button for
         * dictating. The voice modes: dictation at once, with a button for typing instead.
         * Without voice search on this device, every mode is TEXT.
         */
        fun open() {
            prepare()
            // For VOICE_WHILE_DRIVING we still jump straight into dictation.
            if (voiceFirst()) dictate() else showKeyboard()
        }

        private fun micButton() {
            mic.setImageResource(R.drawable.ic_mic_outline)
            mic.contentDescription = activity.getString(R.string.search_voice)
            mic.setOnClickListener {
                // Asked for by hand: say why the keyboard comes instead.
                if (!dictate()) Toast.makeText(activity, R.string.voice_unavailable, Toast.LENGTH_SHORT).show()
            }
        }

        private fun keyboardButton() {
            mic.setImageResource(R.drawable.ic_keyboard)
            mic.contentDescription = activity.getString(R.string.search_keyboard)
            mic.setOnClickListener {
                micButton()
                showKeyboard()
            }
        }

        /** Dictation didn't work out: on with the keyboard. */
        internal fun typeInstead() {
            micButton()
            // Coming back from another screen, the window can't take the keyboard at once.
            field.postDelayed({ if (field.isShown) showKeyboard() }, KEYBOARD_RETURN_MS)
        }

        private fun showKeyboard() {
            field.requestFocus()
            // Not before the field is on screen.
            field.post { keyboard().showSoftInput(field, 0) }
        }

        fun hideKeyboard() {
            keyboard().hideSoftInputFromWindow(field.windowToken, 0)
        }

        private fun keyboard() = activity.getSystemService(InputMethodManager::class.java)

        /** False if there is no voice search to start; the keyboard is up then. */
        fun dictate(): Boolean {
            // Our own screen first, in Android Auto's style; the recognizer's own where there is none.
            // The button offers the keyboard only while listening; once that is over (a result,
            // nothing heard, a cancel) it is the voice button again.
            keyboardButton()
            voiceInput.biasing = biasProvider()
            if (voiceInput.start(
                    onResult = { query ->
                        // Dictation fills the query and submits it, as in Android Auto.
                        val others = voiceInput.lastAlternatives
                        field.setText(query)
                        cancelTyping()
                        onDictated?.invoke(query, others) ?: onSubmit(query)
                    },
                    onEnd = { failed ->
                        micButton()
                        if (failed) typeInstead()
                    },
                )
            ) return true
            micButton()
            if (intentAvailable(activity)) {
                try {
                    dictatingFor = this
                    isDictating = true
                    dictatingSince = SystemClock.uptimeMillis()
                    dictation.launch(speechIntent())
                    return true
                } catch (_: ActivityNotFoundException) {
                    voiceFailed()
                } catch (_: SecurityException) {
                    voiceFailed()
                }
                dictatingFor = null
                isDictating = false
            }
            micButton()
            showKeyboard()
            return false
        }
    }

    companion object {
        private const val TYPING_PAUSE_MS = 300L
        private const val FAILED_WITHIN_MS = 700L
        private const val KEYBOARD_RETURN_MS = 250L

        /** The recognizer that is listed turned out not to start. */
        private var broken = false

        /**
         * The last listening failed (not merely heard nothing). A search then opens with the
         * keyboard, not with a listening that fails the same way: that one's failure would open
         * the search, which would listen again. A listening that works clears it.
         */
        @Volatile var listeningFailed = false

        fun speechIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)

        /** Whether the phone has a voice search to open, as far as can be told without opening it. */
        fun isVoiceAvailable(ctx: Context) =
            (CarRail.Settings.voiceStyle(ctx) && SpeechRecognizer.isRecognitionAvailable(ctx)) || intentAvailable(ctx)

        /** Whether the recognizer's own screen can be opened. */
        fun intentAvailable(ctx: Context) = !broken &&
            ctx.packageManager.resolveActivity(speechIntent(), PackageManager.MATCH_DEFAULT_ONLY) != null

        /** Opening it failed: not offered first again while this process lives. */
        fun voiceFailed() {
            broken = true
        }
    }
}
