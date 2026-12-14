package de.marcely.testauto.virtualdisplay

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import de.marcely.testauto.R

/**
 * Shows another activity as a screen of this one: a [VirtualDisplayView] in a panel, either over
 * all of [host], under a title bar with a close button, or as one layer of some part of the
 * screen, without any chrome of its own. One at a time; any screen with a [FrameLayout] can use it.
 */
class EmbeddedScreen(private val host: FrameLayout) {
    private var panel: View? = null
    private var display: VirtualDisplayView? = null
    private var started = false
    /** Removes the panel on its way out, which [panel] no longer is; null if there is none. */
    private var removeLeaving: (() -> Unit)? = null
    private val context = host.context
    private val density = context.resources.displayMetrics.density
    private val emphasized = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)

    val isShowing: Boolean get() = panel != null

    /** Out of sight for a while, as it is: something else needs its place. */
    var isHidden = false
        set(value) {
            field = value
            panel?.visibility = if (value) View.INVISIBLE else View.VISIBLE
        }
    /** Something couldn't be shown for want of root (denied, or none): to tell the user. */
    var onNoRoot: () -> Unit = {}
    /** What was showing is closing, however that came about. */
    var onClosed: () -> Unit = {}

    /**
     * Opens [target]. [fallback] runs instead if it can't be shown in here (no root, or the
     * system refuses), to open it the usual way.
     *
     * With [below], a view in a [FrameLayout], the panel fills that layout just underneath it:
     * [below] (floating buttons) and what is around the layout (tabs, a toolbar) stay in use, the
     * latter a way out besides Back and what the activity offers itself. Without it the panel
     * covers all of [host], so it gets a bar with [title] and a close button.
     */
    fun show(title: CharSequence, target: LaunchTarget, below: View? = null, fallback: () -> Unit) {
        close(animate = false)
        val content = FrameLayout(context)
        val view = VirtualDisplayView(context)
        content.addView(view, FrameLayout.LayoutParams(-1, -1))
        val spinner = ProgressBar(context).apply {
            indeterminateTintList = ColorStateList.valueOf(context.getColor(R.color.car_text))
        }
        content.addView(spinner, FrameLayout.LayoutParams(px(56), px(56), Gravity.CENTER))
        // Only where it takes a while: otherwise it would just blink.
        spinner.visibility = View.INVISIBLE
        val showSpinner = Runnable { spinner.visibility = View.VISIBLE }
        spinner.postDelayed(showSpinner, SPINNER_DELAY_MS)
        val hideSpinner = {
            spinner.removeCallbacks(showSpinner)
            spinner.visibility = View.GONE
        }

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), 0, px(8), 0)
            addView(TextView(context).apply {
                text = title
                textSize = 22f
                maxLines = 1
                setTextColor(context.getColor(R.color.car_text))
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(20); marginEnd = px(12) })
            addView(button(R.drawable.ic_close, R.string.close) { close() }, LinearLayout.LayoutParams(px(56), px(56)))
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // Over a part, it continues the panel around it; over all of it, it is the panel.
            if (below == null) setBackgroundResource(R.drawable.bg_sheet)
            else setBackgroundColor(panelColor())
            // Touches stay here, not with what is underneath.
            isClickable = true
            if (below == null) addView(bar, LinearLayout.LayoutParams(-1, px(64)))
            addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
            // Over the browser, the queue, the playback view and errors; under the app switcher.
            // As a layer of a layout, its place among the children decides instead.
            if (below == null) translationZ = PANEL_Z
            outlineProvider = null
        }

        // What is on the display arrives after the panel, and fades in by itself. Not quite
        // transparent until then: a view not drawn at all would never get its surface.
        view.alpha = UNSEEN_ALPHA
        var revealed = false
        var drawn = false
        val reveal = Runnable {
            if (display !== view || revealed) return@Runnable
            revealed = true
            hideSpinner()
            view.animate().alpha(1f).setDuration(FADE_IN_MS).start()
        }
        view.onStarted = {
            if (display === view) {
                started = true
                // In case it has drawn all it will already: sooner if there is something to show.
                view.postDelayed(reveal, if (drawn) DRAWN_LINGER_MS else SPINNER_LINGER_MS)
            }
        }
        view.onFrame = {
            drawn = true
            if (started && !revealed) reveal.run()
        }
        view.onFailed = { noRoot ->
            if (display === view) {
                if (noRoot) onNoRoot()
                Log.w("EmbeddedScreen", "can't show '$title' in here: opening it the usual way")
                close()
                fallback()
            }
        }
        view.onEmpty = { if (display === view) close() }

        panel = root
        isHidden = false
        display = view
        started = false
        val parent = below?.parent as? FrameLayout
        if (parent != null) parent.addView(root, parent.indexOfChild(below), FrameLayout.LayoutParams(-1, -1))
        else host.addView(root, FrameLayout.LayoutParams(-1, -1))
        // In the way it leaves again ([close]).
        root.alpha = 0f
        root.translationY = SLIDE_DP * density
        root.animate().alpha(1f).translationY(0f).setDuration(FADE_IN_MS).setInterpolator(emphasized).start()
        view.launch(target)
    }

    /** Back inside the embedded activity, which closes the panel once nothing is left. */
    fun handleBack(): Boolean {
        if (!isShowing) return false
        if (started) display?.pressBack() else close()
        return true
    }

    /** Without [animate], one still on its way out is gone at once too, as a screen's end needs. */
    fun close(animate: Boolean = true) {
        if (!animate) removeLeaving?.invoke()
        val root = panel ?: return
        val view = display
        panel = null
        display = null
        onClosed()
        val remove = {
            removeLeaving = null
            view?.release()
            (root.parent as? ViewGroup)?.removeView(root)
        }
        if (animate && root.isAttachedToWindow) {
            // One left over from before goes first: only one is kept track of.
            removeLeaving?.invoke()
            removeLeaving = {
                root.animate().cancel()
                remove()
            }
            root.animate().alpha(0f).translationY(SLIDE_DP * density).setDuration(FADE_OUT_MS)
                .setInterpolator(AccelerateInterpolator()).withEndAction { remove() }.start()
        } else {
            root.animate().cancel()
            remove()
        }
    }

    private fun panelColor() = TypedValue().also { context.theme.resolveAttribute(R.attr.carPanelColor, it, true) }.data

    private fun button(icon: Int, description: Int, onClick: () -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        contentDescription = context.getString(description)
        background = context.getDrawable(R.drawable.bg_round_button)
        imageTintList = ColorStateList.valueOf(context.getColor(R.color.car_text))
        setPadding(px(14), px(14), px(14), px(14))
        setOnClickListener { onClick() }
    }

    private fun px(dp: Int) = (dp * density).toInt()

    private companion object {
        /** In pixels: above the queue's sheet (0.5) and the error panel (1), below the launcher (2). */
        const val PANEL_Z = 1.5f
        const val SPINNER_DELAY_MS = 700L
        /** The longest the spinner outlasts the start, if no new picture ends it. */
        const val SPINNER_LINGER_MS = 1500L
        /** The same, where there already is a picture and just no new one. */
        const val DRAWN_LINGER_MS = 250L
        const val FADE_IN_MS = 300L
        const val FADE_OUT_MS = 180L
        /** How far the panel slides while it fades. */
        const val SLIDE_DP = 48
        const val UNSEEN_ALPHA = 0.01f
    }
}
