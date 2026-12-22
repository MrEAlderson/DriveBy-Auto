package de.marcely.testauto.projection

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import de.marcely.testauto.install.AndroidAutoInstaller

/**
 * Reads the turn-by-turn guidance of the Maps on our car screen the way Android Auto does, for the
 * apps that subscribe through [NavigationService]. Maps on its own screen is left alone: apps read
 * that themselves.
 *
 * Maps exports a navigation provider service next to its car screen. Its client asks it for the
 * version, hands it a configuration, takes the state manager from it, registers a callback there and
 * tells it that Android Auto has started; from then on Maps calls back with whether it is guiding,
 * the next turn and the route. The wire format is that of `com.google.android.apps.auto.sdk.nav`;
 * every object in it is one Bundle. After that start Maps wants to be granted the navigation focus,
 * which :aahook does (CarMessageBinder), so this is only done where the real Android Auto isn't
 * installed: it would be asked instead, and has no car to grant it for.
 *
 * What Android Auto's data leaves out, the speed limit and the destination's name, :aahook reads off
 * our car screen (MapsScreenReader) and sends here.
 *
 * Maps is only bound while someone subscribes and our car screen shows it, or the guidance started
 * there goes on. Being bound keeps Maps' process alive. Whatever Maps answers, or fails to, ends up as
 * the `error` it reports, never as a crash of ours.
 */
internal object MapsNavigation : ProjectionNavigationSource {

    override val id: String = "maps"
    override val currentState: Map<String, Any> get() = told

    private const val TAG = "MapsNavigation"
    private const val CATEGORY = "com.google.android.car.category.NAVIGATION_PROVIDER"
    private const val PROVIDER = "com.google.android.apps.auto.sdk.nav.INavigationProvider"
    private const val MANAGER = "com.google.android.apps.auto.sdk.nav.state.INavigationStateManager"
    private const val CALLBACK = "com.google.android.apps.auto.sdk.nav.state.INavigationStateCallback"
    /** What :aahook's MapsScreenReader sends. */
    private const val ACTION_SCREEN = "de.marcely.testauto.MAPS_SCREEN"

    private const val TX_GET_VERSIONS = 1
    private const val TX_SET_CONFIG = 2
    private const val TX_CAR_STARTED = 3
    private const val TX_CAR_STOPPED = 4
    private const val TX_GET_STATE_MANAGER = 5
    private const val TX_MANAGER_SET_CALLBACK = 1

    private const val ON_STATUS = 1
    private const val ON_TURN = 2
    private const val ON_GET_OPTIONS = 3
    private const val ON_ROUTE = 5

    private const val STATUS_ACTIVE = 1
    /** Maps sets it while it works out a new route during guidance (26.44: its only other guiding status). */
    private const val STATUS_REROUTING = 5
    /** How often Maps may tell the next turn. */
    private const val MIN_INTERVAL_MS = 500
    /** Maps is let go this long after it stops being shown or guiding: a reroute shouldn't unbind it. */
    private const val LINGER_MS = 30_000L
    /** :aahook repeats a sign every 5 s; one not repeated is gone with Maps. */
    private const val SPEED_LIMIT_MS = 12_000L
    /** A place looked at this long before guidance starts is taken for where it goes. */
    private const val PLACE_MS = 10 * 60_000L
    private const val PREFS = "maps_navigation"
    private const val KEY_NAME = "destination"
    private const val KEY_LEFT = "destination_meters_left"
    private const val KEY_TIME = "destination_time"
    private const val SAVE_MS = 60_000L
    private const val MAX_KMH = 200
    private const val SLACK_M = 2_000
    private const val RESTORE_HOURS = 12.0

    private val worker by lazy { Handler(HandlerThread("maps-navigation").apply { start() }.looper) }

    // All of this is only touched on the worker.
    private var appContext: Context? = null
    private val listeners = LinkedHashMap<Any, (Map<String, Any>) -> Unit>()
    /** The Maps on our car screen right now. */
    private var shownPackage: String? = null
    private var boundPackage: String? = null
    private var connection: ServiceConnection? = null
    private var provider: IBinder? = null
    private var isReceiving = false

