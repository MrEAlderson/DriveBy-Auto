@file:SuppressLint("RestrictedApi")

package de.marcely.testauto.carapp

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.Configuration
import android.location.Location
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.car.app.AppInfo
import androidx.car.app.FailureResponse
import androidx.car.app.HandshakeInfo
import androidx.car.app.IAppHost
import androidx.car.app.IAppManager
import androidx.car.app.ICarApp
import androidx.car.app.ICarHost
import androidx.car.app.IOnDoneCallback
import androidx.car.app.ISurfaceCallback
import android.support.v4.media.session.MediaSessionCompat
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.media.IMediaPlaybackHost
import androidx.car.app.constraints.IConstraintHost
import androidx.car.app.model.Alert
import androidx.car.app.model.TemplateWrapper
import androidx.car.app.navigation.INavigationHost
import androidx.car.app.navigation.INavigationManager
import androidx.car.app.navigation.model.Trip
import androidx.car.app.serialization.Bundleable
import androidx.car.app.versioning.CarAppApiLevels
import de.marcely.testauto.R
import de.marcely.testauto.setup.SpoofBridge

/**
 * A Car App Library host — the same role Android Auto plays for templated car apps (messaging,
 * navigation, POI, parking/charging, IoT, weather, settings…). Binds the app's CarAppService,
 * performs the handshake, drives its lifecycle and pulls templates, which [TemplateRenderer]
 * turns into Android Auto-style views.
 *
 * The handshake names Android Auto as the host when the AA Spoof module is active (apps only
 * accept allow-listed, Google-signed hosts); the module makes that identity check out.
 */
