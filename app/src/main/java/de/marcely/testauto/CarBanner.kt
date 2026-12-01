package de.marcely.testauto

import android.widget.TextView
import androidx.core.view.isVisible

/** A car screen's transient message at the bottom (Android Auto's toast), in [view]. */
class CarBanner(private val view: TextView) {
    private val hide = Runnable {
        view.animate().alpha(0f).translationY(offset()).setDuration(200).withEndAction { view.isVisible = false }.start()
    }

    fun show(text: CharSequence, durationMs: Long) {
        view.removeCallbacks(hide)
        view.animate().cancel()
        view.text = text
        // One that is up already just changes its words.
        if (!view.isVisible) {
            view.alpha = 0f
            view.translationY = offset()
            view.isVisible = true
        }
        view.animate().alpha(1f).translationY(0f).setDuration(220).setInterpolator(CarMotion.EMPHASIZED)
            .withEndAction(null).start()
        view.postDelayed(hide, durationMs + EXTRA_MS)
    }

    private fun offset() = 16 * view.resources.displayMetrics.density

    private companion object {
        /** On top of what a caller asks for: a driver looks over only now and then. */
        const val EXTRA_MS = 1500L
    }
}
