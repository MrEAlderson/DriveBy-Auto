package de.marcely.testauto.media

import android.animation.TimeAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.sin

/**
 * Android Auto's "now playing" indicator: three square-cornered bars that rise and fall
 * continuously while playback runs, as on AA 18.1.
 */
class EqualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF2F2F6.toInt() }
    private val rect = RectF()
    private val corner = resources.displayMetrics.density
    /** Bar heights (0..1) while paused. */
    var idle = floatArrayOf(.55f, .8f, .3f)
        set(value) { field = value; invalidate() }
    /** Gap between bars as a fraction of the width. */
    var gapFraction = 0.08f
        set(value) { field = value; invalidate() }
    /** Seconds of playback animation; drives every bar so motion never jumps or loops visibly. */
    private var time = 0.0

    private val animator = TimeAnimator().apply {
        setTimeListener { _, _, delta -> time += delta / 1000.0; invalidate() }
    }

    var playing = false
        set(value) {
            if (field == value) return
            field = value
            updateAnimation()
            invalidate()
        }

    var color: Int
        get() = paint.color
        set(value) { paint.color = value; invalidate() }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); updateAnimation() }
    override fun onDetachedFromWindow() { animator.cancel(); super.onDetachedFromWindow() }
    override fun onVisibilityAggregated(isVisible: Boolean) { super.onVisibilityAggregated(isVisible); updateAnimation() }

    private fun updateAnimation() {
        if (playing && isAttachedToWindow && isShown) { if (!animator.isStarted) animator.start() } else animator.cancel()
    }

    /** Height (0..1) of bar [i]: two out-of-step waves per bar, so the pattern doesn't repeat. */
    private fun level(i: Int): Float {
        if (!playing) return idle[i]
        val t = time
        val v = sin(t * SPEED[i] + PHASE[i]) * .6 + sin(t * SPEED[i] * 1.73 + PHASE[i] * 2) * .4
        return (MIN + (1 - MIN) * (0.5 + 0.5 * v)).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        // Measured: three wide bars with narrow gaps (bar : gap ~ 3.5 : 1 on the FAB).
        val gap = w * gapFraction
        val bar = (w - 2 * gap) / 3f
        for (i in 0..2) {
            val left = i * (bar + gap)
            rect.set(left, h * (1 - level(i)), left + bar, h)
            canvas.drawRoundRect(rect, corner, corner, paint)
        }
    }

    private companion object {
        const val MIN = .25
        val SPEED = doubleArrayOf(7.1, 9.3, 8.2)
        val PHASE = doubleArrayOf(0.0, 2.1, 4.2)
    }
}
