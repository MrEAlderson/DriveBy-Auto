package de.marcely.testauto

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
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

    private var dictatingFor: Bar? = null

    // Registered by hand: bars come and go, long after the activity has started.
    private val dictation = activity.activityResultRegistry.register(
        "car_search_dictation", ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        isDictating = false
        val bar = dictatingFor ?: return@register
        dictatingFor = null
        val query = result.data?.takeIf { result.resultCode == Activity.RESULT_OK }
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return@register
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

        private val typed = Runnable { onType(field.text.toString()) }

        init {
            mic.setOnClickListener { dictate() }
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

        /**
         * Starts a search the way the settings say. TEXT: the keyboard, with a mic button for
         * dictating. The voice modes: dictation at once, with a button for typing instead.
         */
        fun open() {
            if (CarRail.Settings.searchMode(activity) == CarRail.Settings.SearchMode.TEXT) {
                micButton()
                showKeyboard()
            } else {
                mic.setImageResource(R.drawable.ic_keyboard)
                mic.setOnClickListener {
                    micButton()
                    showKeyboard()
                }
                // For VOICE_WHILE_DRIVING we still jump straight into dictation.
                dictate()
            }
        }

        private fun micButton() {
            mic.setImageResource(R.drawable.ic_mic)
            mic.setOnClickListener { dictate() }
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

        fun dictate() {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            try {
                dictatingFor = this
                isDictating = true
                dictation.launch(intent)
            } catch (_: ActivityNotFoundException) {
                isDictating = false
                Toast.makeText(activity, R.string.voice_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private companion object {
        const val TYPING_PAUSE_MS = 300L
    }
}
