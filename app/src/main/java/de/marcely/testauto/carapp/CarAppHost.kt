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
import androidx.car.app.serialization.Bundleable
import androidx.car.app.versioning.CarAppApiLevels
import de.marcely.testauto.SpoofBridge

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
    private val ctx: Context,
    private val component: ComponentName,
    private val listener: Listener,
) {
    interface Listener {
        fun onTemplate(wrapper: TemplateWrapper)
        fun onToast(text: CharSequence, duration: Int)
        fun onAlert(alert: Alert)
        fun onDismissAlert(id: Int)
        fun onSurfaceCallback(callback: ISurfaceCallback?)
        fun onStartCarApp(intent: Intent)
        fun onNavigationActive(active: Boolean)
        fun onFinish()
        fun onFailure(message: String, unknownHost: Boolean)
        /** A templated media app handed over its media session (MediaPlaybackManager). */
        fun onMediaSession(token: MediaSessionCompat.Token)
    }

    private val main = Handler(Looper.getMainLooper())
    private var carApp: ICarApp? = null
    private var appManager: IAppManager? = null
    private var bound = false
    private var resumed = false
    private var ready = false
    private var deathsBeforeReady = 0
    /** An intent that came before the app could take it. */
    private var waitingIntent: Intent? = null

    /** Car display configuration given to the app (size, density, night mode). */
    var configuration: Configuration = Configuration(ctx.resources.configuration)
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
        if (bound) return
        val intent = Intent(SERVICE_ACTION).setComponent(component)
        bound = try {
            ctx.bindService(intent, connection, BIND_FLAGS)
        } catch (e: SecurityException) {
            false
        }
        if (!bound) listener.onFailure("Could not bind ${component.flattenToShortString()}", false)
        else main.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS)
    }

    /** A service that crashes while being created never connects, so no callback would tell us. */
    private val connectTimeout = Runnable {
        stop()
        listener.onFailure("${component.packageName} did not start its car screen", false)
    }

    /** An app that throws while checking the handshake never answers it (the calls are one-way). */
    private val startTimeout = Runnable {
        stop()
        listener.onFailure("${component.packageName} did not answer the car connection", false)
    }

    private fun cancelTimeouts() {
        main.removeCallbacks(connectTimeout)
        main.removeCallbacks(startTimeout)
    }

    fun stop() {
        cancelTimeouts()
        if (ready) {
            call("onAppPause", { a, cb -> a.onAppPause(cb) })
            call("onAppStop", { a, cb -> a.onAppStop(cb) })
        }
        ready = false
        resumed = false
        if (bound) try { ctx.unbindService(connection) } catch (_: Exception) {}
        bound = false
        carApp = null
        appManager = null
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

    /** Back key: the app pops its own screen stack and invalidates. */
    fun back() {
        val m = appManager ?: return
        try { m.onBackPressed(callback("onBackPressed")) } catch (e: Exception) { Log.w(TAG, "back", e) }
    }

    fun requestTemplate() {
        val m = appManager ?: return
        try {
            m.getTemplate(callback("getTemplate") { result ->
                val wrapper = result?.get() as? TemplateWrapper ?: return@callback
                main.post { listener.onTemplate(wrapper) }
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
                listener.onFailure("${component.packageName} stopped while starting its car screen", false)
                return
            }
            ready = false
            carApp = null
            appManager = null
        }

        override fun onBindingDied(name: ComponentName) {
            stop()
            if (deathsBeforeReady >= MAX_STARTUP_DEATHS) return
            main.postDelayed({ bind() }, 1000)
        }

        override fun onNullBinding(name: ComponentName) {
            listener.onFailure("${component.packageName} refused the car connection", false)
        }
    }

    private fun handshake() {
        call("getAppInfo", { a, cb -> a.getAppInfo(cb) }) { result ->
            val info = result?.get() as? AppInfo
            val ours = CarAppApiLevels.getLatest()
            val level = minOf(info?.latestCarAppApiLevel ?: ours, ours)
            if (info != null && level < info.minCarAppApiLevel) {
                fail("This app needs car API level ${info.minCarAppApiLevel}; this host supports $ours.", false)
                return@call
            }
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

    private val appHost = object : IAppHost.Stub() {
        override fun invalidate() = main.post { requestTemplate() }.let {}
        override fun showToast(text: CharSequence?, duration: Int) {
            if (text != null) main.post { listener.onToast(text, duration) }
        }
        override fun setSurfaceCallback(callback: ISurfaceCallback?) {
            main.post { listener.onSurfaceCallback(callback) }
        }
        override fun sendLocation(location: Location?) {}
        override fun showAlert(alert: Bundleable?) {
            val a = try { alert?.get() as? Alert } catch (_: Exception) { null } ?: return
            main.post { listener.onAlert(a) }
        }
        override fun dismissAlert(id: Int) = main.post { listener.onDismissAlert(id) }.let {}
        override fun openMicrophone(request: Bundleable?): Bundleable? = null
        override fun getInterfaceVersion() = IAppHost.VERSION
    }

    private val navigationHost = object : INavigationHost.Stub() {
        override fun navigationStarted() = main.post { listener.onNavigationActive(true) }.let {}
        override fun navigationEnded() = main.post { listener.onNavigationActive(false) }.let {}
        override fun updateTrip(trip: Bundleable?) {}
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
            main.post { listener.onMediaSession(t) }
        }
        override fun getInterfaceVersion() = IMediaPlaybackHost.VERSION
    }

    private val carHost = object : ICarHost.Stub() {
        override fun startCarApp(intent: Intent) = main.post { listener.onStartCarApp(intent) }.let {}
        override fun getHost(type: String?): IBinder? = when (type) {
            "app" -> appHost
            "navigation" -> navigationHost
            "constraints" -> constraintHost
            "media_playback" -> mediaPlaybackHost
            else -> null
        }
        override fun finish() = main.post { listener.onFinish() }.let {}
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
            block(app, callback(name, onSuccess))
        } catch (e: Exception) {
            Log.w(TAG, name, e)
            fail("${component.packageName}: $name failed (${e.javaClass.simpleName})", false)
        }
    }

    private fun callback(name: String, onSuccess: ((Bundleable?) -> Unit)? = null) = object : IOnDoneCallback.Stub() {
        override fun onSuccess(response: Bundleable?) {
            if (onSuccess == null) return
            try {
                onSuccess(response)
            } catch (e: Exception) {
                Log.w(TAG, "$name result", e)
                fail("${component.packageName}: unreadable $name result (${e.message})", false)
            }
        }

        override fun onFailure(response: Bundleable?) {
            val failure = try { response?.get() as? FailureResponse } catch (_: Exception) { null }
            val trace = failure?.stackTrace.orEmpty()
            Log.w(TAG, "$name failed: $trace")
            // Lifecycle calls failing is not fatal; the handshake / create chain is.
            if (name in FATAL_CALLS) {
                // Two ways of saying that it doesn't take us for a car host it trusts.
                fail(trace.lineSequence().firstOrNull()?.take(300) ?: "$name failed",
                    trace.contains("Unknown host") || trace.contains("Claimed host package name"))
            }
        }

        override fun getInterfaceVersion() = IOnDoneCallback.VERSION
    }

    private fun fail(message: String, unknownHost: Boolean) = main.post {
        cancelTimeouts()
        listener.onFailure(message, unknownHost)
    }

    companion object {
        private const val TAG = "CarAppHost"
        private const val MAX_STARTUP_DEATHS = 2
        private const val CONNECT_TIMEOUT_MS = 8000L
        private const val START_TIMEOUT_MS = 20_000L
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
