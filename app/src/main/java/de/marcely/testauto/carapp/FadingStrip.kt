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
 * back with the next one. Gone, they can't be pressed. Where a screen brings other buttons, only
 * the places whose button differs change: one dissolves into the other, and a place gained or
 * lost fades in or out. The strip is held at its end, so places count from there.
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

    /** Called when the strip starts or stops covering what lies under it. */
    var onCoverChanged: (() -> Unit)? = null
    /** Whether it has buttons, seen or faded away. */
    val hasButtons get() = shown.isNotEmpty()
    /** Whether its buttons are on screen. */
    val covers get() = hasButtons && visibility == View.VISIBLE

    /** A button to show: its [view], what it [looks] like, and what a tap on it does. */
    class Button(val view: View, val looks: Any, val onClick: () -> Unit)

    /** What is on screen. */
    private var shown: List<Button> = emptyList()
    /** What the latest screen asked for, to tell whether another one asks for something else. */
    private var asked: List<Any> = emptyList()
    /** Buttons on their way out, drawn over the strip's parent where they were. */
    private val leaving = ArrayList<View>()

    private val fade = Runnable {
        fadeOut {
            visibility = View.INVISIBLE
            onCoverChanged?.invoke()
        }
    }
    /** Brings the buttons in once it is clear that the touch brought no other screen. */
    private val late = Runnable { reveal() }

    // Faded as a whole it would be drawn aside first, which some graphics drivers flash on.
    override fun hasOverlappingRendering() = false

    /** Shows [buttons]. One that looks like the one in its place stays, and does what the new one does. */
    fun setButtons(buttons: List<Button>) {
        val looks = buttons.map { it.looks }
        val same = looks == asked
        asked = looks
        // Here is what the touch led to: these come in the usual way, none where it has none.
        if (!same) removeCallbacks(late)
        val coming = buttons.mapIndexed { i, wanted ->
            val old = shown.getOrNull(shown.size - buttons.size + i)?.takeIf { it.looks == wanted.looks }
            if (old == null) wanted else {
                if (old.view.hasOnClickListeners()) old.view.setOnClickListener { wanted.onClick() }
                Button(old.view, wanted.looks, wanted.onClick)
            }
        }
        // Faded away as a whole, there is nothing to see change: it comes back as one.
        val seen = isAttachedToWindow && visibility == View.VISIBLE
        arrange(coming, animate = seen)
        if (!same) onCoverChanged?.invoke()
        if (!seen && !same && isAttachedToWindow && timer.until > SystemClock.uptimeMillis()) fadeIn()
    }

    private fun arrange(buttons: List<Button>, animate: Boolean) {
        val before = shown.map { it.view }
        shown = buttons
        val views = buttons.map { it.view }
        if (views == before) return
        val over = (parent as? ViewGroup)?.overlay
        before.forEachIndexed { i, view ->
            if (view in views) return@forEachIndexed
            if (!animate || over == null) {
                removeView(view)
                return@forEachIndexed
            }
            // Drawn above its successor, which is there in full: fading, it turns into that
            // one without the map showing through between them.
            view.alpha *= alpha
            leaving += view
            // Stays where it is on screen.
            over.add(view)
            view.animate().alpha(0f).setDuration(FADE_MS).withEndAction {
                leaving -= view
                over.remove(view)
            }.start()
        }
        val gap = (GAP_DP * resources.displayMetrics.density).toInt()
        views.forEachIndexed { i, view ->
            if (view.parent !== this) {
                addView(view, i)
                // A place there was no button in: this one fades in.
                if (animate && views.size - i > before.size) {
                    view.alpha = 0f
                    view.animate().alpha(restingAlpha(view)).setDuration(FADE_MS).start()
                }
            } else if (indexOfChild(view) != i) {
                removeView(view)
                addView(view, i)
            }
            val params = view.layoutParams as LayoutParams
            val lead = if (i == 0) 0 else gap
            if (orientation == VERTICAL) params.topMargin = lead else params.marginStart = lead
            view.layoutParams = params
        }
    }

    private fun dropLeaving() {
        val over = (parent as? ViewGroup)?.overlay
        leaving.toList().forEach {
            it.animate().cancel()
            over?.remove(it)
        }
        leaving.clear()
    }

    private fun restingAlpha(view: View) = if (view.isEnabled) 1f else DISABLED_ALPHA

    private fun fadeOut(then: () -> Unit) {
        dropLeaving()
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
        onCoverChanged?.invoke()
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
        dropLeaving()
        shown.forEach {
            it.view.animate().cancel()
            it.view.alpha = restingAlpha(it.view)
        }
        super.onDetachedFromWindow()
    }

    /** The screen was touched, with [mayLeave] on something that may open another screen. */
    private fun onTouched(mayLeave: Boolean) {
        removeCallbacks(late)
        val faded = visibility != View.VISIBLE || alpha < 1f
        if (mayLeave && faded) postDelayed(late, SCREEN_PATIENCE_MS) else reveal()
    }

    private fun reveal() {
        removeCallbacks(fade)
        animate().cancel()
        val appears = visibility != View.VISIBLE
        visibility = View.VISIBLE
        if (appears) onCoverChanged?.invoke()
        animate().alpha(1f).setDuration(FADE_MS).withEndAction(null).start()
        postDelayed(fade, SHOWN_MS)
    }

    companion object {
        private const val SHOWN_MS = 10_000L
        private const val FADE_MS = 300L
        private const val GAP_DP = 13
        /** As [TemplateRenderer] draws a button that can't be pressed. */
        private const val DISABLED_ALPHA = 0.4f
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
