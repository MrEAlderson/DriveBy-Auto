package de.marcely.testauto.media.quickbuttons

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.drawable.TransitionDrawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import kotlin.math.hypot
import de.marcely.testauto.R
import de.marcely.testauto.ui.CarScale

/**
 * Hold a quick button of the playback view and drag it to another place. A copy follows the finger
 * above everything, the other buttons make room, and on letting go [onMoved] gets the two places.
 *
 * @param layer lies over all buttons; the copy is added to it.
 * @param buttons the buttons by place, as they are on screen now.
 * @param onEnd the drag is over, however it ended: the buttons may be built again.
 */
class QuickButtonDrag(
    private val layer: FrameLayout,
    private val buttons: () -> List<View>,
    private val onStart: () -> Unit,
    private val onMoved: (from: Int, to: Int) -> Unit,
    private val onEnd: () -> Unit,
) {
    private class Drag(val button: ImageButton, val copy: View, val from: Int) {
        var to = from
        var startX = 0f
        var startY = 0f
    }

    private var drag: Drag? = null
    private val emphasized = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)

    val isDragging: Boolean get() = drag != null

    /** Lets [button] be held and dragged. A tap still does what it did. */
    @SuppressLint("ClickableViewAccessibility")
    fun attach(button: ImageButton) {
        var downX = 0f
        var downY = 0f
        var lastX = 0f
        var lastY = 0f
        button.setOnLongClickListener {
            start(button)
            drag?.let { it.startX = downX; it.startY = downY }
            follow(lastX - downX, lastY - downY)
            drag != null
        }
        button.setOnTouchListener { _, event ->
            // On the screen: the button itself may move under the finger.
            lastX = event.rawX
            lastY = event.rawY
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                downX = event.rawX
                downY = event.rawY
            }
            val current = drag?.takeIf { it.button === button } ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> follow(event.rawX - current.startX, event.rawY - current.startY)
                MotionEvent.ACTION_UP -> {
                    button.isPressed = false
                    finish(drop = true)
                }
                MotionEvent.ACTION_CANCEL -> {
                    button.isPressed = false
                    finish(drop = false)
                }
            }
            true
        }
    }

    private fun start(button: ImageButton) {
        if (drag != null) return
        val from = buttons().indexOf(button)
        if (from < 0) return
        // Not the view's swipe to close: the finger is the button's now.
        button.parent?.requestDisallowInterceptTouchEvent(true)
        val copy = ImageView(button.context).apply {
            // An icon that faded in is the upper layer of that transition: a copy of the whole
            // would start over.
            val shown = button.drawable.let { if (it is TransitionDrawable) it.getDrawable(1) else it }
            setImageDrawable(shown?.constantState?.newDrawable()?.mutate() ?: shown)
            // The media apps' icons are tinted on the drawable itself, which a copy of it loses:
            // it would show in the app's own colour, mostly black.
            imageTintList = button.imageTintList ?: ColorStateList.valueOf(context.getColor(R.color.np_text))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(button.paddingLeft, button.paddingTop, button.paddingRight, button.paddingBottom)
            setBackgroundResource(R.drawable.bg_quick_dragged)
            elevation = 24 * resources.displayMetrics.density
        }
        val at = bounds(button)
        layer.addView(copy, FrameLayout.LayoutParams(button.width, button.height))
        copy.x = at.left.toFloat()
        copy.y = at.top.toFloat()
        copy.animate().scaleX(LIFT).scaleY(LIFT).setDuration(150).start()
        button.alpha = 0f
        drag = Drag(button, copy, from)
        onStart()
    }

    /** The finger has gone this far, in the screen's pixels, since it came down. */
    private fun follow(rawX: Float, rawY: Float) {
        val current = drag ?: return
        // The car screen may be shown scaled down (CarScale).
        val scale = CarScale.of(layer.context)
        val dx = rawX / scale
        val dy = rawY / scale
        val home = bounds(current.button)
        current.copy.x = home.left + dx
        current.copy.y = home.top + dy
        val x = home.exactCenterX() + dx
        val y = home.exactCenterY() + dy
        val places = buttons()
        val nearest = places.indices.filter { places[it].isShown && places[it].width > 0 }
            .minByOrNull { val b = bounds(places[it]); hypot(b.exactCenterX() - x, b.exactCenterY() - y) } ?: return
        if (nearest != current.to) {
            current.to = nearest
            makeRoom(places, current)
        }
    }

    /** The buttons between where it was and where it would go move over by one. */
    private fun makeRoom(places: List<View>, current: Drag) {
        val from = current.from
        val to = current.to
        places.forEachIndexed { i, view ->
            if (i == from) return@forEachIndexed
            val target = when {
                from < to && i > from && i <= to -> i - 1
                to < from && i >= to && i < from -> i + 1
                else -> i
            }
            val now = bounds(view)
            val then = bounds(places[target])
            view.animate().translationX(then.exactCenterX() - now.exactCenterX())
                .translationY(then.exactCenterY() - now.exactCenterY())
                .setDuration(180).setInterpolator(emphasized).start()
        }
    }

    /** Ends it where the finger is; without [drop], everything goes back. */
    fun finish(drop: Boolean) {
        val current = drag ?: return
        val places = buttons()
        val to = if (drop && current.to in places.indices) current.to else current.from
        val target = bounds(places.getOrNull(to) ?: current.button)
        val done = {
            drag = null
            layer.removeView(current.copy)
            current.button.alpha = 1f
            places.forEach { it.animate().cancel(); it.translationX = 0f; it.translationY = 0f }
            if (to != current.from) onMoved(current.from, to)
            onEnd()
        }
        if (!drop || !current.copy.isAttachedToWindow) {
            current.copy.animate().cancel()
            done()
            return
        }
        // Settles into its place before the buttons are built anew.
        current.copy.animate().scaleX(1f).scaleY(1f)
            .x(target.exactCenterX() - current.copy.width / 2f).y(target.exactCenterY() - current.copy.height / 2f)
            .setDuration(160).setInterpolator(emphasized).withEndAction { done() }.start()
    }

    /** Where [view] is laid out in [layer], whatever it is being moved by. */
    private fun bounds(view: View) = Rect(0, 0, view.width, view.height).also {
        if (view.isAttachedToWindow) (layer as ViewGroup).offsetDescendantRectToMyCoords(view, it)
    }

    private companion object {
        const val LIFT = 1.2f
    }
}
