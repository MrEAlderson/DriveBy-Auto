package de.marcely.testauto.ui

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.ProgressBar
import androidx.core.view.isVisible
import de.marcely.testauto.R

/**
 * Covers a media screen while the app behind it starts: its icon eases in and breathes gently.
 * Only if that takes a while, a thin bar appears below. The screen is built underneath, and the
 * cover fades away once there is something to see.
 */
class StartupSplash(
    private val root: View,
    accent: Int,
    show: Boolean = true,
    /** Stays until told to go, however long that takes. */
    patient: Boolean = false,
) {
    private val icon: ImageView = root.findViewById(R.id.startup_icon)
    private val progress: ProgressBar = root.findViewById(R.id.startup_progress)
    private val shownAt = SystemClock.uptimeMillis()
    private var breathing: ObjectAnimator? = null
    private var leaving = false
    /** Taking over from a splash screen just shown: its icon is there already, so it doesn't enter. */
    private val continuing = show && SystemClock.uptimeMillis() - handedOverAt < HAND_OVER_MS

    private val showProgress = Runnable { progress.animate().alpha(1f).setDuration(FADE_MS).start() }
    private val leave = Runnable { fadeAway() }
    /** An app that never answers must not stay covered: the screen's own spinner takes over. */
    private val giveUp = Runnable { dismiss() }

    /** Nothing new has come for a while: the screen has stopped changing. */
    private val settled = Runnable { dismiss() }

    /** Whether it still covers the screen, and isn't about to go. */
    val isUp: Boolean get() = !leaving

    init {
        handedOverAt = -HAND_OVER_MS
        // The same views serve again when a screen starts over.
        root.animate().cancel()
        root.alpha = 1f
        progress.indeterminateTintList = ColorStateList.valueOf(accent)
        progress.alpha = 0f
        icon.alpha = 0f
        // Without a splash (a screen that is only built again) it counts as gone already.
        root.isVisible = show
        if (show) {
            root.postDelayed(showProgress, PROGRESS_AFTER_MS)
            if (!patient) root.postDelayed(giveUp, MAX_MS)
        } else leaving = true
    }

    fun setIcon(bitmap: Bitmap) {
        icon.setImageBitmap(bitmap)
        if (leaving || breathing != null || icon.alpha > 0f) return
        if (continuing) {
            icon.alpha = 1f
            breathe()
            return
        }
        icon.scaleX = ENTER_SCALE
        icon.scaleY = ENTER_SCALE
        icon.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(ENTER_MS)
            .setInterpolator(PathInterpolator(0.05f, 0.7f, 0.1f, 1f))
            .withEndAction { breathe() }.start()
    }

    /** For a patient cover, once the app has answered: it now only waits so long for the rest. */
    fun giveUpLater() {
        if (leaving) return
        root.removeCallbacks(giveUp)
        root.postDelayed(giveUp, MAX_MS)
    }

    private fun breathe() {
        if (leaving) return
        breathing = ObjectAnimator.ofPropertyValuesHolder(icon,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, BREATH_SCALE),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, BREATH_SCALE),
        ).apply {
            duration = BREATH_MS
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    /**
     * For a screen that arrives in steps, each replacing the one before: call this with every
     * step. The cover goes once no further one has come for a moment, so that it hides them all.
     */
    fun dismissWhenSettled() {
        if (leaving) return
        root.removeCallbacks(settled)
        root.postDelayed(settled, SETTLE_MS)
    }

    /** Takes it away at once, for another cover to take over its views. */
    fun cancel() {
        leaving = true
        listOf(showProgress, leave, giveUp, settled).forEach(root::removeCallbacks)
        breathing?.cancel()
        breathing = null
        root.animate().cancel()
        root.isVisible = false
    }

    /** Fades away, though not before it has been up long enough to not just flash. */
    fun dismiss() {
        if (leaving) return
        leaving = true
        root.removeCallbacks(showProgress)
        root.removeCallbacks(giveUp)
        root.removeCallbacks(settled)
        root.postDelayed(leave, (MIN_MS - (SystemClock.uptimeMillis() - shownAt)).coerceAtLeast(0))
    }

    private fun fadeAway() {
        root.animate().alpha(0f).setDuration(EXIT_MS).withLayer().withEndAction {
            breathing?.cancel()
            breathing = null
            root.isVisible = false
        }.start()
    }

    companion object {
        private const val HAND_OVER_MS = 2_000L
        private var handedOverAt = -HAND_OVER_MS

        /** For a screen about to open another one, whose splash screen carries on from its own. */
        fun handOver() {
            handedOverAt = SystemClock.uptimeMillis()
        }

        private const val MIN_MS = 500L
        private const val MAX_MS = 10_000L
        private const val PROGRESS_AFTER_MS = 200L
        private const val SETTLE_MS = 500L
        private const val ENTER_MS = 350L
        private const val FADE_MS = 250L
        private const val EXIT_MS = 220L
        private const val BREATH_MS = 900L
        private const val ENTER_SCALE = 0.85f
        private const val BREATH_SCALE = 1.05f
    }
}