class CarAppHost(
    context: Context,
    private val component: ComponentName,
    listener: Listener,
) {
    interface Listener {
        fun onTemplate(wrapper: TemplateWrapper)
        fun onToast(text: CharSequence, duration: Int)
        fun onAlert(alert: Alert)
        fun onDismissAlert(id: Int)
        fun onSurfaceCallback(callback: ISurfaceCallback?)
        fun onStartCarApp(intent: Intent)
        fun onNavigationActive(active: Boolean)
        fun onTrip(trip: Trip) {}
        /** The app started or stopped listening through the microphone. */
        fun onMicrophone(recording: Boolean)
        /** The app asked for the microphone, which this app may not use yet. */
        fun needMicrophone()
        /** The running app is gone: what it showed no longer answers. A new start may follow. */
        fun onConnectionLost()
        fun onFinish()
        fun onFailure(message: String, unknownHost: Boolean)
        /** A templated media app handed over its media session (MediaPlaybackManager). */
        fun onMediaSession(token: MediaSessionCompat.Token)
    }

    /**
     * The screen. The car app holds our binders, and through them this host, for as long as it
     * likes: [destroy] cuts the way from here to the screen, which could not be freed otherwise.
     */
    @Volatile private var screen: Context? = context
    private var target: Listener? = listener
    /** For texts, which are also needed without the screen. */
    private val texts: Context = context.applicationContext

    private val main = Handler(Looper.getMainLooper())
    private val microphone: CarMicrophone = CarMicrophone(
        // Read when it arrives, not when it was sent: changes can overtake each other.
        onChange = { main.post { target?.onMicrophone(isListening()) } },
        onNoPermission = { deliver { needMicrophone() } },
    )

    private fun isListening(): Boolean = microphone.isRecording

    /** The user's own end to the recording. */
    fun stopMicrophone() = microphone.stop()
    private var carApp: ICarApp? = null
    private var appManager: IAppManager? = null
    private var bound = false
    private var resumed = false
        set(value) {
            field = value
            // Only a car screen in front may listen.
            microphone.allowed = value
        }
    private var ready = false
    private var deathsBeforeReady = 0
    /** An intent that came before the app could take it. */
    private var waitingIntent: Intent? = null
    /**
     * Which connection is the current one. Answers still on their way from an earlier one are
     * dropped. Like the rest of the connection's state, only changed on the main thread.
     */
    @Volatile private var generation = 0

    /** Car display configuration given to the app (size, density, night mode). */
    var configuration: Configuration = Configuration(context.resources.configuration)
        set(value) {
            field = value
            if (ready) call("onConfigurationChanged", { a, cb -> a.onConfigurationChanged(value, cb) })
        }

    // ---------------------------------------------------------------- lifecycle

    fun start() {
        deathsBeforeReady = 0
        bind()
    }

    private fun bind() {
        main.removeCallbacks(rebind)
        if (bound) return
        val ctx = screen ?: return
        LentCarApps.get(component)?.let { return useLent(it) }
        val intent = Intent(SERVICE_ACTION).setComponent(component)
        // Tells the module in the app that it is us: it then hides the app's own Android toasts.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) intent.identifier = HOST_ID
        bound = try {
            ctx.bindService(intent, connection, BIND_FLAGS)
        } catch (e: SecurityException) {
            false
        }
        if (!bound) {
            // Android keeps the connection registered all the same.
            try { ctx.unbindService(connection) } catch (_: Exception) {}
            target?.onFailure("Could not bind ${component.flattenToShortString()}", false)
        } else main.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS)
    }

    /** The service its own app bound for us ([LentCarApps]): no binding of ours to make or end. */
    private var lentNow: LentCarApps.Lent? = null

    private val lentDied = IBinder.DeathRecipient { main.post { connection.onBindingDied(component) } }

    private fun useLent(entry: LentCarApps.Lent) {
        try {
            entry.binder.linkToDeath(lentDied, 0)
        } catch (e: Exception) {
            target?.onFailure(why(R.string.cal_error_closed), false)
            return
        }
        lentNow = entry
        bound = true
        if (waitingIntent == null) waitingIntent = entry.start
        connection.onServiceConnected(component, entry.binder)
    }

    /** A service that crashes while being created never connects, so no callback would tell us. */
    private val connectTimeout = Runnable {
        stop()
        target?.onFailure(why(R.string.cal_error_not_started), false)
    }

    /** An app that throws while checking the handshake never answers it (the calls are one-way). */
    private val startTimeout = Runnable {
        stop()
        target?.onFailure(why(R.string.cal_error_no_answer), false)
    }

    /** After a binding has died: a named one, so that [stop] can call it off. */
    private val rebind = Runnable { bind() }

    private fun cancelTimeouts() {
        main.removeCallbacks(connectTimeout)
        main.removeCallbacks(startTimeout)
    }

    fun stop() {
        cancelTimeouts()
        main.removeCallbacks(rebind)
        if (ready) {
            call("onAppPause", { a, cb -> a.onAppPause(cb) })
            call("onAppStop", { a, cb -> a.onAppStop(cb) })
        }
        // Whatever is still to come belongs to the connection that ends here.
        generation++
        ready = false
        resumed = false
        val wasLent = lentNow
        if (wasLent != null) {
            lentNow = null
            try { wasLent.binder.unlinkToDeath(lentDied, 0) } catch (_: Exception) {}
        } else if (bound) try { screen?.unbindService(connection) } catch (_: Exception) {}
        bound = false
        carApp = null
        appManager = null
        CarAppNavigationEvents.notifyEnded(component.packageName)
    }

    /** For good: the screen is going away. */
    /** [keepLent]: a lent service ([LentCarApps]) stays lent, for a screen taking over. */
    fun destroy(keepLent: Boolean = false) {
        if (!keepLent) LentCarApps.get(component)?.let { LentCarApps.giveBack(component, it) }
        stop()
        screen = null
        target = null
    }

    fun resume() {
        resumed = true
        if (ready) call("onAppResume", { a, cb -> a.onAppResume(cb) })
    }

    fun pause() {
        resumed = false
        if (ready) call("onAppPause", { a, cb -> a.onAppPause(cb) })
    }

    fun newIntent(intent: Intent) {
        if (ready) call("onNewIntent", { a, cb -> a.onNewIntent(intent, cb) })
        else waitingIntent = intent
    }

    /** The driver ends the guidance: the app is asked to stop. */
    fun stopNavigation() {
        call("getNavigationManager", { a, cb -> a.getManager("navigation", cb) }) { result ->
            val manager = result?.get() as? INavigationManager ?: return@call
            try { manager.onStopNavigation(callback("onStopNavigation")) } catch (e: Exception) { Log.w(TAG, "stopNavigation", e) }
        }
    }

    /** Back key: the app pops its own screen stack and invalidates. */
    fun back() {
        val m = appManager ?: return
        try { m.onBackPressed(callback("onBackPressed")) } catch (e: Exception) { Log.w(TAG, "back", e) }
    }

    fun requestTemplate() {
        val m = appManager ?: return
        val asked = generation
        try {
            // Unpacked where it arrives, off the main thread: templates can be large.
            m.getTemplate(callback("getTemplate", onMain = false) { result ->
                val wrapper = result?.get() as? TemplateWrapper ?: return@callback
                AndroidAutoWidgets.standardize(wrapper)
                main.post { if (asked == generation) target?.onTemplate(wrapper) }
            })
        } catch (e: Exception) {
            Log.w(TAG, "getTemplate", e)
        }
    }

    // ---------------------------------------------------------------- connection & handshake

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            main.removeCallbacks(connectTimeout)
            carApp = ICarApp.Stub.asInterface(service)
            main.removeCallbacks(startTimeout)
            main.postDelayed(startTimeout, START_TIMEOUT_MS)
            handshake()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            // App process died; the system rebinds when it restarts and we handshake again.
            // Dying before it ever got ready means the service can't start (e.g. an app that
            // declares a car service its build doesn't contain): give up instead of looping.
            if (!ready && ++deathsBeforeReady >= MAX_STARTUP_DEATHS) {
                stop()
                target?.onFailure(why(R.string.cal_error_stopped), false)
                return
            }
            val wasReady = ready
            generation++
            ready = false
            microphone.stop()
            carApp = null
            appManager = null
            if (wasReady) {
                // The system may bring it back, but need not: not waited for without end.
                cancelTimeouts()
                main.postDelayed(connectTimeout, RECONNECT_TIMEOUT_MS)
                target?.onConnectionLost()
            }
        }

        override fun onBindingDied(name: ComponentName) {
            val wasReady = ready
            val wasResumed = resumed
            stop()
            if (wasReady) target?.onConnectionLost()
            else if (++deathsBeforeReady >= MAX_STARTUP_DEATHS) {
                target?.onFailure(why(R.string.cal_error_stopped), false)
                return
            }
            // The screen is as much on show for the new connection as it was for this one.
            resumed = wasResumed
            main.postDelayed(rebind, REBIND_MS)
        }

        override fun onNullBinding(name: ComponentName) {
            stop()
            target?.onFailure(why(R.string.cal_error_refused), false)
        }
    }

    private fun handshake() {
        call("getAppInfo", { a, cb -> a.getAppInfo(cb) }) { result ->
            val info = result?.get() as? AppInfo
            val ours = CarAppApiLevels.getLatest()
            val level = minOf(info?.latestCarAppApiLevel ?: ours, ours)
            if (info != null && level < info.minCarAppApiLevel) {
                fail(texts.getString(R.string.cal_error_api_level, info.minCarAppApiLevel, ours), false)
                return@call
            }
            val ctx = screen ?: return@call
            val hostPackage = if (SpoofBridge.active(ctx)) SpoofBridge.GEARHEAD else ctx.packageName
            val hs = Bundleable.create(HandshakeInfo(hostPackage, level))
            call("onHandshakeCompleted", { a, cb -> a.onHandshakeCompleted(hs, cb) }) {
                create()
            }
        }
    }

    private fun create() {
        val intent = Intent(SERVICE_ACTION).setComponent(component)
        call("onAppCreate", { a, cb -> a.onAppCreate(carHost, intent, configuration, cb) }) {
            call("getManager", { a, cb -> a.getManager("app", cb) }) { result ->
                appManager = result?.get() as? IAppManager
                main.removeCallbacks(startTimeout)
                ready = true
                deathsBeforeReady = 0
                call("onAppStart", { a, cb -> a.onAppStart(cb) })
                if (resumed) call("onAppResume", { a, cb -> a.onAppResume(cb) })
                waitingIntent?.let {
                    waitingIntent = null
                    newIntent(it)
                }
                requestTemplate()
            }
        }
    }

    // ---------------------------------------------------------------- host binders served to the app

    /** Passes something the app asked for on to the screen, while the app is connected. */
    private fun deliver(what: Listener.() -> Unit) {
        main.post { if (bound) target?.what() }
    }

    private val appHost = object : IAppHost.Stub() {
        override fun invalidate() = main.post { requestTemplate() }.let {}
        override fun showToast(text: CharSequence?, duration: Int) {
            if (text != null) deliver { onToast(text, duration) }
        }
        override fun setSurfaceCallback(callback: ISurfaceCallback?) {
            deliver { onSurfaceCallback(callback) }
        }
        override fun sendLocation(location: Location?) {}
        override fun showAlert(alert: Bundleable?) {
            val a = try { alert?.get() as? Alert } catch (_: Exception) { null } ?: return
            deliver { onAlert(a) }
        }
        override fun dismissAlert(id: Int) = deliver { onDismissAlert(id) }
        override fun openMicrophone(request: Bundleable?): Bundleable? =
            screen?.let { microphone.open(it.applicationContext, request) }
        override fun getInterfaceVersion() = IAppHost.VERSION
    }

    private val navigationHost = object : INavigationHost.Stub() {
        override fun navigationStarted() = deliver {
            CarAppNavigationEvents.notifyActive(component.packageName, true)
            onNavigationActive(true)
        }
        override fun navigationEnded() = deliver {
            CarAppNavigationEvents.notifyActive(component.packageName, false)
            onNavigationActive(false)
        }
        override fun updateTrip(trip: Bundleable?) {
            val t = try { trip?.get() as? Trip } catch (_: Exception) { null } ?: return
            deliver {
                CarAppNavigationEvents.notifyTrip(component.packageName, t)
                onTrip(t)
            }
        }
        override fun setVoiceAssistantCapabilities(capabilities: Bundleable?) {}
        override fun getInterfaceVersion() = INavigationHost.VERSION
    }

    /** Parked limits, as Android Auto allows them while the car is stopped. */
    private val constraintHost = object : IConstraintHost.Stub() {
        override fun getContentLimit(type: Int): Int = when (type) {
            ConstraintManager.CONTENT_LIMIT_TYPE_PANE -> 4
            ConstraintManager.CONTENT_LIMIT_TYPE_ROUTE_LIST -> 3
            ConstraintManager.CONTENT_LIMIT_TYPE_PLACE_LIST -> 6
            else -> 100
        }
        override fun isAppDrivenRefreshEnabled() = true
        override fun getInterfaceVersion() = IConstraintHost.VERSION
    }

    private val mediaPlaybackHost = object : IMediaPlaybackHost.Stub() {
        override fun registerMediaSessionToken(token: Bundleable?) {
            val t = try { token?.get() as? MediaSessionCompat.Token } catch (_: Exception) { null } ?: return
            deliver { onMediaSession(t) }
        }
        override fun getInterfaceVersion() = IMediaPlaybackHost.VERSION
    }

    private val carHost = object : ICarHost.Stub() {
        override fun startCarApp(intent: Intent) = deliver { onStartCarApp(intent) }
        override fun getHost(type: String?): IBinder? = when (type) {
            "app" -> appHost
            "navigation" -> navigationHost
            "constraints" -> constraintHost
            "media_playback" -> mediaPlaybackHost
            else -> null
        }
        override fun finish() = deliver { onFinish() }
        override fun getInterfaceVersion() = ICarHost.VERSION
    }

    // ---------------------------------------------------------------- plumbing

    private fun call(
        name: String,
        block: (ICarApp, IOnDoneCallback) -> Unit,
        onSuccess: ((Bundleable?) -> Unit)? = null,
    ) {
        val app = carApp ?: return
        try {
            block(app, callback(name, onSuccess = onSuccess))
        } catch (e: Exception) {
            Log.w(TAG, name, e)
            fail("${component.packageName}: $name failed (${e.javaClass.simpleName})", false)
        }
    }

    /**
     * The answer to a call to the app. [onSuccess] runs on the main thread unless [onMain] says
     * otherwise, and not at all if the connection it was asked over has ended.
     */
    private fun callback(
        name: String,
        onMain: Boolean = true,
        onSuccess: ((Bundleable?) -> Unit)? = null,
    ) = object : IOnDoneCallback.Stub() {
        private val asked = generation

        override fun onSuccess(response: Bundleable?) {
            if (onSuccess == null) return
            val take = Runnable {
                if (asked != generation) return@Runnable
                try {
                    onSuccess(response)
                } catch (e: Exception) {
                    Log.w(TAG, "$name result", e)
                    fail("${component.packageName}: unreadable $name result (${e.message})", false, asked)
                }
            }
            if (onMain) main.post(take) else take.run()
        }

        override fun onFailure(response: Bundleable?) {
            val failure = try { response?.get() as? FailureResponse } catch (_: Exception) { null }
            val trace = failure?.stackTrace.orEmpty()
            Log.w(TAG, "$name failed: $trace")
            // Lifecycle calls failing is not fatal; the handshake / create chain is.
            if (name in FATAL_CALLS) {
                // Two ways of saying that it doesn't take us for a car host it trusts.
                fail(trace.lineSequence().firstOrNull()?.take(300) ?: "$name failed",
                    trace.contains("Unknown host") || trace.contains("Claimed host package name"), asked)
            }
        }

        override fun getInterfaceVersion() = IOnDoneCallback.VERSION
    }

    /** What went wrong with the app, for the user to read. */
    private fun why(text: Int): String = texts.getString(text, component.packageName)

    private fun fail(message: String, unknownHost: Boolean, asked: Int = generation) = main.post {
        if (asked != generation) return@post
        cancelTimeouts()
        target?.onFailure(message, unknownHost)
    }

    companion object {
        private const val TAG = "CarAppHost"
        private const val MAX_STARTUP_DEATHS = 2
        private const val CONNECT_TIMEOUT_MS = 8000L
        private const val START_TIMEOUT_MS = 20_000L
        private const val RECONNECT_TIMEOUT_MS = 15_000L
        private const val REBIND_MS = 1000L
        /** The same as in the module's HostedToasts. */
        private const val HOST_ID = "testauto:car-app-host"
        const val SERVICE_ACTION = "androidx.car.app.CarAppService"
        /**
         * As Android Auto binds: the car app, which has no screen of its own, may do what its host
         * on screen may. Without this, Android 11 and newer refuse it the phone's location, even
         * where it holds the permission.
         */
        private val BIND_FLAGS = Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Context.BIND_INCLUDE_CAPABILITIES else 0
        private val FATAL_CALLS = setOf("getAppInfo", "onHandshakeCompleted", "onAppCreate", "getManager")
    }
}
