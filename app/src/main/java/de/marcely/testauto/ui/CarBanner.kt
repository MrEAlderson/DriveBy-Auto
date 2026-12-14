package de.marcely.testauto.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.TextView
import androidx.core.view.isVisible
import kotlin.math.abs
import kotlin.math.max

/**
 * A car screen's transient message at the bottom (Android Auto's toast), in [view]. It can be
 * swiped away, down or to either side.
 */
class CarBanner(private val view: TextView) {
    private val density = view.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(view.context).scaledTouchSlop
    private val hide = Runnable { leave(0f, offset()) }
    /** How long the one showing is to stay. */
    private var stayMs = 0L
    private var held = false
    private var downX = 0f
    private var downY = 0f
    private var sideways = false
    private var dragging = false

    init {
        listenForSwipes()
    }

    fun show(text: CharSequence, durationMs: Long) {
        view.removeCallbacks(hide)
        view.text = text
        stayMs = durationMs + EXTRA_MS
        // Under a finger it only changes its words; letting go starts the time.
        if (held) return
        view.animate().cancel()
        // One that is up already just changes its words.
        if (!view.isVisible) {
            view.alpha = 0f
            view.translationX = 0f
            view.translationY = offset()
            view.isVisible = true
        }
        comeBack()
        view.postDelayed(hide, stayMs)
    }

    private fun comeBack() {
        view.animate().alpha(1f).translationX(0f).translationY(0f).setDuration(220)
            .setInterpolator(CarMotion.EMPHASIZED).withEndAction(null).start()
    }

    private fun leave(x: Float, y: Float) {
        view.animate().alpha(0f).translationX(x).translationY(y).setDuration(200)
            .withEndAction { view.isVisible = false }.start()
    }

    /** Works in screen coordinates: the view moves under the finger. */
    @SuppressLint("ClickableViewAccessibility")
    private fun listenForSwipes() = view.setOnTouchListener { _, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                held = true
                dragging = false
                downX = ev.rawX - view.translationX
                downY = ev.rawY - view.translationY
                view.removeCallbacks(hide)
                view.animate().cancel()
                view.alpha = 1f
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (!dragging && (abs(dx) > slop || dy > slop)) {
                    dragging = true
                    sideways = abs(dx) > abs(dy)
                }
                if (dragging) {
                    // Along one axis only, and never upwards: there is nowhere to go.
                    view.translationX = if (sideways) dx else 0f
                    view.translationY = if (sideways) 0f else max(0f, dy)
                    val gone = if (sideways) abs(dx) / view.width else max(0f, dy) / view.height
                    view.alpha = 1f - 0.5f * gone.coerceIn(0f, 1f)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                held = false
                val x = view.translationX
                val y = view.translationY
                val far = abs(x) > SWIPE_SIDE_DP * density || y > SWIPE_DOWN_DP * density
                if (far && ev.actionMasked == MotionEvent.ACTION_UP) {
                    leave(x + if (x == 0f) 0f else if (x > 0) view.width / 2f else -view.width / 2f,
                        if (y > 0f) y + view.height else 0f)
                } else {
                    comeBack()
                    view.postDelayed(hide, stayMs)
                }
            }
        }
        true
    }

    private fun offset() = 16 * density

    private companion object {
        /** On top of what a caller asks for: a driver looks over only now and then. */
        const val EXTRA_MS = 1500L
        const val SWIPE_SIDE_DP = 80f
        const val SWIPE_DOWN_DP = 32f
    }
}
