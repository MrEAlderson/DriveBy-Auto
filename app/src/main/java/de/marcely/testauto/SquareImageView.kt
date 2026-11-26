package de.marcely.testauto

import android.content.Context
import android.graphics.Outline
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.min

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
