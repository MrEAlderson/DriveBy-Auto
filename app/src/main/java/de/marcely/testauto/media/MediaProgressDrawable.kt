package de.marcely.testauto.media

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.PI
import kotlin.math.sin

/**
 * Android Auto 18's two playback progress bars, used as a SeekBar progress drawable (the SeekBar
 * drives it through [setLevel]). Measured on AA 18:
 * - [Style.WAVY], media-browser apps: the played part is a wave running into a tall bar thumb,
 *   the rest a thin straight track.
 * - [Style.FLAT], templated apps (`MediaPlaybackTemplate`): Material 3's slider, a thick straight
 *   track with a gap on both sides of a short thumb.
 */
class MediaProgressDrawable(private val density: Float, private val style: Style) : Drawable() {
    enum class Style { WAVY, FLAT }
    /** How the ends of the flat track are drawn (Car App Library `StrokeCap`). */
    enum class Cap { DEFAULT, ROUND, SQUARE }

    var color: Int = 0xFFFFFFFF.toInt()
        set(v) { field = v; invalidateSelf() }
    var trackColor: Int = 0x24FFFFFF
        set(v) { field = v; invalidateSelf() }
    var cap = Cap.DEFAULT
        set(v) { field = v; invalidateSelf() }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()

    override fun onLevelChange(level: Int): Boolean { invalidateSelf(); return true }

    override fun draw(canvas: Canvas) {
        if (bounds.width() <= 0) return
        val thumb = THUMB_WIDTH * density
        val x = bounds.left + thumb / 2 + (bounds.width() - thumb) * (level / 10000f)
        if (style == Style.WAVY) drawWavy(canvas, x) else drawFlat(canvas, x)
    }

    private fun drawWavy(canvas: Canvas, x: Float) {
        val cy = bounds.exactCenterY()
        val stroke = 4 * density
        val start = bounds.left + stroke / 2
        val end = bounds.right.toFloat()
        line.strokeWidth = stroke

        // Remaining track (butt against the thumb), with the stop dot on its end.
        if (x < end - stroke) {
            fill.color = trackColor
            canvas.drawRect(x, cy - stroke / 2, end - stroke, cy + stroke / 2, fill)
            fill.color = color
            canvas.drawCircle(end - stroke / 2, cy, stroke / 2, fill)
        }

        // Played part as a wave.
        if (x > start) {
            val amplitude = 3 * density
            val wavelength = 40 * density
            val full = 2 * PI.toFloat()
            val y = { px: Float -> cy + amplitude * sin((px - start) / wavelength * full) }
            path.reset()
            var px = start
            path.moveTo(px, y(px))
            while (px < x) {
                px = minOf(px + 2 * density, x)
                path.lineTo(px, y(px))
            }
            line.color = color
            canvas.drawPath(path, line)
        }
        drawThumb(canvas, x, 24 * density)
    }

    private fun drawFlat(canvas: Canvas, x: Float) {
        val half = 3 * density
        val gap = (6 + THUMB_WIDTH / 2) * density
        val outer = if (cap == Cap.SQUARE) 0f else half
        val inner = when (cap) {
            Cap.DEFAULT -> 2 * density
            Cap.ROUND -> half
            Cap.SQUARE -> 0f
        }
        val cy = bounds.exactCenterY()
        fill.color = color
        segment(canvas, bounds.left.toFloat(), x - gap, cy, half, outer, inner)
        fill.color = trackColor
        segment(canvas, x + gap, bounds.right.toFloat(), cy, half, inner, outer)
        // Stop dot, until the thumb reaches it.
        fill.color = color
        val dotX = bounds.right - half
        if (x + THUMB_WIDTH / 2 * density < dotX - 2 * density) canvas.drawCircle(dotX, cy, 2 * density, fill)
        drawThumb(canvas, x, 17 * density)
    }

    private fun segment(canvas: Canvas, l: Float, r: Float, cy: Float, half: Float, startR: Float, endR: Float) {
        if (r <= l) return
        rect.set(l, cy - half, r, cy + half)
        val s = minOf(startR, rect.width() / 2)
        val e = minOf(endR, rect.width() / 2)
        path.reset()
        path.addRoundRect(rect, floatArrayOf(s, s, e, e, e, e, s, s), Path.Direction.CW)
        canvas.drawPath(path, fill)
    }

    private fun drawThumb(canvas: Canvas, x: Float, height: Float) {
        val half = THUMB_WIDTH / 2 * density
        val cy = bounds.exactCenterY()
        fill.color = color
        canvas.drawRoundRect(x - half, cy - height / 2, x + half, cy + height / 2, half, half, fill)
    }

    override fun setAlpha(alpha: Int) { line.alpha = alpha; fill.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { line.colorFilter = colorFilter; fill.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        const val THUMB_WIDTH = 4f
    }
}
