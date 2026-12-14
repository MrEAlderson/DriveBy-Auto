package de.marcely.testauto.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock

/**
 * Loading skeleton for artwork that has not arrived yet: a flat surface with a soft highlight
 * sweeping diagonally across it. Every instance derives its phase from the same clock, so a grid of
 * loading tiles shimmers in sync. Rounded corners come from the hosting view's outline clip.
 */
class SkeletonDrawable(
    /** With a [barHeight], only a rounded bar this share of the width: it stands for a line of text. */
    private val barWidth: Float = 1f,
    private val barHeight: Float = 0f,
    /** The line the bar is centred in, at the bottom of the bounds. */
    private val lineHeight: Float = 0f,
) : Drawable() {
    private val bar = Path()
    private val base = Paint().apply { color = BASE }
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()
    private var gradientWidth = 0

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val saved = canvas.save()
        if (barHeight > 0f) {
            val top = b.bottom - (lineHeight + barHeight) / 2
            bar.rewind()
            bar.addRoundRect(b.left.toFloat(), top, b.left + b.width() * barWidth, top + barHeight,
                barHeight / 2, barHeight / 2, Path.Direction.CW)
            canvas.clipPath(bar)
        }
        canvas.drawRect(b, base)
        val w = b.width()
        if (w != gradientWidth) {
            gradientWidth = w
            shine.shader = LinearGradient(
                0f, 0f, w.toFloat(), 0f,
                intArrayOf(0, HIGHLIGHT, 0), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
            )
        }
        // Sweep the band from fully left of the tile to fully right of it, tilted like the light hits.
        val t = (SystemClock.uptimeMillis() % PERIOD_MS) / PERIOD_MS.toFloat()
        val span = w + b.height()
        matrix.setRotate(20f)
        matrix.postTranslate(b.left - w + t * (span + w), b.top.toFloat())
        shine.shader.setLocalMatrix(matrix)
        canvas.drawRect(b, shine)
        canvas.restoreToCount(saved)
        // Keep animating for as long as a view is showing us (callback is cleared once replaced).
        invalidateSelf()
    }

    override fun setAlpha(alpha: Int) {
        base.alpha = alpha
        shine.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        base.colorFilter = colorFilter
        shine.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        const val BASE = 0xFF2A2B2E.toInt()
        private const val HIGHLIGHT = 0x12FFFFFF
        private const val PERIOD_MS = 1400L
    }
}
