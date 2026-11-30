package de.marcely.testauto.carapp

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout

/**
 * Buttons over a map which, as in Android Auto, fade away after a while without a touch and come
 * back with the next one. Gone, they can't be pressed. Where a screen brings other buttons, or
 * none, the old ones fade out and the new ones in, the same way.
 *
 * A touch on something that may open another screen first waits for what comes: faded buttons that
 * screen doesn't have must not flash up on the way.
 */
@SuppressLint("ViewConstructor")
class FadingStrip(context: Context, private val timer: Timer) : LinearLayout(context) {

    /** Until when the buttons show. Shared by the strips that follow each other as a screen is redrawn. */
    class Timer {
        var until = 0L
    }

    /** What the buttons are, to tell other ones from the same ones drawn anew. */
    private var shown: List<Any?> = emptyList()
    /** The buttons to come while those there fade out. */
    private var next: List<View>? = null

    private val fade = Runnable { fadeOut { visibility = View.INVISIBLE } }
    /** Brings the buttons in once it is clear that the touch brought no other screen. */
    private val late = Runnable { reveal() }

    // Faded as a whole it would be drawn aside first, which some graphics drivers flash on.
    override fun hasOverlappingRendering() = false

    // Buttons on their way out take no more taps.
    override fun onInterceptTouchEvent(event: MotionEvent) = next != null

    /** Shows [buttons], which [kinds] describes. */
    fun setButtons(buttons: List<View>, kinds: List<Any?>) {
        val same = kinds == shown
        shown = kinds
        // Here is what the touch led to: these come in the usual way, none where it has none.
        if (!same) removeCallbacks(late)
        when {
            next != null -> next = buttons
            same -> place(buttons)
            !isAttachedToWindow -> place(buttons)
            childCount == 0 -> {
                place(buttons)
                fadeIn()
            }
            else -> {
                next = buttons
                removeCallbacks(fade)
                // Faded away already: nothing to see leave.
                if (visibility != View.VISIBLE) exchange() else fadeOut(::exchange)
            }
        }
    }

    private fun place(buttons: List<View>) {
        removeAllViews()
        buttons.forEachIndexed { i, button ->
            addView(button)
            if (i > 0) (button.layoutParams as LayoutParams).marginStart = (GAP_DP * resources.displayMetrics.density).toInt()
        }
    }

    private fun exchange() {
        place(next ?: return)
        next = null
        fadeIn()
    }

    private fun fadeOut(then: () -> Unit) {
        animate().cancel()
        animate().alpha(0f).setDuration(FADE_MS).withEndAction(then).start()
    }

    /** Brings the buttons in, for as long as they still have to show. */
    private fun fadeIn() {
        removeCallbacks(fade)
        animate().cancel()
        val left = timer.until - SystemClock.uptimeMillis()
        alpha = 0f
        visibility = if (left > 0) View.VISIBLE else View.INVISIBLE
        if (left <= 0) return
        animate().alpha(1f).setDuration(FADE_MS).withEndAction(null).start()
        postDelayed(fade, left)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (timer.until == 0L) timer.until = SystemClock.uptimeMillis() + SHOWN_MS
        val left = timer.until - SystemClock.uptimeMillis()
        alpha = if (left > 0) 1f else 0f
        visibility = if (left > 0) View.VISIBLE else View.INVISIBLE
        if (left > 0) postDelayed(fade, left)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(fade)
        removeCallbacks(late)
        animate().cancel()
        next?.let(::place)
        next = null
        super.onDetachedFromWindow()
    }

    /** The screen was touched, with [mayLeave] on something that may open another screen. */
    private fun onTouched(mayLeave: Boolean) {
        removeCallbacks(late)
        val faded = visibility != View.VISIBLE || alpha < 1f
        if (mayLeave && faded) postDelayed(late, SCREEN_PATIENCE_MS) else reveal()
    }

    private fun reveal() {
        // Changing already: the new buttons come in with the time this touch gave.
        if (next != null) return
        removeCallbacks(fade)
        animate().cancel()
        visibility = View.VISIBLE
        animate().alpha(1f).setDuration(FADE_MS).withEndAction(null).start()
        postDelayed(fade, SHOWN_MS)
    }

    companion object {
        private const val SHOWN_MS = 10_000L
        private const val FADE_MS = 300L
        private const val GAP_DP = 16
        /** How long an app has to bring the screen a tap asked for. */
        private const val SCREEN_PATIENCE_MS = 800L

        /** A touch at ([x], [y]) anywhere on the screen under [root]. */
        fun touched(root: View, timer: Timer, x: Int, y: Int) {
            timer.until = SystemClock.uptimeMillis() + SHOWN_MS
            val mayLeave = tappable(root, x, y, Rect())
            fun visit(view: View) {
                if (view is FadingStrip) view.onTouched(mayLeave)
                else if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
            }
            visit(root)
        }

        /** Whether something that does something on a tap lies at ([x], [y]). Faded buttons don't. */
        private fun tappable(view: View, x: Int, y: Int, bounds: Rect): Boolean {
            if (!view.isShown || !view.getGlobalVisibleRect(bounds) || !bounds.contains(x, y)) return false
            if (view.isClickable && view.hasOnClickListeners()) return true
            return view is ViewGroup && (0 until view.childCount).any { tappable(view.getChildAt(it), x, y, bounds) }
        }
    }
}
