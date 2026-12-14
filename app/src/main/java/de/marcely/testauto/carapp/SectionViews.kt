@file:SuppressLint("RestrictedApi")
@file:androidx.annotation.OptIn(ExperimentalCarApi::class)

package de.marcely.testauto.carapp

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.car.app.annotations.ExperimentalCarApi
import androidx.car.app.model.Background
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.Chip
import androidx.car.app.model.ChipStyle
import androidx.car.app.model.CondensedItem
import androidx.car.app.model.OnClickDelegate
import androidx.car.app.model.SectionHeader
import androidx.car.app.model.Shape
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnPreDraw
import de.marcely.testauto.R
import de.marcely.testauto.ui.SquareImageView
import kotlin.math.roundToInt

/**
 * What only a SectionedItemTemplate has: section headers, rows of chips and condensed items (Car
 * API 9). Not measured against Android Auto.
 */
internal class SectionViews(
    private val ctx: AppCompatActivity,
    private val appIcon: () -> Bitmap?,
    private val click: (OnClickDelegate) -> Unit,
) {
    private val dp = ctx.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()
    private val white = 0xFFFFFFFF.toInt()

    /** A section's header: a small headline over the title, a subtitle, a picture at either end. */
    fun header(h: SectionHeader): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(16), px(9), px(16), px(8))
        h.startIcon?.let { icon ->
            val large = h.startIconType == SectionHeader.IMAGE_TYPE_LARGE
            addView(picture(icon, large, radius = px(8)), size(if (large) 64 else 32).apply { marginEnd = px(16) })
        }
        val texts = column()
        CarModel.text(ctx, h.headline)?.let { texts.addView(text(it, 15f, ctx.getColor(R.color.np_text2))) }
        CarModel.text(ctx, h.title)?.let {
            texts.addView(text(it, 0f, white).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_PX, ctx.resources.getDimension(R.dimen.section_text))
                typeface = medium()
            })
        }
        CarModel.text(ctx, h.subtitle)?.let { texts.addView(text(it, 16f, ctx.getColor(R.color.np_text2))) }
        addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        h.endIcon?.let { addView(picture(it, large = false), size(32).apply { marginStart = px(16) }) }
        h.onClickDelegate?.let { delegate ->
            background = ctx.getDrawable(R.drawable.bg_list_row)
            setOnClickListener { click(delegate) }
        }
    }

    /** Chips side by side, scrolled sideways where they don't all fit. */
    fun chips(chips: List<Chip>, style: ChipStyle?): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(px(8), px(8), px(8), px(8))
        }
        var selected: View? = null
        chips.forEach { c ->
            val v = chip(c, style)
            if (c.isSelected && selected == null) selected = v
            row.addView(v, LinearLayout.LayoutParams(-2, px(CHIP_HEIGHT)).apply { marginEnd = px(12) })
        }
        return HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
            // A screen drawn anew starts at the front: the chosen chip must not end up out of sight.
            selected?.let { v -> doOnPreDraw { if (v.right > width) scrollTo(v.left - px(8), 0) } }
        }
    }

    private fun chip(c: Chip, sectionStyle: ChipStyle?): View {
        val style = c.style ?: sectionStyle
        val fill = custom(style?.backgroundColor ?: sectionStyle?.backgroundColor)
            ?: if (c.isSelected) ctx.getColor(R.color.car_accent) else Color.TRANSPARENT
        // The app's content colour, unless it can't be read on the fill.
        val onPanel = if (Color.alpha(fill) < 255) ColorUtils.compositeColors(fill, ctx.getColor(R.color.car_panel)) else fill
        val content = custom(style?.contentColor ?: sectionStyle?.contentColor)
            ?.takeIf { ColorUtils.calculateContrast(it, onPanel) >= MIN_CONTRAST }
            ?: if (ColorUtils.calculateLuminance(onPanel) > 0.4) DARK else ctx.getColor(R.color.np_text)
        val outline = custom(style?.outlineColor ?: sectionStyle?.outlineColor)
            ?: if (Color.alpha(fill) == 0) ctx.getColor(R.color.car_outline) else null
        val radius = cornerRadius(style?.shape ?: sectionStyle?.shape, CHIP_HEIGHT / 2)
        val title = CarModel.text(ctx, c.title)
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumWidth = px(CHIP_HEIGHT)
            val side = if (title == null) 14 else 20
            setPadding(px(side), 0, px(side), 0)
            val shape = rounded(fill, radius).apply { outline?.let { setStroke(px(2), it) } }
            background = RippleDrawable(ColorStateList.valueOf(RIPPLE), shape, rounded(white, radius))
            isSelected = c.isSelected
            fun add(icon: CarIcon, start: Boolean) = addView(glyph(icon, content), size(24).apply {
                if (title != null) if (start) marginEnd = px(8) else marginStart = px(8)
            })
            c.startIcon?.let { add(it, start = true) }
            title?.let {
                addView(text(it, 18f, content).apply { typeface = medium(); maxWidth = px(280) })
            }
            c.endIcon?.let { add(it, start = false) }
            c.onClickDelegate?.let { delegate -> setOnClickListener { click(delegate) } }
        }
    }

    /** One line of a condensed section's grid: [columns] cells, the last of them perhaps empty. */
    fun condensedRow(items: List<CondensedItem>, columns: Int): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        items.forEach { addView(condensed(it), cellParams()) }
        repeat(columns - items.size) { addView(View(ctx), LinearLayout.LayoutParams(0, 0, 1f)) }
    }

    /**
     * A spotlight section: its picture, and beside it (held upright, under it) the items, which
     * fill one column after the other. Those that find no room are left out.
     */
    fun spotlight(image: CarIcon, items: List<CondensedItem>, widthDp: Float, truncate: Boolean): View {
        val portrait = ctx.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val art = if (portrait) widthDp.toInt() else (widthDp * SPOTLIGHT_SHARE).toInt()
        val room = if (portrait) widthDp else widthDp - art
        val columns = (room / CELL_DP).toInt().coerceAtLeast(1)
        var shown = items.take(columns * SPOTLIGHT_ROWS)
        if (truncate && shown.size > SPOTLIGHT_ROWS) shown = shown.dropLast(shown.size % SPOTLIGHT_ROWS)
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val used = shown.chunked(SPOTLIGHT_ROWS)
        used.forEach { column ->
            grid.addView(column().apply {
                column.forEach { addView(condensed(it), LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(4), px(4), px(4), px(4)) }) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        // A single short list keeps to its own column rather than stretching across them all.
        repeat(columns - used.size) { grid.addView(View(ctx), LinearLayout.LayoutParams(0, 0, 1f)) }
        return LinearLayout(ctx).apply {
            orientation = if (portrait) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            setPadding(px(4), px(4), px(4), px(8))
            val picture = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(ctx.getColor(R.color.car_surface), 16)
                clipToOutline = true
                CarModel.icon(this, image, appIcon())
            }
            if (portrait) {
                addView(picture, LinearLayout.LayoutParams(-1, px(SPOTLIGHT_UPRIGHT_HEIGHT)).apply { setMargins(px(4), px(4), px(4), px(4)) })
                addView(grid, LinearLayout.LayoutParams(-1, -2))
            } else {
                addView(picture, LinearLayout.LayoutParams(px(art - 16), px(art - 16)).apply { setMargins(px(4), px(4), px(8), px(4)) })
                addView(grid, LinearLayout.LayoutParams(0, -2, 1f))
            }
        }
    }

    private fun cellParams() = LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(px(4), px(4), px(4), px(4)) }

    private fun condensed(item: CondensedItem): View {
        val style = item.style
        val radius = cornerRadius(style?.shape, 16)
        val fill = backgroundColor(style?.background) ?: ctx.getColor(R.color.car_surface)
        val line = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(CELL_HEIGHT)
        }
        val leading = item.leadingImage
        // A large leading picture fills the cell's height, up to its edge.
        val bleeds = leading != null && item.leadingImageType == CondensedItem.IMAGE_TYPE_LARGE
        leading?.let {
            line.addView(condensedPicture(it, item.leadingImageType),
                condensedSize(item.leadingImageType).apply { marginStart = if (bleeds) 0 else px(16) })
        }
        val texts = column().apply { setPadding(0, px(8), 0, px(8)) }
        CarModel.text(ctx, item.title)?.let { texts.addView(text(it, 19f, white)) }
        CarModel.text(ctx, item.text)?.let { texts.addView(text(it, 15f, ctx.getColor(R.color.np_text2))) }
        item.progressBar?.let { bar ->
            texts.addView(ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = PROGRESS_STEPS
                progress = (bar.progress.coerceIn(0f, 1f) * PROGRESS_STEPS).roundToInt()
                progressTintList = ColorStateList.valueOf(CarModel.color(bar.style?.color, ctx.getColor(R.color.car_accent)))
                progressBackgroundTintList = ColorStateList.valueOf(CarModel.color(bar.style?.trackColor, ctx.getColor(R.color.car_outline)))
            }, LinearLayout.LayoutParams(-1, px(4)).apply { topMargin = px(6) })
        }
        line.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(16); marginEnd = px(16) })
        item.trailingImage?.let {
            line.addView(condensedPicture(it, item.trailingImageType),
                condensedSize(item.trailingImageType).apply { marginEnd = px(12) })
        }
        line.background = rounded(fill, radius)
        line.clipToOutline = true
        item.onClickDelegate?.let { delegate ->
            line.foreground = RippleDrawable(ColorStateList.valueOf(RIPPLE), null, rounded(white, radius))
            line.setOnClickListener { click(delegate) }
        }
        return line
    }

    private fun condensedSize(type: Int) = size(when (type) {
        CondensedItem.IMAGE_TYPE_LARGE -> CELL_HEIGHT
        CondensedItem.IMAGE_TYPE_MEDIUM -> 48
        else -> 28
    })

    private fun condensedPicture(icon: CarIcon, type: Int) = picture(icon,
        large = type == CondensedItem.IMAGE_TYPE_LARGE,
        radius = if (type == CondensedItem.IMAGE_TYPE_MEDIUM) px(8) else 0)

    /** A [large] picture is cropped to fill its square; others are shown whole. */
    private fun picture(icon: CarIcon, large: Boolean, radius: Int = 0) = SquareImageView(ctx).apply {
        cornerRadius = radius.toFloat()
        scaleType = if (large) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
        CarModel.icon(this, icon, appIcon())
    }

    /** An icon in the colour of the text it goes with, unless it has one of its own. */
    private fun glyph(icon: CarIcon, color: Int) = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        CarModel.icon(this, icon, appIcon(), color)
    }

    /** The colour [c] names, or null where it leaves the choice to the host. */
    private fun custom(c: CarColor?): Int? =
        c?.takeIf { it.type != CarColor.TYPE_DEFAULT }?.let { CarModel.color(it) }

    private fun backgroundColor(b: Background?): Int? =
        if (b == Background.TRANSPARENT) Color.TRANSPARENT else custom(b?.color)

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp * dp
    }

    private fun column() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private fun size(dp: Int) = LinearLayout.LayoutParams(px(dp), px(dp))

    private fun medium() = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private fun text(text: CharSequence, sp: Float, color: Int) = TextView(ctx).apply {
        this.text = text
        CarModel.whenIconsArrive(text) { this.text = text }
        textSize = sp
        setTextColor(color)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    companion object {
        /** The narrowest condensed cell, in dp, gap included. */
        const val CELL_DP = 280
        private const val CELL_HEIGHT = 72
        private const val CHIP_HEIGHT = 48
        private const val SPOTLIGHT_ROWS = 3
        private const val SPOTLIGHT_SHARE = 0.3f
        private const val SPOTLIGHT_UPRIGHT_HEIGHT = 200
        private const val PROGRESS_STEPS = 1000
        private const val MIN_CONTRAST = 3.0
        private const val DARK = 0xFF202124.toInt()
        private const val RIPPLE = 0x26FFFFFF

        /** The corner radius in dp that [shape] asks for, or [fallback] where it says nothing. */
        fun cornerRadius(shape: Shape?, fallback: Int): Int = when (shape?.shapeType) {
            Shape.TYPE_NONE -> 0
            Shape.TYPE_CORNER_EXTRA_SMALL -> 4
            Shape.TYPE_CORNER_SMALL -> 8
            Shape.TYPE_CORNER_MEDIUM -> 12
            Shape.TYPE_CORNER_LARGE -> 16
            Shape.TYPE_CORNER_EXTRA_LARGE -> 28
            Shape.TYPE_CORNER_FULL -> 999
            else -> fallback
        }
    }
}
