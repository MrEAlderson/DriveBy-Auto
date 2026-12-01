package de.marcely.testauto.carapp

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.core.view.animation.PathInterpolatorCompat
import androidx.core.view.doOnPreDraw

/**
 * A card whose content is exchanged in place. Where the new content is something else, the old one
 * fades out, then the new one fades in while the card grows or shrinks to its height.
 */
@SuppressLint("ViewConstructor")
class MorphingCard(context: Context) : FrameLayout(context) {

    /** What is to show: while the old content fades, what comes after it. */
    private var content: View? = null
    private var leaving = false
    /** The height the card is on its way from, and how far it is (1: arrived). */
    private var fromHeight = 0
    private var progress = 1f
    private var growth: ValueAnimator? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (progress < 1f) {
            setMeasuredDimension(measuredWidth, (fromHeight + (measuredHeight - fromHeight) * progress).toInt())
        }
    }

    /**
     * Shows [next] in place of what is there, with a change to be seen if [fade]. The same
     * entries newly drawn come in at once, where the list was scrolled to.
     */
    fun show(next: View, fade: Boolean) {
        content = next
        val old = getChildAt(0)
        // The one to leave is still fading: what comes after it is just replaced.
        if (leaving) return
        if (old == null || !fade || !isAttachedToWindow) {
            val scrolled = old?.let(::scroll)?.scrollY ?: 0
            removeAllViews()
            add(next)
            if (scrolled > 0) next.doOnPreDraw { scroll(next)?.scrollY = scrolled }
            return
        }
        leaving = true
        old.animate().cancel()
        old.animate().alpha(0f).setDuration(OUT_MS).withEndAction(::bringIn).start()
    }

    private fun bringIn() {
        leaving = false
        val next = content ?: return
        growth?.cancel()
        fromHeight = height
        progress = 0f
        removeAllViews()
        next.alpha = 0f
        add(next)
        growth = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GROW_MS
            interpolator = PathInterpolatorCompat.create(0.2f, 0f, 0f, 1f)
            addUpdateListener {
                progress = it.animatedValue as Float
                requestLayout()
            }
            start()
        }
        next.animate().alpha(1f).setDuration(GROW_MS).start()
    }

    /** As tall as it asks to be, by default only as tall as what it holds. */
    private fun add(view: View) = addView(view, view.layoutParams as? LayoutParams ?: LayoutParams(-1, -2))

    override fun onDetachedFromWindow() {
        growth?.cancel()
        progress = 1f
        // A change cut short is simply done.
        if (leaving) {
            leaving = false
            content?.let { removeAllViews(); add(it) }
        }
        getChildAt(0)?.alpha = 1f
        super.onDetachedFromWindow()
    }

    private fun scroll(view: View) = view.findViewWithTag<View>(TemplateRenderer.SCROLL_TAG) as? ScrollView

    private companion object {
        const val OUT_MS = 140L
        const val GROW_MS = 300L
    }
}
