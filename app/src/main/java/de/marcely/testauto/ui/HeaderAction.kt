package de.marcely.testauto.ui

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import de.marcely.testauto.R

/** A button in a screen's top bar; [bindIcon] loads its icon, if it has one. */
class HeaderAction(
    val title: CharSequence?,
    val bindIcon: ((ImageView) -> Unit)?,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
) {
    /** Android Auto 18's outlined header button: a pill with a label, a circle without. */
    fun createView(ctx: Context, iconOnly: Boolean = false): View {
        val res = ctx.resources
        val d = res.displayMetrics.density
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        val action = this
        return LinearLayout(ctx).apply {
            gravity = Gravity.CENTER
            background = ctx.getDrawable(R.drawable.bg_outline_pill)
            contentDescription = action.title
            minimumWidth = res.getDimensionPixelSize(R.dimen.np_header_button)
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.4f
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(wrap, res.getDimensionPixelSize(R.dimen.np_header_button))
            bindIcon?.let { bind ->
                addView(ImageView(ctx).also(bind), LinearLayout.LayoutParams((32 * d).toInt(), (32 * d).toInt()))
            }
            if (!action.title.isNullOrEmpty() && !(iconOnly && bindIcon != null)) {
                setPadding((28 * d).toInt(), 0, (28 * d).toInt(), 0)
                addView(TextView(ctx).apply {
                    text = action.title
                    maxLines = 1
                    setTextColor(ctx.getColor(R.color.np_text))
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.np_header_button_text))
                }, LinearLayout.LayoutParams(wrap, wrap).apply { if (bindIcon != null) marginStart = (12 * d).toInt() })
            }
        }
    }
}