    private var active = false
    private var rerouting = false
    private var turn: Bundle? = null
    private var routeName: String? = null
    /** The destination's name as it was on show when guidance started. */
    private var startedPlace: String? = null
    private var place: String? = null
    private var placeAt = 0L
    /** Whether a resumed route was matched against the destination remembered from before. */
    private var restoreChecked = false
    private var savedAt = 0L
    private var speedLimit = 0
    private var speedLimitMph = false
    /** Why Maps' guidance can't be read; null while it can, or nobody asked yet. */
    private var error: String? = null
    @Volatile private var told: Map<String, Any> = mapOf("active" to false)

    /** Whether the car screen of the Maps installed as [pkg] is on show. */
    fun shown(context: Context, pkg: String, isShown: Boolean) {
        val app = context.applicationContext
        safely {
            appContext = app
            if (isShown) shownPackage = pkg else if (shownPackage == pkg) shownPackage = null
            update()
        }
    }

    /** Runs [work] on the worker; what goes wrong is logged and reported, and nothing else. */
    private fun safely(work: () -> Unit) {
        worker.post {
            try {
                work()
            } catch (t: Throwable) {
                Log.w(TAG, "failed", t)
                error = "DriveBy Auto failed: ${t.javaClass.simpleName}"
                runCatching { publish() }
            }
        }
    }

    /** [listener] is told the state now and on every change, on a thread of ours, until removed. */
    override fun addListener(context: Context, key: Any, listener: (Map<String, Any>) -> Unit) {
        val app = context.applicationContext
        safely {
            appContext = app
            listeners[key] = listener
            listener(told)
            update()
        }
    }

    override fun removeListener(key: Any) {
        safely { if (listeners.remove(key) != null) update() }
    }

    /** Binds or lets go of Maps, as there is now someone to tell and a Maps to ask. */
    private fun update() {
        worker.removeCallbacks(letGo)
        receive(listeners.isNotEmpty())
        // Guidance started on our car screen goes on when it is left; Maps reroutes, so a short end
        // doesn't let go of it either.
        val wanted = mapsToHold(listeners.isNotEmpty(), shownPackage, boundPackage, active)
        when {
            wanted == boundPackage -> Unit
            wanted == null && listeners.isNotEmpty() && boundPackage != null -> worker.postDelayed(letGo, LINGER_MS)
            else -> {
                disconnect()
                if (wanted != null) connect(wanted)
            }
        }
    }

    private val letGo = Runnable { runCatching { disconnect() } }

    private fun connect(pkg: String) {
        val app = appContext ?: return
        // Maps would ask the real Android Auto for the navigation focus, which it can't grant without
        // a car: Maps would not start guiding at all.
        if (AndroidAutoInstaller.isInstalled(app)) {
            Log.i(TAG, "not reading Maps' guidance: the real Android Auto is installed")
            error = "Not with the real Android Auto installed"
            publish()
            return
        }
        val service = app.packageManager
            .queryIntentServices(Intent(Intent.ACTION_MAIN).addCategory(CATEGORY).setPackage(pkg), 0)
            .firstNotNullOfOrNull { it.serviceInfo?.takeIf { info -> info.exported } }
        if (service == null) {
            error = "This Maps offers no navigation data"
            publish()
            return
        }
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                safely { if (connection === this) register(binder) }
            }

            override fun onServiceDisconnected(name: ComponentName) {
                // Bound again by Android once Maps runs again.
                safely {
                    if (connection !== this) return@safely
                    provider = null
                    ended()
                    // Off our car screen it is only waited for as long as after any other end.
                    update()
                }
            }

