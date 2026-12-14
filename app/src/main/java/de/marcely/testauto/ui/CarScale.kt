package de.marcely.testauto.ui

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup

/**
 * Makes the car screens fit displays of every shape. Their layouts need a certain room; where a
 * display is flatter, narrower or squarer than that (a wide but low head unit, a small square
 * window on a virtual display), the whole screen is laid out at the size it needs and shown
 * scaled down, as Android Auto does by picking a lower density for such displays. Larger
 * displays are left as they are.
 */
object CarScale {
    /** The least the layouts need, in dp: held across, and held upright. */
    private const val LANDSCAPE_WIDTH = 640f
    private const val LANDSCAPE_HEIGHT = 420f
    private const val PORTRAIT_WIDTH = 360f
    private const val PORTRAIT_HEIGHT = 600f
    /** Smaller than this, things couldn't be read or hit anymore. */
    private const val SMALLEST = 0.5f

    fun factor(widthDp: Float, heightDp: Float): Float {
        if (widthDp <= 0 || heightDp <= 0) return 1f
        // As the configuration decides it: a square counts as upright.
        val fit = if (heightDp >= widthDp) minOf(widthDp / PORTRAIT_WIDTH, heightDp / PORTRAIT_HEIGHT)
        else minOf(widthDp / LANDSCAPE_WIDTH, heightDp / LANDSCAPE_HEIGHT)
        return fit.coerceIn(SMALLEST, 1f)
    }

    /** The factor [ctx]'s screen is shown at. */
    fun of(ctx: Context): Float {
        if (ctx is Activity && isEmbedded(ctx)) return 1f
        val c = ctx.resources.configuration
        return factor(c.screenWidthDp.toFloat(), c.screenHeightDp.toFloat())
    }

    /** The screen's size as its layouts see it. */
    fun widthDp(ctx: Context): Int = (ctx.resources.configuration.screenWidthDp / of(ctx)).toInt()
    fun widthPx(ctx: Context): Int = (ctx.resources.displayMetrics.widthPixels / of(ctx)).toInt()
    fun heightPx(ctx: Context): Int = (ctx.resources.displayMetrics.heightPixels / of(ctx)).toInt()

    /** Part of another screen, which is scaled already. */
    private fun isEmbedded(activity: Activity) =
        activity.intent?.getBooleanExtra(de.marcely.testauto.carapp.CarAppActivity.EXTRA_EMBEDDED, false) == true

    /** `setContentView` for a car screen. Returns the outermost view, which is the one to inset. */
    fun setContentView(activity: Activity, layout: Int): ViewGroup {
        val host = ScaledLayout(activity, enabled = !isEmbedded(activity))
        activity.layoutInflater.inflate(layout, host, true)
        activity.setContentView(host)
        return host
    }
}

/** Lays its only child out at the size the layouts need and scales it into its own bounds. */
class ScaledLayout(context: Context, private val enabled: Boolean) : ViewGroup(context) {
    private var factor = 1f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)
        val child = getChildAt(0) ?: return
        val roomX = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val roomY = (height - paddingTop - paddingBottom).coerceAtLeast(0)
        val density = resources.displayMetrics.density
        // By the whole room, not by what the keyboard leaves of it: typing must not rescale.
        factor = if (!enabled) 1f else resources.configuration.let {
            CarScale.factor(it.screenWidthDp.toFloat(), it.screenHeightDp.toFloat())
                .coerceAtMost(CarScale.factor(roomX / density, maxOf(roomY / density, it.screenHeightDp.toFloat())))
        }
        child.measure(
            MeasureSpec.makeMeasureSpec((roomX / factor).toInt(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((roomY / factor).toInt(), MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val child: View = getChildAt(0) ?: return
        child.layout(paddingLeft, paddingTop, paddingLeft + child.measuredWidth, paddingTop + child.measuredHeight)
        child.pivotX = 0f
        child.pivotY = 0f
        child.scaleX = factor
        child.scaleY = factor
    }

    override fun shouldDelayChildPressedState() = false
}
