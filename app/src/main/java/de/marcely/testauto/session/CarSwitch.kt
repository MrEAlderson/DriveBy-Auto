package de.marcely.testauto.session

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.animation.Interpolator
import android.view.animation.LinearInterpolator
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.lang.ref.WeakReference
import de.marcely.testauto.R
import de.marcely.testauto.ui.CarMotion

/**
 * The way from one car screen to another in the app switcher. Each app is a task of its own, and
 * the system's task animation moves the whole screen, sidebar included, with a splash of its own
 * on top. Instead the system animates nothing: the app's area fades to the panel's colour, the
 * screen is exchanged while there is nothing to see, and the new app fades in. The sidebar stays
 * where it is, and the tap is answered at once however long the new screen takes.
 *
 * Register in the application, and start car screens of the switcher with [go].
 */
object CarSwitch : Application.ActivityLifecycleCallbacks {
    /** A fade longer than this one has been kept waiting for has no screen coming any more. */
    private const val PATIENCE_MS = 4_000L

    private val main = Handler(Looper.getMainLooper())
    private var launch: Runnable? = null

    /** The screen on its way, which is to start out covered. */
    private class Arrival(val screen: ComponentName, val data: Uri?, val since: Long)

    private var arrival: Arrival? = null

    /** The colour lying over a screen's app area. */
    private class Veil(val area: View, color: Int) {
        private val drawable = ColorDrawable(color).apply {
            // The area clips it: no need to follow its size.
            bounds = Rect(0, 0, Short.MAX_VALUE.toInt(), Short.MAX_VALUE.toInt())
            alpha = 0
        }
        private var animator: ValueAnimator? = null
        val remove = Runnable { remove() }

        init {
            area.overlay.add(drawable)
        }

        fun cover() {
            animator?.cancel()
            drawable.alpha = 255
        }

        fun fade(to: Int, ms: Long, curve: Interpolator, delay: Long = 0, end: () -> Unit = {}) {
            animator?.cancel()
            animator = ValueAnimator.ofInt(drawable.alpha, to).apply {
                duration = ms
                startDelay = delay
                interpolator = curve
                addUpdateListener { drawable.alpha = it.animatedValue as Int }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: android.animation.Animator) {
                        cancelled = true
                    }

                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (!cancelled) end()
                    }
                })
                start()
            }
        }

        fun remove() {
            animator?.cancel()
            area.removeCallbacks(remove)
            area.overlay.remove(drawable)
        }
    }

    private val veils = HashMap<Activity, Veil>()

    /** Opens [intent], a car screen of ours, in the place of [from]. */
    fun go(from: Activity, intent: Intent) {
        launch?.let(main::removeCallbacks)
        launch = null
        val screen = intent.component
        // Another app's own screen: that one comes the way the system brings it.
        if (screen == null || screen.packageName != from.packageName) {
            from.startActivity(intent)
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        // Not on show (a voice command for a screen in the background): nothing to fade.
        val shown = (from as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
        val veil = if (shown) veilOf(from) else null
        if (veil == null) {
            expect(screen, intent.data)
            from.startActivity(intent)
            return
        }
        veil.fade(255, CarMotion.SWITCH_OUT_MS, LinearInterpolator())
        val source = WeakReference(from)
        val start = Runnable {
            launch = null
            val activity = source.get()?.takeUnless { it.isFinishing || it.isDestroyed } ?: return@Runnable
            expect(screen, intent.data)
            activity.startActivity(intent)
            // Should this screen stay on show (the other one opened elsewhere), it comes back.
            veil.area.postDelayed(veil.remove, PATIENCE_MS)
        }
        launch = start
        main.postDelayed(start, CarMotion.SWITCH_OUT_MS)
    }

    private fun expect(screen: ComponentName, data: Uri?) {
        arrival = Arrival(screen, data, SystemClock.uptimeMillis())
    }

    private fun veilOf(activity: Activity): Veil? {
        val root = activity.findViewById<ViewGroup>(R.id.root) ?: return null
        val area = (0 until root.childCount).map(root::getChildAt).firstOrNull { it.id != R.id.rail } ?: return null
        veils[activity]?.let { old ->
            old.area.removeCallbacks(old.remove)
            if (old.area === area) return old
            old.remove()
        }
        val color = TypedValue()
        activity.theme.resolveAttribute(R.attr.carPanelColor, color, true)
        return Veil(area, color.data).also { veils[activity] = it }
    }

    override fun onActivityStarted(activity: Activity) {
        val due = arrival ?: return
        if (activity.componentName != due.screen || activity.intent?.data != due.data) return
        arrival = null
        if (SystemClock.uptimeMillis() - due.since > PATIENCE_MS) return
        val veil = veilOf(activity) ?: return
        veil.cover()
        veil.area.doOnPreDraw {
            veil.fade(0, CarMotion.SWITCH_IN_MS, CarMotion.EMPHASIZED, delay = CarMotion.SWITCH_HOLD_MS) {
                veil.remove()
                veils.remove(activity, veil)
            }
        }
        veil.area.invalidate()
    }

    override fun onActivityStopped(activity: Activity) {
        veils.remove(activity)?.remove()
    }

    override fun onActivityDestroyed(activity: Activity) {
        veils.remove(activity)?.remove()
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
}
