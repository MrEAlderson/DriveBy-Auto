package de.marcely.testauto

import android.graphics.Typeface
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible

/** Android Auto 18's app bar tab (layout `item_media_tab`), shared by media libraries and templated apps. */
object CarTabs {
    /** Adds a tab to [parent]: icon in a pill over its label. [bindIcon] loads the icon. */
    fun add(
        parent: ViewGroup, label: CharSequence?, selected: Boolean, showIcon: Boolean, showLabel: Boolean,
        bindIcon: (ImageView) -> Unit, onClick: () -> Unit,
    ): View {
        val ctx = parent.context
        val v = LayoutInflater.from(ctx).inflate(R.layout.item_media_tab, parent, false)
        v.findViewById<View>(R.id.tab_pill).isVisible = showIcon
        v.findViewById<TextView>(R.id.tab_label).apply {
            text = label
            isVisible = showLabel
            if (selected) {
                setTextColor(ctx.getColor(R.color.car_tab_label))
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
        }
        // The press ripple lives on the icon pill; label-only tabs fall back to a borderless one.
        if (!showIcon) {
            val tv = TypedValue()
            ctx.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
            v.setBackgroundResource(tv.resourceId)
        }
        bindIcon(v.findViewById(R.id.tab_icon))
        v.isSelected = selected
        v.contentDescription = label
        v.setOnClickListener { onClick() }
        parent.addView(v)
        return v
    }
}
