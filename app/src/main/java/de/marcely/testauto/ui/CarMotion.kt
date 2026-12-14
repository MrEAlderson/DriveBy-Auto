package de.marcely.testauto.ui

import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import androidx.core.view.doOnPreDraw
import kotlin.math.max
import de.marcely.testauto.CarActivity
import de.marcely.testauto.session.CarSwitch

/**
 * How the car screens move, in one place: the media library ([CarActivity]), apps' own templated
 * car screens ([carapp.CarAppActivity]) and the playback view they share look and feel the same.
 * Change motion here, not in a screen.
 */
object CarMotion {
    const val OUT_MS = 60L
    const val IN_MS = 110L
    /** How visible the entries stay while one tab's take over from another's. */
    const val TAB_DIM = 0.45f
    /** A couple of frames. */
    private const val FRAMES_MS = 40L
    /** The longest new entries are waited for to be laid out, should that never be reported. */
    private const val LAYOUT_PATIENCE_MS = 600L
    /** A whole [Swap], with a little to spare. */
    const val SWAP_MS = OUT_MS + IN_MS + FRAMES_MS

    /** Switching apps ([CarSwitch]): the old one leaves, a short rest, the new one comes. */
    const val SWITCH_OUT_MS = 110L
    const val SWITCH_HOLD_MS = 60L
    const val SWITCH_IN_MS = 260L

    /** Android Auto's motion curve (emphasized decelerate). */
    val EMPHASIZED: Interpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)

    /**
     * A screen lying over another: from how far down (as a share of the height) it comes and to
     * where it leaves, and how fast. One that doesn't cover the whole way fades as well.
     */
    class Sheet(val shift: Float, val inMs: Long, val outMs: Long, val outCurve: Interpolator) {
        companion object {
            /** The playback view. Leaving it decelerates: it must move from the first frame. */
            val PLAYER = Sheet(0.1f, 280, 160, EMPHASIZED)
            /** The queue, and whatever else is opened from the player, over it. */
            val QUEUE = Sheet(1f, 320, 240, AccelerateDecelerateInterpolator())
            /** Search, its results and the letter keys, over the page they came from. */
            val PAGE = Sheet(0.25f, 240, 170, AccelerateInterpolator())
        }
    }

    /** Brings [view] up as a [sheet]. [end] doesn't run if something cuts the motion short. */
    fun sheetIn(view: View, sheet: Sheet, height: Int = view.height, end: () -> Unit = {}) {
        view.animate().cancel()
        view.translationY = height * sheet.shift
        view.alpha = if (sheet.shift < 1f) 0f else 1f
        view.animate().translationY(0f).alpha(1f).setStartDelay(0).setDuration(sheet.inMs)
            .setInterpolator(EMPHASIZED).withLayer().withEndAction { end() }.start()
    }

    /**
     * Takes [view] down and away, from wherever it is. [to] overrides how far it goes. [end]
     * doesn't run if something cuts the motion short.
     */
    fun sheetOut(view: View, sheet: Sheet, height: Int = view.height, to: Float = height * sheet.shift, end: () -> Unit) {
        view.animate().cancel()
        val away = view.animate().translationY(to).setStartDelay(0).setDuration(sheet.outMs).setInterpolator(sheet.outCurve)
        if (sheet.shift < 1f) away.alpha(0f)
        away.withLayer().withEndAction { end() }.start()
    }

    /**
     * Entries taking over from others within [host]. The new ones are built first, out of sight,
     * while the old ones stay as they are: building holds up the screen, and a screen held up
     * unchanged merely answers a moment later, where one held up mid-animation stutters or
     * stands there half empty. Then the old ones leave and the new ones come, one after the
     * other so that the two never show through each other. Nothing slides, whether it is a tab or
     * a folder that changes: movement catches a driver's eye. Where the new entries are there,
     * the old ones only dim for the exchange (a list blinking out and back catches it too);
     * with nothing to show yet they fade all the way.
     */
    class Swap(private val host: View) {
        /** The step to come. */
        private var next: Runnable? = null
        private var reveal: Runnable? = null
        private val ended = Runnable { isRunning = false }
        /** From [start] until the new entries are fully in. */
        var isRunning = false
            private set

        /** Whether the new entries are still to come in. */
        val isWaiting: Boolean get() = reveal != null

        /** Drops what was to come, leaving the views as they are. */
        fun cancel() {
            next?.let(host::removeCallbacks)
            next = null
            reveal = null
            host.removeCallbacks(ended)
            isRunning = false
        }

        /** Brings the waiting entries in now. */
        fun finish() {
            val now = reveal ?: return
            next?.let(host::removeCallbacks)
            now.run()
        }

        /**
         * @param leaving what shows now; [retire] takes one of them away.
         * @param arriving what takes over, made visible by [show] (it stays see-through until
         *   its turn).
         * @param dim entries for entries: the old ones dim rather than disappear.
         * @param hidden [arriving] isn't on screen yet (else it comes back from where it is).
         * @param isCurrent false once something else took over.
         */
        fun start(
            leaving: List<View>,
            arriving: View,
            dim: Boolean,
            hidden: Boolean,
            show: () -> Unit,
            retire: (View) -> Unit,
            isCurrent: () -> Boolean,
            onShown: () -> Unit = {},
        ) {
            cancel()
            isRunning = true
            val floor = if (dim) TAB_DIM else 0f
            val old = leaving.filter {
                it.animate().cancel()
                (it.alpha > 0f).also { shows -> if (!shows) retire(it) }
            }
            if (hidden) {
                arriving.animate().cancel()
                arriving.alpha = 0f
                arriving.translationX = 0f
            }
            show()
            val comeIn = Runnable {
                next = null
                reveal = null
                if (!isCurrent()) return@Runnable
                if (floor > 0f && old.isNotEmpty()) {
                    // Exchanged within one frame, at the same brightness: never an empty screen.
                    old.forEach(retire)
                    arriving.alpha = max(arriving.alpha, floor)
                }
                arriving.animate().alpha(1f).translationX(0f).setStartDelay(0).setDuration(IN_MS)
                    .setInterpolator(DecelerateInterpolator()).withLayer().start()
                host.postDelayed(ended, IN_MS)
                onShown()
            }
            reveal = comeIn
            var started = false
            val leave = Runnable {
                if (started || reveal !== comeIn) return@Runnable
                started = true
                next?.let(host::removeCallbacks)
                var time = 0L
                for (view in old) {
                    // One that was already on its way has less left to go.
                    val own = (OUT_MS * ((view.alpha - floor) / (1f - floor)).coerceIn(0f, 1f)).toLong()
                    time = max(time, own)
                    if (own == 0L) continue
                    val fade = view.animate().alpha(floor).setStartDelay(0).setDuration(own)
                        .setInterpolator(LinearInterpolator()).withLayer()
                    // A dimmed one stays until the new entries can take its place.
                    if (floor == 0f) fade.withEndAction { retire(view) }
                    fade.start()
                }
                next = comeIn
                if (time == 0L) comeIn.run() else host.postDelayed(comeIn, time)
            }
            next = leave
            host.postDelayed(leave, LAYOUT_PATIENCE_MS)
            // Once the new entries are built and laid out.
            arriving.doOnPreDraw { leave.run() }
        }
    }
}
