package de.marcely.testauto.assistant

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession

/**
 * One call of the assistant. It has no window of its own: the Android Auto style screen is an
 * activity ([AssistantActivity]), so that it can be shown on any display, and this session only
 * starts it and steps aside.
 */
class CarAssistSession(context: Context) : VoiceInteractionSession(context) {
    private val main = Handler(Looper.getMainLooper())
    private val stepAside = Runnable { hide() }

    /**
     * Without the window that sessions have by default. It would take the focus for a moment, and
     * the navigation bar with it; and the system would report the assistant as shown only once
     * that window has drawn.
     */
    override fun onCreate() {
        super.onCreate()
        setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        AssistantController.invoke(context, showFlags)
        // Not at once: hiding a new session drops the report that it was shown, which goes out
        // after this. Whoever called the assistant would take it for failed after a few seconds,
        // and may call it again.
        main.removeCallbacks(stepAside)
        main.postDelayed(stepAside, STEP_ASIDE_MS)
    }

    override fun onDestroy() {
        main.removeCallbacks(stepAside)
        super.onDestroy()
    }

    private companion object {
        const val STEP_ASIDE_MS = 500L
    }
}
