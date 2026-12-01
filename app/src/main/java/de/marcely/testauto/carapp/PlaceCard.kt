@file:SuppressLint("RestrictedApi")

package de.marcely.testauto.carapp

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Row
import de.marcely.testauto.R
import de.marcely.testauto.SquareImageView

/**
 * The parts of a list card beside a map, measured from Android Auto 18. Only map templates use
 * them: lists elsewhere, the media apps' among them, have their own look.
 */
internal class PlaceCard(private val ctx: Context) {

    private fun px(dp: Int) = (dp * ctx.resources.displayMetrics.density).toInt()

    /** The way back (or the app's icon), centred before where the texts start, and the title. */
    fun header(start: View?, title: CharSequence?, ends: List<View> = emptyList()): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (start != null) addView(FrameLayout(ctx).apply {
            val size = start.layoutParams?.width?.takeIf { it > 0 } ?: px(56)
            addView(start, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        }, LinearLayout.LayoutParams(px(LEADING - 4), -1))
        addView(text(title, TITLE_SP, R.color.np_text).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
        }, LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginStart = px(if (start == null) IMAGE_START else 4)
            marginEnd = px(if (ends.isEmpty()) TEXT_END else 8)
        })
        ends.forEach { addView(it) }
        if (ends.isNotEmpty()) setPadding(0, 0, px(8), 0)
    }

    fun divider(): View = View(ctx).apply { setBackgroundResource(R.drawable.divider_place_card) }

    /** The rows' column, with a line between each two. */
    fun rows(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        dividerDrawable = ctx.getDrawable(R.drawable.divider_place_card)
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
    }

    fun row(r: Row, appIcon: Bitmap?, trailing: List<View>, leading: View? = null): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(ROW_MIN)
        setPadding(0, px(11), px(TEXT_END), px(11))
        background = ctx.getDrawable(R.drawable.bg_list_row)
        // A place without a picture of its own is shown by the picture of its marker.
        val image: CarIcon? = r.image ?: r.metadata?.place?.marker?.icon
        if (leading != null) addView(leading, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(IMAGE_START) })
        if (image != null) {
            addView(SquareImageView(ctx).apply {
                cornerRadius = px(4).toFloat()
                scaleType = ImageView.ScaleType.FIT_CENTER
                CarModel.icon(this, image, appIcon)
            }, LinearLayout.LayoutParams(px(IMAGE), px(IMAGE)).apply {
                marginStart = px(IMAGE_START)
                marginEnd = px(LEADING - IMAGE_START - IMAGE)
            })
        }
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(CarModel.text(ctx, r.title), ROW_TITLE_SP, R.color.np_text).apply { maxLines = 2 })
        r.texts.take(2).forEach { t ->
            val line = CarModel.text(ctx, t) ?: return@forEach
            texts.addView(text(line, ROW_TEXT_SP, R.color.np_text2).apply { maxLines = 2 },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(2) })
        }
        addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { if (image == null) marginStart = px(IMAGE_START) })
        trailing.forEach { addView(it) }
        if (r.isBrowsable) addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_chevron)
            imageTintList = ColorStateList.valueOf(ctx.getColor(R.color.np_text))
        }, LinearLayout.LayoutParams(px(38), px(38)))
    }

    private fun text(value: CharSequence?, sp: Float, color: Int) = TextView(ctx).apply {
        text = value
        // Set again, which redraws it, once pictures within it have been read.
        CarModel.whenIconsArrive(value) { if (text.toString() == value.toString()) text = value }
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(ctx.getColor(color))
        ellipsize = TextUtils.TruncateAt.END
    }

    companion object {
        const val HEADER_HEIGHT = 84
        /** From the card's edge: where the title and the rows' texts start. */
        private const val LEADING = 88
        private const val IMAGE_START = 25
        private const val IMAGE = 37
        private const val TEXT_END = 24
        private const val ROW_MIN = 90
        private const val TITLE_SP = 29f
        private const val ROW_TITLE_SP = 28f
        private const val ROW_TEXT_SP = 24f
    }
}
