package de.marcely.testauto.carapp

import android.annotation.SuppressLint
import android.content.Context
import android.text.Layout
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A screen's top bar: the way back, [title], then the buttons. Where there are [wraps] and the
 * buttons leave too little room to show the whole title, it moves to a line of its own below
 * them, and the bar grows by that line.
 *
 * @param barHeight the height of the row with the buttons.
 */
@SuppressLint("ViewConstructor")
class TitleHeader(context: Context, private val title: TextView, private val barHeight: Int, private val wraps: Boolean) :
    LinearLayout(context) {

    private var below = false
    private val density = resources.displayMetrics.density
    /** Lines the title up with the text of the page under it. */
    private val titleStart = (30 * density).toInt()
    private val titleEnd = (16 * density).toInt()
    /** The line moves up into the room the buttons leave under themselves. */
    private val overlap = (6 * density).toInt()
    private val gapBelow = (8 * density).toInt()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(barHeight, MeasureSpec.EXACTLY))
        val room = title.measuredWidth - title.paddingLeft - title.paddingRight
        below = wraps && Layout.getDesiredWidth(title.text, title.paint) > room
        val height = if (below) barHeight - overlap + title.measuredHeight + gapBelow else barHeight
        // The page takes the bar's height from here when it places things around it.
        layoutParams?.height = height
        setMeasuredDimension(measuredWidth, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // As one row: where the title moves below, its place in the row keeps the buttons at the end.
        super.onLayout(changed, l, t, r, t + barHeight)
        if (!below) return
        val lineHeight = title.measuredHeight
        val width = (r - l - titleStart - titleEnd).coerceAtLeast(0)
        title.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(lineHeight, MeasureSpec.EXACTLY),
        )
        val top = barHeight - overlap
        title.layout(titleStart, top, titleStart + width, top + lineHeight)
    }
}
