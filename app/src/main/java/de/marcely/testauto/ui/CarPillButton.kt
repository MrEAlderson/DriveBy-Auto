package de.marcely.testauto.ui

import android.content.Context
import android.content.res.ColorStateList
import com.google.android.material.button.MaterialButton
import de.marcely.testauto.R

/** Android Auto's pill-shaped button, for car screens built in code. */
fun carPillButton(ctx: Context, label: CharSequence, primary: Boolean = false, icon: Int = 0, onClick: () -> Unit) =
    MaterialButton(ctx).apply {
        val d = resources.displayMetrics.density
        text = label
        isAllCaps = false
        letterSpacing = 0f
        textSize = 18f
        minHeight = (56 * d).toInt()
        insetTop = 0; insetBottom = 0
        cornerRadius = 9999
        val pad = (24 * d).toInt()
        setPadding(pad, 0, pad, 0)
        backgroundTintList = ColorStateList.valueOf(ctx.getColor(if (primary) R.color.car_accent else R.color.car_surface2))
        setTextColor(if (primary) 0xFF202124.toInt() else 0xFFFFFFFF.toInt())
        if (icon != 0) { setIconResource(icon); iconTint = ColorStateList.valueOf(currentTextColor) }
        setOnClickListener { onClick() }
    }
