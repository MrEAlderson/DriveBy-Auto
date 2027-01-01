package de.marcely.testauto.media.quickbuttons

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import de.marcely.testauto.R

/**
 * A picture of the playback view that shows how quick buttons are moved: a finger holds one,
 * drags it two places along and lets go, again and again, with a line saying what happens.
 */
class QuickButtonsDemoView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val ease = AccelerateDecelerateInterpolator()
    private var time = 0f

    private val icons = intArrayOf(R.drawable.ic_queue, R.drawable.ic_downloaded, R.drawable.ic_music_note,
        R.drawable.ic_search).map { icon(it) }
    private val previous = icon(R.drawable.ic_skip_prev)
    private val next = icon(R.drawable.ic_skip_next)
    private val pause = icon(R.drawable.ic_pause)
    private val back = icon(R.drawable.ic_expand_more)

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = LOOP_MS
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            time = it.animatedValue as Float
            invalidate()
        }
    }

    private fun icon(id: Int): Drawable = ContextCompat.getDrawable(context, id)!!.mutate()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Not wider than a phone is: on tablets it would fill the screen.
        val widest = (320 * resources.displayMetrics.density).toInt()
        val width = minOf(MeasureSpec.getSize(widthMeasureSpec), widest)
        setMeasuredDimension(width, (width * HEIGHT / WIDTH).toInt())
    }

    /** How far [time] is through the part from [from] to [to], eased. */
    private fun part(from: Float, to: Float) = ease.getInterpolation(((time - from) / (to - from)).coerceIn(0f, 1f))

    override fun onDraw(canvas: Canvas) {
        // Drawn on a sheet of a fixed size, scaled to fit.
        val scale = width / WIDTH
        canvas.scale(scale, scale)
        panel(canvas)

        val arrive = part(0.02f, PRESS)
        val lift = part(PRESS, DRAG) - part(DROP, SETTLED)
        val move = part(DRAG, DROP)
        // Before it starts over, everything fades back to where it began.
        val restart = part(0.9f, 0.93f) - part(0.93f, 0.98f)

        val reset = time >= 0.93f
        val along = if (reset) 0f else move
        for (i in 1..MOVED_TO) {
            // The ones passed over make room.
            val room = if (reset) 0f else part(DRAG + (DROP - DRAG) * (i - 0.7f) / MOVED_TO, DRAG + (DROP - DRAG) * i / MOVED_TO)
            button(canvas, icons[i], slot(i) - SPACING * room, ROW_Y, 1f, 1f - restart)
        }
        for (i in MOVED_TO + 1 until icons.size) button(canvas, icons[i], slot(i), ROW_Y, 1f, 1f - restart)

        val x = slot(0) + SPACING * MOVED_TO * along
        val y = ROW_Y - 8f * if (reset) 0f else lift
        if (!reset && lift > 0f) {
            paint.color = 0xFF3A3E46.toInt()
            canvas.drawCircle(x, y, 22f * (1f + 0.15f * lift), paint)
        }
        button(canvas, icons[0], x, y, 1f + 0.2f * if (reset) 0f else lift, 1f - restart)

        finger(canvas, x, y, arrive)
        caption(canvas)
    }

    private fun slot(i: Int) = FIRST_SLOT + SPACING * i

    private fun panel(canvas: Canvas) {
        paint.color = 0xFF232529.toInt()
        rect.set(0f, 0f, WIDTH, PANEL_HEIGHT)
        canvas.drawRoundRect(rect, 18f, 18f, paint)
        // Top bar: the way back, the app, its name.
        draw(canvas, back, 26f, 28f, 24f, 1f)
        paint.color = 0xFF1A73E8.toInt()
        canvas.drawCircle(62f, 28f, 13f, paint)
        bar(canvas, 86f, 24f, 90f, 8f, 0x66FFFFFF)
        // Cover, title, artist, progress.
        paint.color = 0xFF3B4757.toInt()
        rect.set(125f, 52f, 235f, 142f)
        canvas.drawRoundRect(rect, 10f, 10f, paint)
        draw(canvas, icons[2], 180f, 97f, 40f, 0.5f)
        bar(canvas, 40f, 156f, 180f, 11f, 0xE6FFFFFF.toInt())
        bar(canvas, 40f, 175f, 110f, 8f, 0x80FFFFFF.toInt())
        bar(canvas, 40f, 196f, 280f, 4f, 0x40FFFFFF)
        bar(canvas, 40f, 196f, 120f, 4f, 0xFF8AB4F8.toInt())
        // The transport buttons, which stay where they are.
        draw(canvas, previous, 96f, CONTROLS_Y, 30f, 1f)
        paint.color = 0xFF8AB4F8.toInt()
        rect.set(135f, CONTROLS_Y - 20f, 225f, CONTROLS_Y + 20f)
        canvas.drawRoundRect(rect, 20f, 20f, paint)
        pause.setTint(0xFF06234F.toInt())
        pause.setBounds(168, CONTROLS_Y.toInt() - 12, 192, CONTROLS_Y.toInt() + 12)
        pause.draw(canvas)
        draw(canvas, next, 264f, CONTROLS_Y, 30f, 1f)
    }

    private fun bar(canvas: Canvas, x: Float, y: Float, width: Float, height: Float, color: Int) {
        paint.color = color
        rect.set(x, y, x + width, y + height)
        canvas.drawRoundRect(rect, height / 2, height / 2, paint)
    }

    private fun button(canvas: Canvas, icon: Drawable, x: Float, y: Float, size: Float, alpha: Float) =
        draw(canvas, icon, x, y, 24f * size, alpha)

    private fun draw(canvas: Canvas, icon: Drawable, x: Float, y: Float, size: Float, alpha: Float) {
        icon.setTint(0xFFE2E6EE.toInt())
        icon.alpha = (255 * alpha).toInt()
        val half = size / 2
        icon.setBounds((x - half).toInt(), (y - half).toInt(), (x + half).toInt(), (y + half).toInt())
        icon.draw(canvas)
    }

    /** A fingertip; while it holds, a ring closes around it. */
    private fun finger(canvas: Canvas, x: Float, y: Float, arrive: Float) {
        val leave = part(SETTLED, 0.82f)
        val alpha = arrive - leave
        if (alpha <= 0f || time >= 0.93f) return
        // It comes from below and goes back there.
        val below = 30f * (1f - arrive) + 30f * leave
        paint.color = ((0x99 * alpha).toInt() shl 24) or 0xFFFFFF
        canvas.drawCircle(x, y + 10f + below, 13f, paint)
        val held = part(PRESS, DRAG)
        if (held > 0f && time < DRAG + 0.04f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f
            paint.color = 0xFF8AB4F8.toInt()
            rect.set(x - 22f, y + 10f - 22f, x + 22f, y + 10f + 22f)
            canvas.drawArc(rect, -90f, 360f * held, false, paint)
            paint.style = Paint.Style.FILL
        }
    }

    private fun caption(canvas: Canvas) {
        val text = context.getString(when {
            time < DRAG -> R.string.quick_demo_hold
            time < DROP -> R.string.quick_demo_drag
            else -> R.string.quick_demo_release
        })
        paint.color = context.getColor(R.color.ui_text2)
        paint.textSize = 14f
        // Longer in some languages than there is room for.
        val room = WIDTH - 16f
        val needed = paint.measureText(text)
        if (needed > room) paint.textSize *= room / needed
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText(text, WIDTH / 2, PANEL_HEIGHT + 24f, paint)
    }

    private companion object {
        const val WIDTH = 360f
        const val PANEL_HEIGHT = 310f
        const val HEIGHT = 344f
        const val ROW_Y = 228f
        const val CONTROLS_Y = 276f
        const val FIRST_SLOT = 66f
        const val SPACING = 76f
        const val MOVED_TO = 2
        const val LOOP_MS = 5200L
        /** The moments of a loop, as shares of it. */
        const val PRESS = 0.14f
        const val DRAG = 0.32f
        const val DROP = 0.66f
        const val SETTLED = 0.72f
    }
}
