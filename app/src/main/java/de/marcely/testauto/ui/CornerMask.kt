package de.marcely.testauto.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/**
 * Rounds a view's corners by painting over them in [color], and nothing else: no edge, no margin.
 * As a foreground it covers whatever the view shows, moving screens included.
 */
class CornerMask(private val radius: Float, color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val outside = Path()

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        outside.reset()
        outside.addRoundRect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(),
            radius, radius, Path.Direction.CW)
        // Everything in the bounds but the rounded rectangle: the four corners.
        outside.fillType = Path.FillType.INVERSE_EVEN_ODD
    }

    override fun draw(canvas: Canvas) {
        val saved = canvas.save()
        canvas.clipRect(bounds)
        canvas.drawPath(outside, paint)
        canvas.restoreToCount(saved)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
