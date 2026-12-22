package de.marcely.testauto.apps

import android.annotation.SuppressLint
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.widget.NestedScrollView
import de.marcely.testauto.R

/**
 * Drags the rows of [rows], a vertical layout inside [scroll], by their handles. The other rows
 * make room, the page scrolls along at its edges, and on letting go [onMoved] gets the two places.
 */
class RowDrag(
    private val scroll: NestedScrollView,
    private val rows: ViewGroup,
    private val onMoved: (from: Int, to: Int) -> Unit,
) {
    private class Drag(val row: View, val from: Int, val startY: Float, val startScroll: Int) {
        val background: Drawable? = row.background
        var to = from
        var fingerY = startY
        var settling = false
    }

    private var drag: Drag? = null
    private val density = scroll.resources.displayMetrics.density

    private val scrollAlong = object : Runnable {
        override fun run() {
            val current = drag?.takeIf { !it.settling } ?: return
            val at = IntArray(2).also(scroll::getLocationOnScreen)
            val edge = EDGE_DP * density
            val step = (STEP_DP * density).toInt()
            val row = current.row
            val top = row.top + row.translationY
            // Not past the ends of the list: there is nothing to reach there.
            if (current.fingerY < at[1] + edge && top > 0) scroll.scrollBy(0, -step)
            else if (current.fingerY > at[1] + scroll.height - edge && top + row.height < rows.height) scroll.scrollBy(0, step)
            follow(current)
            scroll.postOnAnimation(this)
        }
    }

    /** Lets [handle] drag [row], which is one of [rows]. */
    @SuppressLint("ClickableViewAccessibility")
    fun attach(handle: View, row: View) {
        handle.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                start(row, event.rawY)
                return@setOnTouchListener true
            }
            val current = drag?.takeIf { it.row === row && !it.settling } ?: return@setOnTouchListener true
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    current.fingerY = event.rawY
                    follow(current)
                }
                MotionEvent.ACTION_UP -> drop(current)
                MotionEvent.ACTION_CANCEL -> end(current)
            }
            true
        }
    }

    private fun start(row: View, y: Float) {
        val from = rows.indexOfChild(row)
        if (drag != null || from < 0) return
        // Not the page's scrolling: the finger is the row's now.
        rows.requestDisallowInterceptTouchEvent(true)
        drag = Drag(row, from, y, scroll.scrollY)
        // Solid, as it goes over the others.
        row.setBackgroundColor(row.context.getColor(R.color.ui_tonal))
        row.translationZ = 4 * density
        scroll.postOnAnimation(scrollAlong)
    }

    private fun follow(current: Drag) {
        val row = current.row
        val moved = current.fingerY - current.startY + (scroll.scrollY - current.startScroll)
        val dy = moved.coerceIn(-row.top.toFloat(), maxOf(0, rows.height - row.bottom).toFloat())
        row.translationY = dy
        fun middle(i: Int) = rows.getChildAt(i).let { (it.top + it.bottom) / 2f }
        val to = if (dy > 0) current.from + (current.from + 1 until rows.childCount).count { row.bottom + dy > middle(it) }
        else current.from - (0 until current.from).count { row.top + dy < middle(it) }
        if (to == current.to) return
        current.to = to
        for (i in 0 until rows.childCount) {
            if (i == current.from) continue
            val shift = when (i) {
                in current.from + 1..to -> -row.height
                in to until current.from -> row.height
                else -> 0
            }
            rows.getChildAt(i).animate().translationY(shift.toFloat()).setDuration(MOVE_MS).start()
        }
    }

    /** Settles into its place before the rows are built anew. */
    private fun drop(current: Drag) {
        current.settling = true
        val row = current.row
        val target = rows.getChildAt(current.to)
        val y = if (current.to > current.from) target.bottom - row.bottom else target.top - row.top
        row.animate().translationY(y.toFloat()).setDuration(MOVE_MS).withEndAction {
            end(current)
            // Meanwhile the rows may have been built anew, for other apps.
            if (current.to != current.from && row.isAttachedToWindow) onMoved(current.from, current.to)
        }.start()
    }

    private fun end(current: Drag) {
        drag = null
        scroll.removeCallbacks(scrollAlong)
        for (i in 0 until rows.childCount) rows.getChildAt(i).run {
            animate().cancel()
            translationY = 0f
        }
        current.row.background = current.background
        current.row.translationZ = 0f
    }

    private companion object {
        const val EDGE_DP = 56
        const val STEP_DP = 6
        const val MOVE_MS = 150L
    }
}
