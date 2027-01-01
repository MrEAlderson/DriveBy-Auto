package de.marcely.testauto.projection

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Binder
import android.os.DeadObjectException
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import de.marcely.testauto.R
import kotlin.math.roundToInt

/**
 * Hosts Google Maps' car UI, which renders through the private `ICarProjection` protocol.
 *
 * We bind Maps' exported projection service, hand it a [Surface] to draw into, and drive the
 * projection lifecycle over Binder. Maps creates its own window on that surface, so its pixels land
 * wherever the surface is shown (a SurfaceView in [CarProjectionActivity]).
 *
 * Maps enforces a `CAPTURE_VIDEO_OUTPUT` signature-permission check on the binding host inside its
 * own process, so on a stock phone `onSetup` is rejected. Getting past it needs root: the :aahook
 * module grants exactly that check to our uid inside Maps. The protocol here is identical either way.
 */
class ProjectionHost(
    context: Context,
    private val component: ComponentName,
    private val listener: Listener,
) {
    interface Listener {
        /** Maps was told to start drawing. */
        fun onStarted()
        fun onError(message: String)
        /** The connection to Maps is gone. This host is of no further use. */
        fun onConnectionLost()
    }

    private val context = context.applicationContext
    private val worker = HandlerThread("projection-host").apply { start() }
    private val handler = Handler(worker.looper)
    private val main = Handler(Looper.getMainLooper())
    /** After [stop] there is nothing left to report: the screen may have another host by now. */
    @Volatile private var stopped = false

    /** Tells the listener on the main thread, which is also where [stop] is called. */
    private fun report(what: Listener.() -> Unit) {
        main.post { if (!stopped) listener.what() }
    }

    private var connection: ServiceConnection? = null
    @Volatile private var service: IBinder? = null
    @Volatile private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var densityDpi = 0
    @Volatile private var night = false
    private var startIntent = Intent()

    // ---- host-side Binder stubs Maps calls back into ----

    /**
     * ICarProjectionCallback: Maps asks for the frame rate; its other calls, which signal
     * readiness and connection state, we just acknowledge.
     */
    private val callback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            reply?.writeNoException()
            // Left unanswered Maps reads 0, and draws its map at its default of 30.
            if (code == CarProjection.TX_CALLBACK_GET_FRAME_RATE) reply?.writeInt(displayFrameRate())
            return true
        }
    }

    /** ICarDisplay: returns the car UI capabilities the legacy UI reads. */
    private val carDisplay = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            reply?.writeNoException()
            if (code == CarProjection.TX_DISPLAY_GET_CAR_UI_INFO) {
                reply?.writeInt(1)
                reply?.let { CarProjection.writeCarUiInfo(it) }
            }
            return true
        }
    }

    /** ICarDisplayManager: hands back the single [carDisplay]. */
    private val carDisplayManager = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            reply?.writeNoException()
            if (code == CarProjection.TX_DISPLAY_MANAGER_GET_DISPLAY) reply?.writeStrongBinder(carDisplay)
            return true
        }
    }

    /** ICar: Maps reads CarInfo/CarUiInfo and the display manager before it draws. */
    private val car = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            when (code) {
                CarProjection.TX_CAR_GET_CAR_INFO -> {
                    reply?.writeNoException(); reply?.writeInt(1); reply?.let { CarProjection.writeCarInfo(it) }
                }
                CarProjection.TX_CAR_GET_CAR_UI_INFO -> {
                    reply?.writeNoException(); reply?.writeInt(1); reply?.let { CarProjection.writeCarUiInfo(it) }
                }
                CarProjection.TX_CAR_GET_DISPLAY_MANAGER -> {
                    reply?.writeNoException(); reply?.writeStrongBinder(carDisplayManager)
                }
                else -> reply?.writeNoException()
            }
            return true
        }
    }

    private fun displayFrameRate(): Int = context.getSystemService(DisplayManager::class.java)
        .getDisplay(Display.DEFAULT_DISPLAY).refreshRate.roundToInt()

    // ---- lifecycle ----

    /** [startIntent] is what Maps' car screen is started with: empty, or a destination. */
    fun start(surface: Surface, width: Int, height: Int, densityDpi: Int, night: Boolean, startIntent: Intent) {
        this.startIntent = startIntent
        this.night = night
        this.surface = surface
        this.width = width
        this.height = height
        this.densityDpi = densityDpi
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                service = binder
                handler.post { onConnected(binder) }
            }
            override fun onServiceDisconnected(name: ComponentName) {
                service = null
                status("projection service disconnected")
                report { onConnectionLost() }
            }
            override fun onBindingDied(name: ComponentName) {
                service = null
                status("projection binding died")
                report { onConnectionLost() }
            }
            override fun onNullBinding(name: ComponentName) {
                error(context.getString(R.string.proj_refused))
            }
        }
        connection = conn
        // By the identifier :aahook knows that the host is us and not a real car. Data would not do:
        // Android 13 blocks intents to another app that don't match the service's intent filter.
        val intent = Intent().setComponent(component)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) intent.identifier = HOST_ID
        val bound = try {
            // With our while-in-use location passed on: Maps has no screen of its own here to have it by.
            var flags = Context.BIND_AUTO_CREATE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) flags = flags or Context.BIND_INCLUDE_CAPABILITIES
            context.bindService(intent, conn, flags)
        } catch (t: Throwable) {
            error("bind threw: ${t.message ?: t.javaClass.simpleName}")
            false
        }
        if (!bound) {
            connection = null
            // Android keeps the connection registered all the same.
            runCatching { context.unbindService(conn) }
            error("could not bind ${component.flattenToShortString()}")
        }
    }

    private fun onConnected(binder: IBinder) {
        status("bound Maps projection service")
        if (!onSetup(binder)) return
        val surface = surface ?: return
        if (!transactProjectionStart(binder, surface)) return
        resume()
        status("projection started")
        report { onStarted() }
    }

    /** onSetup (tx 1): registers our callback and ICar binders. Rejected without the permission. */
    private fun onSetup(binder: IBinder): Boolean = transact("onSetup", binder, CarProjection.TX_ON_SETUP) { data ->
        data.writeInterfaceToken(CarProjection.PROJECTION)
        data.writeStrongBinder(callback)
        data.writeStrongBinder(car)
    }

    private fun transactProjectionStart(binder: IBinder, surface: Surface): Boolean =
        transact("onProjectionStart", binder, CarProjection.TX_ON_PROJECTION_START) { data ->
            CarProjection.writeProjectionStart(data, surface, width, height, densityDpi, night, startIntent)
        }

    /** Switches Maps between its day and night colours. */
    fun setNight(night: Boolean) {
        if (night == this.night) return
        this.night = night
        // Not connected yet: the projection starts with it.
        val binder = service ?: return
        handler.post {
            val surface = surface ?: return@post
            transact("onConfigurationChanged", binder, CarProjection.TX_ON_CONFIGURATION_CHANGED) { data ->
                CarProjection.writeConfigurationChanged(data, surface, width, height, densityDpi, night)
            }
        }
    }

    /** onProjectionResume (tx 4): Maps stays stopped after onProjectionStart until this. */
    fun resume() {
        val binder = service ?: return
        handler.post {
            transact("onProjectionResume", binder, CarProjection.TX_ON_PROJECTION_RESUME) { data ->
                data.writeInterfaceToken(CarProjection.PROJECTION)
                data.writeInt(CarProjection.DISPLAY_ID)
            }
        }
    }

    fun pause() {
        val binder = service ?: return
        handler.post {
            transact("onProjectionPause", binder, CarProjection.TX_ON_PROJECTION_PAUSE) { data ->
                data.writeInterfaceToken(CarProjection.PROJECTION)
                data.writeInt(CarProjection.DISPLAY_ID)
            }
        }
    }

    // ---- input forwarding ----

    fun sendMotion(event: MotionEvent) {
        val binder = service ?: return
        val copy = toCarEvent(event)
        handler.post {
            transact("onMotionEvent", binder, CarProjection.TX_ON_MOTION_EVENT, oneWay = true) { data ->
                data.writeInterfaceToken(CarProjection.PROJECTION)
                data.writeInt(CarProjection.DISPLAY_ID)
                data.writeInt(1)
                copy.writeToParcel(data, 0)
            }
            copy.recycle()
        }
    }

    /**
     * Rebuilds [event] as a clean car-display touch: surface-local coordinates, identity transform,
     * plain touchscreen source, no device id. A real touchscreen event carries the phone display's
     * rotation/offset transform (and raw device coordinates) through the parcel; Maps applies those
     * on its unrotated car display, so real taps landed in the wrong place while `adb input` (which
     * has an identity transform) worked.
     */
    private fun toCarEvent(event: MotionEvent): MotionEvent {
        val n = event.pointerCount
        val props = Array(n) { MotionEvent.PointerProperties().also { p -> event.getPointerProperties(it, p) } }
        val coords = Array(n) { MotionEvent.PointerCoords().also { c -> event.getPointerCoords(it, c) } }
        props.forEach { it.toolType = MotionEvent.TOOL_TYPE_FINGER }
        return MotionEvent.obtain(
            event.downTime, event.eventTime, event.action, n, props, coords,
            event.metaState, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
    }

    fun sendKey(event: KeyEvent) {
        val binder = service ?: return
        handler.post {
            transact("onKeyEvent", binder, CarProjection.TX_ON_KEY_EVENT, oneWay = true) { data ->
                data.writeInterfaceToken(CarProjection.PROJECTION)
                data.writeInt(CarProjection.DISPLAY_ID)
                data.writeInt(1)
                event.writeToParcel(data, 0)
            }
        }
    }

    fun stop() {
        stopped = true
        val binder = service
        if (binder != null) {
            handler.post {
                transact("onProjectionStop", binder, CarProjection.TX_ON_PROJECTION_STOP, oneWay = true) { data ->
                    data.writeInterfaceToken(CarProjection.PROJECTION)
                    data.writeInt(CarProjection.DISPLAY_ID)
                }
            }
        }
        connection?.let { runCatching { context.unbindService(it) } }
        connection = null
        service = null
        surface = null
        worker.quitSafely()
    }

    private inline fun transact(
        name: String,
        binder: IBinder,
        code: Int,
        oneWay: Boolean = false,
        write: (Parcel) -> Unit,
    ): Boolean {
        val data = Parcel.obtain()
        val reply = if (oneWay) null else Parcel.obtain()
        return try {
            write(data)
            binder.transact(code, data, reply, if (oneWay) IBinder.FLAG_ONEWAY else 0)
            reply?.readException()
            Log.i(TAG, "$name ok")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "$name failed", t)
            // Maps is gone, which is no error of the projection's: it is connected anew.
            if (t is DeadObjectException) report { onConnectionLost() }
            else error("$name failed: ${t.message ?: t.javaClass.simpleName}")
            false
        } finally {
            data.recycle()
            reply?.recycle()
        }
    }

    private fun status(text: String) {
        Log.i(TAG, text)
    }

    private fun error(message: String) {
        Log.w(TAG, message)
        report { onError(message) }
    }

    private companion object {
        const val TAG = "ProjectionHost"
        /** Matches MapsFullLayout in :aahook. */
        const val HOST_ID = "testauto:projection-host"
    }
}
