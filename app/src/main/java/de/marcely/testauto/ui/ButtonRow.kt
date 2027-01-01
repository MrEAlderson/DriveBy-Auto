package de.marcely.testauto.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.widget.LinearLayout
import androidx.core.view.children
import androidx.core.view.isGone

/**
 * Buttons side by side, or one below the other where they don't fit: how long their labels are
 * depends on the language. Keeps the distance between them itself.
 */
class ButtonRow @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    /** Never side by side, however much room there is. */
    var stacked = false
        set(value) {
            field = value
            requestLayout()
        }

    init {
        gravity = Gravity.CENTER
        showDividers = SHOW_DIVIDER_MIDDLE
        arrange(HORIZONTAL)
    }

    private fun arrange(direction: Int) {
        orientation = direction
        val gap = gap(direction)
        dividerDrawable = GradientDrawable().apply { setSize(gap, gap) }
    }

    private fun gap(direction: Int) =
        ((if (direction == HORIZONTAL) 12 else 4) * resources.displayMetrics.density).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val direction = if (stacked || !fits(widthMeasureSpec)) VERTICAL else HORIZONTAL
        if (direction != orientation) arrange(direction)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun fits(widthMeasureSpec: Int): Boolean {
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) return true
        val shown = children.filterNot { it.isGone }.toList()
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val needed = shown.sumOf { it.measure(free, free); it.measuredWidth } + gap(HORIZONTAL) * (shown.size - 1)
        return needed <= MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
    }
}
