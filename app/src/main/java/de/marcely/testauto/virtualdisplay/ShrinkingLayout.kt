package de.marcely.testauto.virtualdisplay

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.view.ViewGroup
import kotlin.math.roundToInt

/**
 * Gives [content] at least [minWidth] pixels across: where there are fewer, it is laid out
 * that much larger and shown scaled down, its height with it. For a [VirtualDisplayView], whose
 * display has the view's size, with an app that doesn't fit a narrow one. Touches arrive in
 * [content]'s own pixels.
 */
@SuppressLint("ViewConstructor")
class ShrinkingLayout(context: Context, private val content: View, private val minWidth: Int) : ViewGroup(context) {

    init {
        addView(content)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)
        val scale = if (width > 0) maxOf(1f, minWidth / width.toFloat()) else 1f
        content.measure(
            MeasureSpec.makeMeasureSpec((width * scale).roundToInt(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((height * scale).roundToInt(), MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        content.layout(0, 0, content.measuredWidth, content.measuredHeight)
        val shrink = if (content.measuredWidth > 0) (r - l) / content.measuredWidth.toFloat() else 1f
        content.pivotX = 0f
        content.pivotY = 0f
        content.scaleX = shrink
        content.scaleY = shrink
    }
}
