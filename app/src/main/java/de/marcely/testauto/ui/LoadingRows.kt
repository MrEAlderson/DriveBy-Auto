package de.marcely.testauto.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import de.marcely.testauto.R

/**
 * Stands where entries are still on their way: the shapes of a few rows, with the shimmer pictures
 * have while loading. It keeps moving, so that a wait never looks like a screen that froze.
 *
 * It holds back a moment before easing in, as most entries are there before then. Taking over from
 * another one that was showing, it is there at once: the two look like one.
 */
class LoadingRows @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val d = resources.displayMetrics.density
    private val shapes = Path()
    private val shimmer = SkeletonDrawable().also { it.callback = this }
    /** When (uptime) it starts to show. */
    private var showFrom = 0L

    /** Stands in for a back button and a title instead of rows. */
    var header = false

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) return
        val now = SystemClock.uptimeMillis()
        showFrom = if (now - lastShown < CARRY_ON_MS) now - FADE_MS else now + DELAY_MS
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        shimmer.setBounds(0, 0, w, h)
        shapes.reset()
        fun add(left: Float, top: Float, width: Float, height: Float, radius: Float) {
            val from = if (layoutDirection == LAYOUT_DIRECTION_RTL) w - left - width else left
            shapes.addRoundRect(from, top, from + width, top + height, radius, radius, Path.Direction.CW)
        }
        if (header) {
            val back = 34 * d
            add(23 * d, (h - back) / 2, back, back, back / 2)
            val title = 22 * d
            add(88 * d, (h - title) / 2, (w - 88 * d).coerceAtLeast(0f) * 0.4f, title, title / 2)
            return
        }
        val art = resources.getDimension(R.dimen.list_art)
        val artRadius = resources.getDimension(R.dimen.list_art_radius)
        val row = art + 32 * d
        val start = 24 * d
        val texts = start + art + 20 * d
        val room = (w - texts - start).coerceAtLeast(0f)
        // As many as fit whole, one at least.
        for (i in 0 until (h / row).toInt().coerceIn(1, MAX_ROWS)) {
            val top = i * row + 16 * d
            add(start, top, art, art, artRadius)
            add(texts, top + art * 0.2f, room * if (i % 2 == 0) 0.55f else 0.4f, 14 * d, 7 * d)
            add(texts, top + art * 0.62f, room * if (i % 3 == 0) 0.25f else 0.32f, 12 * d, 6 * d)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val shown = ((now - showFrom) / FADE_MS.toFloat()).coerceIn(0f, 1f)
        if (shown == 0f) {
            postInvalidateOnAnimation()
            return
        }
        lastShown = now
        val saved = canvas.save()
        canvas.clipPath(shapes)
        shimmer.alpha = (shown * 255).toInt()
        // Draws again and again for as long as it is on screen.
        shimmer.draw(canvas)
        canvas.restoreToCount(saved)
        if (shown < 1f) postInvalidateOnAnimation()
    }

    override fun verifyDrawable(who: Drawable) = who === shimmer || super.verifyDrawable(who)

    private companion object {
        const val DELAY_MS = 150L
        const val FADE_MS = 200L
        /** Within this of another one drawing, one takes over from it. */
        const val CARRY_ON_MS = 120L
        const val MAX_ROWS = 6
        /** When any of them was last on screen. */
        var lastShown = 0L
    }
}
