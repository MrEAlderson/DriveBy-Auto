package de.marcely.testauto

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.max

/**
 * A panel that follows a downward drag and closes when it is dragged far enough or flung. Touches
 * stay with the children until the drag is clearly vertical (taps, sideways swipes and the seek
 * bar keep working).
 */
class SwipeDismissLayout @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    /** Asked when a touch starts. */
    var canDismiss: () -> Boolean = { false }
    /** The drag ended past the threshold; the panel is still at its dragged position. */
    var onDismiss: () -> Unit = {}

    private val slop = ViewConfiguration.get(context).scaledTouchSlop * 1.5f
    private val flingVelocity = 600 * resources.displayMetrics.density
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var rejected = true
    private var velocity: VelocityTracker? = null

    override fun onInterceptTouchEvent(ev: MotionEvent) = track(ev)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val wasDragging = dragging
        track(ev)
        return if (wasDragging || dragging) true else super.onTouchEvent(ev)
    }

    /** Works in screen coordinates: the view moves under the finger. */
    private fun track(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            // Reaches us twice when no child takes it; both are the same gesture start.
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                dragging = false
                rejected = !canDismiss()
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
                        dragging = true
                        downY = ev.rawY
                        animate().cancel()
                        alpha = 1f
                        isPressed = false
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                    if (abs(dx) > slop || dy < -slop) rejected = true
                }
                if (dragging) translationY = max(0f, dy)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    addVelocity(ev)
                    velocity?.computeCurrentVelocity(1000)
                    val v = velocity?.yVelocity ?: 0f
                    val close = ev.actionMasked == MotionEvent.ACTION_UP &&
                        (v > flingVelocity || (translationY > height * CLOSE_FRACTION && v > -flingVelocity))
                    if (close) onDismiss() else settle()
                }
                dragging = false
                rejected = true
                velocity?.recycle()
                velocity = null
            }
        }
        return dragging
    }

    /** Back to its resting place. */
    fun settle() {
        animate().translationY(0f).setDuration(250).setInterpolator(PathInterpolator(0.05f, 0.7f, 0.1f, 1f)).start()
    }

    private fun addVelocity(ev: MotionEvent) {
        val e = MotionEvent.obtain(ev)
        e.setLocation(ev.rawX, ev.rawY)
        velocity?.addMovement(e)
        e.recycle()
    }

    private companion object {
        const val CLOSE_FRACTION = 0.25f
    }
}
