package de.marcely.testauto

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.sin

/**
 * Android Auto 18's progress bar (Material 3 wavy indicator): the played part is a sine wave in
 * the accent colour ending in a vertical bar thumb, the rest a thin straight track with an end
 * dot. Used as a SeekBar progress drawable; the SeekBar drives it through [setLevel].
 */
class WavyProgressDrawable(private val density: Float) : Drawable() {
    var color: Int = 0xFFFFFFFF.toInt()
        set(v) { field = v; invalidateSelf() }
    var trackColor: Int = 0x66FFFFFF
        set(v) { field = v; invalidateSelf() }
    /** The wave travels while media plays, like Android Auto's. */
    var animating = false
        set(v) { if (field != v) { field = v; invalidateSelf() } }

    private val stroke = 4 * density
    private val amplitude = 3 * density
    private val wavelength = 30 * density
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onLevelChange(level: Int): Boolean { invalidateSelf(); return true }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0) return
        val cy = b.exactCenterY()
        val start = b.left + stroke / 2
        val end = b.right - stroke / 2
        val x = start + (end - start) * (level / 10000f)
        val gap = 6 * density
        val thumbHalf = 2 * density

        // Remaining track, with the stop dot at the end.
        wave.color = trackColor
        fill.color = color
        if (x + gap < end) {
            canvas.drawLine(x + gap + thumbHalf, cy, end - 6 * density, cy, wave)
            canvas.drawCircle(end - stroke / 2, cy, stroke / 2, fill)
        }

        // Played part as a wave.
        val waveEnd = x - gap
        if (waveEnd > start) {
            val phase = if (animating) ((SystemClock.uptimeMillis() % 2000L) / 2000f) * 2 * PI.toFloat() else 0f
            path.reset()
            var px = start
            path.moveTo(px, cy + amplitude * sin(phase))
            val step = density * 2
            while (px < waveEnd) {
                px = minOf(px + step, waveEnd)
                val t = (px - start) / wavelength * 2 * PI.toFloat()
                path.lineTo(px, cy + amplitude * sin(t - phase))
            }
            wave.color = color
            canvas.drawPath(path, wave)
        }

        // Thumb: a short vertical bar.
        val half = 10 * density
        canvas.drawRoundRect(x - thumbHalf, cy - half, x + thumbHalf, cy + half, thumbHalf, thumbHalf, fill)

        if (animating) scheduleSelf({ invalidateSelf() }, SystemClock.uptimeMillis() + 33)
    }

    override fun setAlpha(alpha: Int) { wave.alpha = alpha; fill.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { wave.colorFilter = colorFilter; fill.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
