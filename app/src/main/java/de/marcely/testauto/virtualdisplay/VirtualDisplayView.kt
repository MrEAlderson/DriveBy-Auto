package de.marcely.testauto.virtualdisplay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import java.util.concurrent.Executors

/**
 * A view showing a virtual display of its own size, onto which activities can be started: they
 * look and work like a part of the view's screen. Needs root ([RootBridge]).
 *
 * The display lives until [release], also while the view's surface is gone (the screen in the
 * background). A [TextureView], so that it can move, fade and be clipped like any view.
 */
class VirtualDisplayView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {

    /** [launch]'s activity could not be shown (no root, or the system refused). */
    var onFailed: (noRoot: Boolean) -> Unit = {}
    /** The activity is on its way onto the display. */
    var onStarted: () -> Unit = {}
    /** Something new has been drawn on the display. */
    var onFrame: () -> Unit = {}
    /** Everything on the display has closed. */
    var onEmpty: () -> Unit = {}

    /**
     * Whether an app which passes on to a window on the default display is followed: that window
     * is moved here ([RootBridge.start]).
     */
    var followHandOff = false

    /** Until then the display may stand empty while a hand-off is followed. */
    private var handOffUntil = 0L

    /** The display's dpi, given the one of the view's screen. */
    var densityFor: (screenDpi: Int) -> Int = { it }
        set(value) {
            field = value
            if (width > 0 && height > 0) display?.resize(width, height, densityDpi())
        }

    private fun densityDpi() = densityFor(resources.displayMetrics.densityDpi)

    private var display: VirtualDisplay? = null
    private var surface: Surface? = null
    private var pending: LaunchTarget? = null
    private var pendingNext: LaunchTarget? = null
    private var released = false
    private var hadContent = false
    private var emptyChecks = 0
    /** Something was started on the display, which is watched for closing. */
    private var watching = false
    private val main = Handler(Looper.getMainLooper())
    /** Blocking calls to the helper, in order. */
    private val worker = Executors.newSingleThreadExecutor()

    private val watch = object : Runnable {
        override fun run() {
            val id = display?.display?.displayId ?: return
            worker.execute {
                val tasks = RootBridge.taskCount(id)
                main.post {
                    if (released) return@post
                    if (tasks > 0) {
                        hadContent = true
                        emptyChecks = 0
                    } else if (tasks == 0) {
                        emptyChecks++
                    }
                    // Twice in a row: between two activities there may briefly be none. Nothing
                    // ever appearing counts too, after longer.
                    if (emptyChecks >= (if (hadContent) 2 else 12) &&
                        SystemClock.uptimeMillis() >= handOffUntil) onEmpty()
                    // Less often while all is well.
                    else watchIn(if (tasks > 0) SETTLED_WATCH_MS else WATCH_MS)
                }
            }
        }
    }

    init {
        surfaceTextureListener = this
        isFocusable = true
    }

    /** The next look, unless nobody can see the screen: it is made up when it comes back. */
    private fun watchIn(delay: Long, visible: Boolean = windowVisibility == VISIBLE) {
        main.removeCallbacks(watch)
        if (watching && !released && visible) main.postDelayed(watch, delay)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        watchIn(WATCH_MS, visibility == VISIBLE)
    }

    /**
     * Starts [target] on the display, as soon as the view has its size. Once that is started,
     * [next] is too, such as to tell it what to show.
     */
    fun launch(target: LaunchTarget, next: LaunchTarget? = null) {
        pending = target
        pendingNext = next
        launchPending()
    }

    /** The system's back button, for what is on the display. */
    fun pressBack() {
        val id = display?.display?.displayId ?: return
        RootBridge.sendKey(KeyEvent.KEYCODE_BACK, id)
    }

    /** Closes the display and with it what runs there. The view can't be used afterwards. */
    fun release() {
        if (released) return
        released = true
        main.removeCallbacks(watch)
        display?.release()
        display = null
        surface?.release()
        surface = null
        worker.shutdown()
    }

    private fun launchPending() {
        val id = display?.display?.displayId ?: return
        val target = pending ?: return
        pending = null
        val next = pendingNext
        pendingNext = null
        val app = context.applicationContext
        val follow = followHandOff
        worker.execute {
            val connected = RootBridge.connect(app)
            val started = connected && RootBridge.start(target, id, follow)
            // Should it fail, what did start still shows.
            if (started && next != null) RootBridge.start(next, id)
            main.post {
                if (released) return@post
                if (started) {
                    if (follow) handOffUntil = SystemClock.uptimeMillis() + RootProtocol.HAND_OFF_MS
                    onStarted()
                    watching = true
                    watchIn(WATCH_MS)
                } else onFailed(!connected)
            }
        }
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (released || width <= 0 || height <= 0) return
        texture.setDefaultBufferSize(width, height)
        val target = Surface(texture)
        surface = target
        val dpi = densityDpi()
        val existing = display
        if (existing != null) {
            existing.resize(width, height, dpi)
            existing.surface = target
        } else {
            val manager = context.getSystemService(DisplayManager::class.java)
            display = try {
                // Private to this app, showing only what is put there.
                manager.createVirtualDisplay("TestAuto embedded", width, height, dpi, target,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)
            } catch (_: Exception) {
                null
            }
            if (display == null) {
                onFailed(false)
                return
            }
        }
        launchPending()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        texture.setDefaultBufferSize(width, height)
        display?.resize(width, height, densityDpi())
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        display?.surface = null
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = onFrame()

    /** Touches go to the display, whose coordinates are this view's. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val id = display?.display?.displayId ?: return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        // Built anew from the local coordinates: the original still knows where on the screen it was.
        val count = event.pointerCount
        val properties = Array(count) { i -> MotionEvent.PointerProperties().also { event.getPointerProperties(i, it) } }
        val coordinates = Array(count) { i -> MotionEvent.PointerCoords().also { event.getPointerCoords(i, it) } }
        val local = MotionEvent.obtain(event.downTime, event.eventTime, event.action, count, properties, coordinates,
            event.metaState, event.buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        RootBridge.sendMotion(local, id)
        local.recycle()
        return true
    }

    private companion object {
        const val WATCH_MS = 400L
        const val SETTLED_WATCH_MS = 1000L
    }
}
