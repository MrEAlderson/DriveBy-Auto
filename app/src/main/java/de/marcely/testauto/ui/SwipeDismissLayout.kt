package de.marcely.testauto.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A panel that follows a downward drag and closes when it is dragged far enough or flung. Touches
 * stay with the children until the drag is clearly vertical (taps, sideways swipes and the seek
 * bar keep working).
 *
 * Against closing by accident: a drag that starts on a list which isn't at its top only ever
 * scrolls it, a flick has to cover some distance too, and flicking back up always cancels. A tick
 * is felt at the point from which letting go closes.
 */
class SwipeDismissLayout @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    /** Asked when a touch starts. */
    var canDismiss: () -> Boolean = { false }
    /** Whether a list under the finger that isn't at its top keeps the drag; asked with [canDismiss]. */
    var scrollingBlocks: () -> Boolean = { true }
    /** The drag ended past the threshold; [target] is still at its dragged position. */
    var onDismiss: () -> Unit = {}
    /** What the drag moves: this panel, or one of its children. */
    var target: () -> View? = { this }
    var onDragStart: () -> Unit = {}
    /** A drag that didn't close anything is over, with [target] back in its place. */
    var onDragCancelled: () -> Unit = {}

    /** Whether the finger or the way back currently holds [target]. */
    var isBusy = false
        private set

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var slop = touchSlop
    private val flingVelocity = 800 * density
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var rejected = true
    private var armed = false
    private var velocity: VelocityTracker? = null
    private var dragged: View? = null
    /** Downward speed (px/s) the last drag was let go with. */
    private var releaseVelocity = 0f

    override fun onInterceptTouchEvent(ev: MotionEvent) = track(ev)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val wasDragging = dragging
        track(ev)
        // While it can be swiped, an otherwise unclaimed touch (a header) must stay with us.
        return if (wasDragging || dragging || !rejected) true else super.onTouchEvent(ev)
    }

    /** Works in screen coordinates: the view moves under the finger. */
    private fun track(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            // Reaches us twice when no child takes it; both are the same gesture start.
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                dragging = false
                armed = false
                val scrolling = scrollable(this, ev.x, ev.y)
                rejected = !canDismiss() || (scrollingBlocks() && scrolling?.canScrollVertically(-1) == true)
                // A list claims the drag at the touch slop, so we must not wait longer than it
                // does. Elsewhere a little more is asked for, against taps that slide.
                slop = if (scrolling != null) touchSlop else touchSlop * 1.5f
                velocity?.recycle()
                velocity = VelocityTracker.obtain()
                addVelocity(ev)
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (!dragging) rejected = true
            MotionEvent.ACTION_MOVE -> {
                addVelocity(ev)
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (!dragging && !rejected) {
                    if (dy > slop && dy > 1.5f * abs(dx)) {
                        // Ends a way back still under way, which may change what there is to drag.
                        target()?.animate()?.cancel()
                        val view = target() ?: return false
                        dragging = true
                        isBusy = true
                        dragged = view
                        // Moved and dimmed as one picture, instead of being redrawn every frame.
                        view.setLayerType(LAYER_TYPE_HARDWARE, null)
                        downY = ev.rawY
                        view.alpha = 1f
                        isPressed = false
                        parent?.requestDisallowInterceptTouchEvent(true)
                        onDragStart()
                        return true
                    }
                    if (abs(dx) > slop || dy < -slop) rejected = true
                }
                if (dragging) dragged?.let { follow(it, max(0f, dy)) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    addVelocity(ev)
                    velocity?.computeCurrentVelocity(1000)
                    val v = velocity?.yVelocity ?: 0f
                    val y = dragged?.translationY ?: 0f
                    val flung = v > flingVelocity && y > FLING_TRAVEL_DP * density
                    val close = ev.actionMasked == MotionEvent.ACTION_UP && (flung || (armed && v > -flingVelocity / 2))
                    releaseVelocity = max(0f, v)
                    if (close) {
                        isBusy = false
                        dragged?.setLayerType(LAYER_TYPE_NONE, null)
                        onDismiss()
                    } else {
                        settle()
                    }
                }
                dragging = false
                rejected = true
                velocity?.recycle()
                velocity = null
            }
        }
        return dragging
    }

    private fun threshold(view: View) = min(view.height * CLOSE_FRACTION, CLOSE_MAX_DP * density)

    private fun follow(view: View, y: Float) {
        view.translationY = y
        // It dims a little on the way out.
        view.alpha = 1f - 0.35f * (y / max(1, view.height)).coerceIn(0f, 1f)
        val past = y > threshold(view)
        if (past != armed) {
            armed = past
            if (past) performHapticFeedback(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) HapticFeedbackConstants.CONTEXT_CLICK
                else HapticFeedbackConstants.VIRTUAL_KEY)
        }
    }

    /** Back to its resting place. */
    fun settle() {
        val view = dragged ?: this
        isBusy = true
        view.animate().translationY(0f).alpha(1f).setStartDelay(0).setDuration(220)
            .setInterpolator(PathInterpolator(0.05f, 0.7f, 0.1f, 1f))
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    view.animate().setListener(null)
                    view.setLayerType(LAYER_TYPE_NONE, null)
                    isBusy = false
                    onDragCancelled()
                }
            }).start()
    }

    /**
     * Sends the dragged [view] out through the bottom, carrying on at the speed it was let go
     * with, then runs [end].
     */
    fun flingAway(view: View, end: () -> Unit) {
        val distance = max(0f, view.height - view.translationY)
        val speed = max(releaseVelocity, MIN_EXIT_DP_PER_S * density)
        val time = (distance / speed * 1000 * 1.5f).toLong().coerceIn(90, 200)
        val from = view.translationY
        val fromAlpha = view.alpha
        view.setLayerType(LAYER_TYPE_HARDWARE, null)
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = time
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                view.translationY = from + distance * t
                view.alpha = fromAlpha * (1f - t)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    view.setLayerType(LAYER_TYPE_NONE, null)
                    end()
                }
            })
            start()
        }
    }

    /** The innermost vertically scrolling view at [x], [y] of [view], scrolled or not. */
    private fun scrollable(view: View, x: Float, y: Float): View? {
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(i)
                if (child.visibility != VISIBLE) continue
                val cx = x + view.scrollX - child.left - child.translationX
                val cy = y + view.scrollY - child.top - child.translationY
                if (cx >= 0 && cy >= 0 && cx < child.width && cy < child.height) {
                    scrollable(child, cx, cy)?.let { return it }
                }
            }
        }
        return view.takeIf { it !== this && (it.canScrollVertically(-1) || it.canScrollVertically(1)) }
    }

    private fun addVelocity(ev: MotionEvent) {
        val e = MotionEvent.obtain(ev)
        e.setLocation(ev.rawX, ev.rawY)
        velocity?.addMovement(e)
        e.recycle()
    }

    private companion object {
        /** Let go beyond this share of the height (but never more than [CLOSE_MAX_DP]) to close. */
        const val CLOSE_FRACTION = 0.25f
        const val CLOSE_MAX_DP = 170f
        const val FLING_TRAVEL_DP = 64f
        const val MIN_EXIT_DP_PER_S = 2400f
    }
}
