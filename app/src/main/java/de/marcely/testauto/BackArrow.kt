package de.marcely.testauto

import android.content.res.Configuration
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView

/**
 * The way back in a screen's top bar. A screen that can be dragged down to leave is a window:
 * its button points down, which says how the screen goes, and it has a grab handle at its top
 * ([handle]). Held upright, the button is narrow and leaves the bar to what else is in it.
 */
object BackArrow {
    private const val NARROW_DP = 40
    private const val NARROW_SIDE_DP = 4
    private const val NARROW_ICON_DP = 32

    /**
     * @param dragsDown whether the screen can be dragged down to leave.
     * @param padding the button's icon padding, in pixels, in its square shape.
     */
    fun shape(button: ImageButton, dragsDown: Boolean, padding: Int) {
        val res = button.resources
        val narrow = dragsDown && res.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val density = res.displayMetrics.density
        // As high as ever, to still be easy to hit.
        val touch = res.getDimensionPixelSize(R.dimen.touch)
        button.setImageResource(if (dragsDown) R.drawable.ic_sheet_close else R.drawable.ic_back)
        button.scaleType = ImageView.ScaleType.FIT_CENTER
        // Before the padding, which a background may bring along. A narrow button has no room for a disc.
        button.setBackgroundResource(if (dragsDown && !narrow) R.drawable.bg_sheet_close else R.drawable.bg_round_button)
        if (narrow) {
            val side = (NARROW_SIDE_DP * density).toInt()
            val ends = ((touch - NARROW_ICON_DP * density) / 2).toInt().coerceAtLeast(0)
            button.setPadding(side, ends, side, ends)
        } else button.setPadding(padding, padding, padding, padding)
        val width = if (narrow) (NARROW_DP * density).toInt() else touch
        button.layoutParams?.let { button.layoutParams = it.apply { this.width = width; height = touch } }
    }

    /** Draws the grab handle over [screen]'s top, or takes it away. */
    fun handle(screen: View, dragsDown: Boolean) {
        screen.foreground = if (dragsDown) screen.context.getDrawable(R.drawable.fg_sheet_handle) else null
    }
}