            override fun onBindingDied(name: ComponentName) {
                // Maps was updated: bound anew.
                safely {
                    if (connection !== this) return@safely
                    disconnect()
                    update()
                }
            }
        }
        val intent = Intent(Intent.ACTION_MAIN).addCategory(CATEGORY)
            .setComponent(ComponentName(service.packageName, service.name))
        // Passes our while-in-use location on: without it Maps counts as in the background while we
        // are on show, and asks for the location permission it has.
        var flags = Context.BIND_AUTO_CREATE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) flags = flags or Context.BIND_INCLUDE_CAPABILITIES
        if (!runCatching { app.bindService(intent, conn, flags) }.getOrDefault(false)) {
            Log.w(TAG, "could not bind ${service.name}")
            // Android keeps the connection registered all the same.
            runCatching { app.unbindService(conn) }
            error = "Maps refused the connection"
            publish()
            return
        }
        boundPackage = pkg
        connection = conn
    }

    private fun disconnect() {
        worker.removeCallbacks(letGo)
        val conn = connection ?: return
        provider?.let { binder ->
            // Tells Maps that Android Auto is gone, so it guides as it does on its own again.
            runCatching { call(binder, PROVIDER, TX_CAR_STOPPED) {}.recycle() }
        }
        provider = null
        runCatching { appContext?.unbindService(conn) }
        connection = null
        boundPackage = null
        ended()
    }

    // ---- what we ask of Maps ----

    private fun register(binder: IBinder) {
        try {
            val versions = call(binder, PROVIDER, TX_GET_VERSIONS) {}.let { reply ->
                reply.readBundleObject().also { reply.recycle() }
            }
            val version = versions?.getInt("MAX_VERSION", 1) ?: 1
            call(binder, PROVIDER, TX_SET_CONFIG) { data ->
                data.writeBundleObject(Bundle().apply {
                    putInt("version", version)
                    putBundle("dynamic_configuration", Bundle())
                })
            }.recycle()
            val manager = call(binder, PROVIDER, TX_GET_STATE_MANAGER) {}.let { reply ->
                reply.readStrongBinder().also { reply.recycle() }
            }
            if (manager == null) {
                Log.w(TAG, "Maps gave no state manager")
                error = "This Maps version answers differently"
                publish()
                return
            }
            send(manager, MANAGER, TX_MANAGER_SET_CALLBACK) { it.writeStrongBinder(callback) }
            send(binder, PROVIDER, TX_CAR_STARTED) { it.writeBundleObject(Bundle().apply { putInt("mode", 1) }) }
            provider = binder
            error = null
            publish()
            Log.i(TAG, "listening to Maps' guidance, version $version")
        } catch (t: Throwable) {
            // Maps refuses callers it doesn't take for Android Auto (the :aahook module does that),
            // or a newer Maps speaks differently.
            Log.w(TAG, "could not listen to Maps' guidance", t)
            error = if (t is SecurityException) "Maps doesn't take DriveBy Auto for Android Auto (module off?)"
                else "This Maps version answers differently"
            publish()
        }
    }

    /** A two-way transaction; the reply is the caller's to read and recycle. */
    private inline fun call(binder: IBinder, descriptor: String, code: Int, write: (Parcel) -> Unit): Parcel {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(descriptor)
            write(data)
            binder.transact(code, data, reply, 0)
            reply.readException()
            return reply
        } catch (t: Throwable) {
            reply.recycle()
            throw t
        } finally {
            data.recycle()
        }
    }

    private inline fun send(binder: IBinder, descriptor: String, code: Int, write: (Parcel) -> Unit) {
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(descriptor)
            write(data)
            binder.transact(code, data, null, IBinder.FLAG_ONEWAY)
        } finally {
            data.recycle()
        }
    }

    private fun Parcel.writeBundleObject(bundle: Bundle) {
        writeInt(1)
        writeBundle(bundle)
    }

    private fun Parcel.readBundleObject(): Bundle? =
        if (readInt() == 0) null else readBundle(MapsNavigation::class.java.classLoader)

    // ---- what Maps tells us ----

    private val callback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) return super.onTransact(code, data, reply, flags)
            // Whatever a newer Maps sends, it gets an answer and doesn't take us down.
            return try {
                answer(code, data, reply)
            } catch (t: Throwable) {
                Log.w(TAG, "can't read Maps' call $code", t)
                true
            }
        }

        private fun answer(code: Int, data: Parcel, reply: Parcel?): Boolean {
            data.enforceInterface(CALLBACK)
            if (code == ON_GET_OPTIONS) {
                reply?.writeNoException()
                reply?.writeBundleObject(Bundle().apply {
                    putInt("min_interval", MIN_INTERVAL_MS)
                    // Subscribers draw their own arrows from the kind of turn: no pictures needed.
                    putBoolean("supports_images", false)
                })
                return true
            }
            val bundle = data.readBundleObject()
            reply?.writeNoException()
            if (bundle != null) safely { received(code, bundle) }
            return true
        }
    }

    private fun received(code: Int, bundle: Bundle) {
        val wasActive = active
        when (code) {
            ON_STATUS -> {
                val status = bundle.getInt("nav_status")
                // A reroute is still guidance: the turn and the destination must survive it.
                rerouting = status == STATUS_REROUTING
                setActive(status == STATUS_ACTIVE || rerouting)
            }
            ON_TURN -> {
                turn = bundle
                setActive(true)
                rememberDestination(bundle)
            }
            ON_ROUTE -> routeName = routeName(bundle) ?: routeName
            else -> return
        }
        publish()
        // Off our car screen, the guidance is all that Maps is still held for; begun again in time
        // (a reroute), it calls off the letting go.
        if (active != wasActive) update()
    }

    private fun setActive(isActive: Boolean) {
        if (isActive == active) return
        active = isActive
        if (isActive) {
            // Guidance starts from the card of the place it goes to, or the route search naming it.
            startedPlace = place?.takeIf { SystemClock.elapsedRealtime() - placeAt < PLACE_MS }
            place = null
            restoreChecked = startedPlace != null
        } else {
            turn = null
            routeName = null
            startedPlace = null
        }
    }

    /**
     * Maps resumes a route by itself after it was restarted, without showing the place it goes to.
     * The destination is remembered with how far it still was, and taken for the resumed route if
     * that is about as far: no farther, and no nearer than one could have driven since.
     */
    @Suppress("DEPRECATION")
    private fun rememberDestination(turn: Bundle) {
        val left = turn.getParcelableArrayList<Bundle>("destination_distances_bundles")?.lastOrNull()
            ?.getBundle("distance_bundle")?.getInt("meters", -1)?.takeIf { it >= 0 } ?: return
        val prefs = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE) ?: return
        val now = SystemClock.elapsedRealtime()
        if (!restoreChecked) {
            restoreChecked = true
            val name = prefs.getString(KEY_NAME, null)
            val savedLeft = prefs.getInt(KEY_LEFT, -1)
            val hours = (System.currentTimeMillis() - prefs.getLong(KEY_TIME, 0)) / 3_600_000.0
            val drivable = (hours * MAX_KMH * 1000).toInt() + SLACK_M
            if (name != null && hours in 0.0..RESTORE_HOURS && left in (savedLeft - drivable)..(savedLeft + SLACK_M)) {
                startedPlace = name
            }
        }
        val name = startedPlace ?: return
        if (now - savedAt < SAVE_MS) return
        savedAt = now
        prefs.edit().putString(KEY_NAME, name).putInt(KEY_LEFT, left).putLong(KEY_TIME, System.currentTimeMillis()).apply()
    }

    /** The name of the route's last stop, from `route_bundle` → `legs_bundles` → `destination_bundle`. */
    @Suppress("DEPRECATION")
    private fun routeName(route: Bundle): String? =
        route.getBundle("route_bundle")?.getParcelableArrayList<Bundle>("legs_bundles")
            ?.lastOrNull()?.getBundle("destination_bundle")?.getString("name")?.takeIf { it.isNotEmpty() }

    private fun ended() {
        setActive(false)
        publish()
    }

    // ---- what :aahook reads off Maps' screens ----

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Only from the Maps on our car screen, where Android says who sent it.
            val sender = if (Build.VERSION.SDK_INT >= 34) sentFromPackage else null
            if (sender != null && sender != boundPackage) return
            runCatching { read(intent) }.onFailure { Log.w(TAG, "can't read Maps' screen", it) }
        }

        private fun read(intent: Intent) {
            speedLimit = intent.getIntExtra("speedLimit", 0)
            speedLimitMph = intent.getBooleanExtra("mph", false)
            intent.getStringExtra("place")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                place = it
                placeAt = SystemClock.elapsedRealtime()
            }
            worker.removeCallbacks(expireSpeedLimit)
            if (speedLimit > 0) worker.postDelayed(expireSpeedLimit, SPEED_LIMIT_MS)
            publish()
        }
    }

    private val expireSpeedLimit = Runnable {
        speedLimit = 0
        publish()
    }

    private fun receive(wanted: Boolean) {
        val context = appContext ?: return
        if (wanted == isReceiving) return
        if (wanted) {
            // Exported: it comes from Maps' process.
            ContextCompat.registerReceiver(context, screen, IntentFilter(ACTION_SCREEN), null, worker,
                ContextCompat.RECEIVER_EXPORTED)
        } else {
            runCatching { context.unregisterReceiver(screen) }
            worker.removeCallbacks(expireSpeedLimit)
            speedLimit = 0
        }
        isReceiving = wanted
    }

    /** Tells the listeners, if anything they are told has changed: Maps repeats itself a lot. */
    private fun publish() {
        val state = state()
        if (state == told) return
        told = state
        Log.d(TAG, "$state")
        listeners.values.toList().forEach { listener ->
            runCatching { listener(state) }.onFailure { Log.w(TAG, "a listener failed", it) }
        }
    }

    /** The keys and their types are documented on [NavigationService]. */
    @Suppress("DEPRECATION")
    private fun state(): Map<String, Any> {
        val state = LinkedHashMap<String, Any>()
        state["active"] = active
        if (active && rerouting) state["rerouting"] = true
        error?.let { state["error"] = it }
        if (speedLimit > 0) {
            state["speedLimit"] = speedLimit
            state["speedLimitMph"] = speedLimitMph
        }
        val turn = turn ?: return state
        state["turnEvent"] = turn.getInt("turn_event")
        state["turnSide"] = turn.getInt("turn_event_side")
        state["turnAngle"] = turn.getInt("turn_angle")
        state["turnNumber"] = turn.getInt("turn_number")
        // Only on "through the roundabout" (13) is the side the one traffic keeps to; 11 and 12 carry a turn's side.
        val side = turn.getInt("turn_event_side")
        if (turn.getInt("turn_event") == 13 && side in 1..2) state["roundaboutClockwise"] = side == 1
        turn.getCharSequence("turn_event_road")?.toString()?.takeIf { it.isNotEmpty() }?.let { state["road"] = it }
        turn.getString("current_road")?.takeIf { it.isNotEmpty() }?.let { state["currentRoad"] = it }
        turn.getInt("turn_distance", -1).takeIf { it >= 0 }?.let { state["meters"] = it }
        turn.getInt("turn_unit", 0).takeIf { it > 0 }?.let { state["distanceUnit"] = it }
        // Maps 26.44 sends one entry only, for the final destination: nothing about stops on the way.
        turn.getParcelableArrayList<Bundle>("destination_distances_bundles")?.lastOrNull()?.let { last ->
            last.getBundle("distance_bundle")?.let { dist ->
                dist.getInt("meters", -1).takeIf { it >= 0 }?.let { state["metersLeft"] = it }
                if ("distanceUnit" !in state) {
                    dist.getInt("display_unit", 0).takeIf { it > 0 }?.let { state["distanceUnit"] = it }
                }
            }
            last.getLong("time_to_destination_seconds", -1).takeIf { it >= 0 }?.let { state["secondsLeft"] = it }
        }
        val address = turn.getStringArrayList("destination_addresses")?.lastOrNull { it.isNotBlank() }
        (startedPlace ?: routeName ?: address)?.let { state["destination"] = it }
        return state
    }
}

/**
 * The Maps to be bound to: the one on our car screen ([shown]), else the one bound already while it
 * still guides. None without anybody to tell ([wanted]).
 */
internal fun mapsToHold(wanted: Boolean, shown: String?, bound: String?, guiding: Boolean): String? =
    if (!wanted) null else shown ?: bound?.takeIf { guiding }
