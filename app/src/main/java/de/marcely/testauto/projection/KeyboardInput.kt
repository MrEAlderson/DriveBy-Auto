package de.marcely.testauto.projection

import android.content.Context
import android.os.SystemClock
import android.text.InputType
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager

/**
 * The phone's keyboard for the text field in a hosted car screen. The field itself lives on the
 * app's own display, which no keyboard can reach, so this invisible view takes the keyboard's
 * input and hands it on as key events ([send]), which the app's focused field takes like any key.
 */
internal class KeyboardInput(context: Context, private val send: (KeyEvent) -> Unit) : View(context) {

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        // Nothing to see; the keyboard only needs something that is focused.
        alpha = 0f
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT
        outAttrs.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return Connection()
    }

    fun show() {
        requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, 0)
    }

    fun hide() {
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
    }

    private inner class Connection : BaseInputConnection(this, false) {
        /** What was typed but not settled yet; it is taken back when the keyboard changes its mind. */
        private var composing = ""

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            replaceComposing(text?.toString().orEmpty())
            return true
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            replaceComposing(text?.toString().orEmpty())
            composing = ""
            return true
        }

        override fun finishComposingText(): Boolean {
            composing = ""
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            if (composing.isNotEmpty()) {
                replaceComposing("")
                composing = ""
            } else {
                repeat(beforeLength) { press(KeyEvent.KEYCODE_DEL) }
            }
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            send(event)
            return true
        }

        override fun performEditorAction(editorAction: Int): Boolean {
            press(KeyEvent.KEYCODE_ENTER)
            return true
        }

        private fun replaceComposing(text: String) {
            repeat(composing.length) { press(KeyEvent.KEYCODE_DEL) }
            type(text)
            composing = text
        }
    }

    private fun press(code: Int) {
        val now = SystemClock.uptimeMillis()
        send(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        send(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }

    /** Characters the key map has keys for go as those keys; any others as the text itself. */
    private fun type(text: String) {
        if (text.isEmpty()) return
        val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray())
        if (events != null) {
            events.forEach(send)
        } else {
            send(KeyEvent(SystemClock.uptimeMillis(), text, KeyCharacterMap.VIRTUAL_KEYBOARD, 0))
        }
    }
}
