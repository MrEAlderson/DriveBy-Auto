package de.marcely.testauto.media

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import android.view.animation.PathInterpolator

/**
 * The picture behind the playback view. It changes by a slow dissolve, so that nothing there
 * catches the driver's eye:
 * - The old picture stays, fully opaque, while the new one comes in over it. The panel colour
 *   never shows through in between, so the brightness doesn't dip.
 * - A change that arrives during a dissolve waits for it to end, so that nothing jumps. Of
 *   several (skipping through tracks) only the latest is shown.
 * - A picture that is already showing is left alone, however often the app sends it again.
 * - It only goes away once there has been no picture for a while.
 *
 * Each picture is cropped to fill the view on its own, whatever its shape.
 */
class BackdropView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private var shown: Bitmap? = null
    /** Coming in over [shown]; null while fading out to nothing, and at rest. */
    private var incoming: Bitmap? = null
    private var fade: ValueAnimator? = null
    private var progress = 0f
    /** What was asked for last: where the view is heading. */
    private var wanted: Bitmap? = null

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val src = Rect()
    private val dst = Rect()
    private val clear = Runnable { change(null) }
    private var clearPending = false

    /** Shows [bitmap]; null for a track without a picture. */
    fun show(bitmap: Bitmap?) {
        if (bitmap == null) {
            // The next picture is often just late. The wait isn't started over by asking again.
            if (!clearPending && wanted != null) {
                clearPending = true
                postDelayed(clear, CLEAR_DELAY_MS)
            }
            return
        }
        cancelClear()
        change(bitmap)
    }

    private fun cancelClear() {
        removeCallbacks(clear)
        clearPending = false
    }

    /**
     * Lint objects to [same] here: [Bitmap.sameAs] is meant for a worker thread, as it may read
     * every pixel. But this runs on the UI thread and needs the answer before anything changes.
     */
    @SuppressLint("ThreadConstraint")
    private fun change(next: Bitmap?) {
        clearPending = false
        if (same(wanted, next)) return
        wanted = next
        // Otherwise its end takes it from there.
        if (fade == null) step()
    }

    /** Starts the way from what is showing to [wanted]. */
    private fun step() {
        if (shown === wanted) return
        // Nobody watching: there is nothing to dissolve.
        if (!isShown) {
            settle()
            return
        }
        incoming = wanted
        progress = 0f
        val target = wanted
        fade = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FADE_MS
            interpolator = EASE
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    fade = null
                    incoming = null
                    shown = target
                    invalidate()
                    step()
                }
            })
        }
        // Only started once it is in [fade], which its end clears.
        fade?.start()
    }

    /** Goes straight to [wanted]. */
    private fun settle() {
        fade?.cancel()
        fade = null
        incoming = null
        shown = wanted
        invalidate()
    }

    /** Apps hand over a new copy of the same picture with every metadata update. */
    private fun same(a: Bitmap?, b: Bitmap?): Boolean =
        a === b || (a != null && b != null && try { a.sameAs(b) } catch (_: Exception) { false })

    override fun onDraw(canvas: Canvas) {
        val next = incoming
        val fading = fade != null
        // Fading out to nothing is the one case where the old picture itself gets thinner.
        shown?.let { draw(canvas, it, if (fading && next == null) 1f - progress else 1f) }
        next?.let { draw(canvas, it, progress) }
    }

    private fun draw(canvas: Canvas, bitmap: Bitmap, alpha: Float) {
        if (bitmap.isRecycled || width == 0 || height == 0) return
        val scale = maxOf(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
        val w = (width / scale).toInt().coerceIn(1, bitmap.width)
        val h = (height / scale).toInt().coerceIn(1, bitmap.height)
        val left = (bitmap.width - w) / 2
        val top = (bitmap.height - h) / 2
        src.set(left, top, left + w, top + h)
        dst.set(0, 0, width, height)
        paint.alpha = (alpha * 255).toInt().coerceIn(0, 255)
        canvas.drawBitmap(bitmap, src, dst, paint)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible && fade != null) settle()
    }

    private companion object {
        /** Long enough to go unnoticed from the corner of the eye. */
        const val FADE_MS = 900L
        const val CLEAR_DELAY_MS = 2500L
        val EASE = PathInterpolator(0.4f, 0f, 0.6f, 1f)
    }
}
