package de.marcely.testauto.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.min
import de.marcely.testauto.R

/**
 * Square artwork view with Android Auto's rounded (or circular) clipping. Square side: the width
 * when that is fixed, otherwise the height (capped by the available width).
 */
class SquareImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : AppCompatImageView(context, attrs) {

    var cornerRadius = 0f
        set(value) { field = value; invalidateOutline() }
    var circle = false
        set(value) { field = value; invalidateOutline() }

    init {
        context.obtainStyledAttributes(attrs, R.styleable.SquareImageView).apply {
            cornerRadius = getDimension(R.styleable.SquareImageView_cornerRadius, 0f)
            circle = getBoolean(R.styleable.SquareImageView_circle, false)
            recycle()
        }
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val r = if (circle) min(view.width, view.height) / 2f else cornerRadius
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
        clipToOutline = true
    }

    /**
     * Outline clipping only happens when the GPU draws. Drawn into a bitmap (the browser's
     * picture behind the search sheet) the corners have to be cut here.
     */
    override fun draw(canvas: Canvas) {
        val r = if (circle) min(width, height) / 2f else cornerRadius
        if (canvas.isHardwareAccelerated || r <= 0f) {
            super.draw(canvas)
            return
        }
        val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        super.draw(canvas)
        // Erases what lies outside the rounded shape, with smooth edges (a path clip has none).
        val outside = Path().apply {
            addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, Path.Direction.CW)
            fillType = Path.FillType.INVERSE_WINDING
        }
        canvas.drawPath(outside, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        })
        canvas.restoreToCount(layer)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wMode = MeasureSpec.getMode(widthMeasureSpec)
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val s = when {
            wMode == MeasureSpec.EXACTLY && hMode == MeasureSpec.EXACTLY -> min(w, h)
            wMode == MeasureSpec.EXACTLY -> w
            hMode == MeasureSpec.EXACTLY -> if (wMode == MeasureSpec.AT_MOST) min(w, h) else h
            else -> { super.onMeasure(widthMeasureSpec, heightMeasureSpec); min(measuredWidth, measuredHeight) }
        }
        setMeasuredDimension(s, s)
    }
}
