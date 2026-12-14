package de.marcely.testauto.ui

import android.graphics.Typeface
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import de.marcely.testauto.R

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
        }
        // The press ripple lives on the icon pill; label-only tabs fall back to a borderless one.
        if (!showIcon) {
            val tv = TypedValue()
            ctx.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
            v.setBackgroundResource(tv.resourceId)
        }
        bindIcon(v.findViewById(R.id.tab_icon))
        mark(v, selected)
        v.contentDescription = label
        v.setOnClickListener { onClick() }
        parent.addView(v)
        return v
    }

    /** Selects [tab], one of [parent]'s, at once: before the screen it belongs to has come. */
    fun select(parent: ViewGroup, tab: View) {
        for (i in 0 until parent.childCount) parent.getChildAt(i).let { mark(it, it === tab) }
    }

    private fun mark(tab: View, selected: Boolean) {
        tab.isSelected = selected
        val label = tab.findViewById<TextView>(R.id.tab_label) ?: return
        // As the layout has it, or marked as the one showing.
        if (label.getTag(R.id.tab_label) == null) label.setTag(R.id.tab_label, label.textColors to label.typeface)
        @Suppress("UNCHECKED_CAST")
        val plain = label.getTag(R.id.tab_label) as Pair<android.content.res.ColorStateList, Typeface?>
        if (selected) {
            label.setTextColor(label.context.getColor(R.color.car_tab_label))
            label.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        } else {
            label.setTextColor(plain.first)
            label.typeface = plain.second
        }
    }
}
