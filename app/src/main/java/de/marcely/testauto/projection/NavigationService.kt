package de.marcely.testauto.projection

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import java.util.concurrent.ConcurrentHashMap

/**
 * Lets other apps follow the turn-by-turn guidance of Maps or a Car App Library navigation app
 * running on our car screen, for instance to draw it on a car's instrument cluster. Maps on its own
 * screen isn't covered. It holds where the user is going, so binding takes the permission
 * `de.marcely.testauto.permission.NAVIGATION`, which the user grants like any other.
 *
 * A client binds [ACTION] and speaks [Messenger]: it sends [MSG_SUBSCRIBE] with its own messenger as
 * `replyTo`, and gets [MSG_STATE] at once and on every change, the state as the message's data:
 *
 * - `active` Boolean: whether guidance is running.
 * - `rerouting` Boolean: present (true) while a new route is being calculated during guidance.
 * - `error` String: why Maps' guidance can't be read, for people to read; absent while it can.
 * - `speedLimit` Int, `speedLimitMph` Boolean: the limit Maps' sign shows, while it shows one, guiding
 *   or not. The rest is only there while guiding, and each only where the app says it.
 * - `turnEvent` Int: what comes next, as Android Auto's turn events: 1 depart, 2 the road changes
 *   name, 3 slight turn, 4 turn, 5 sharp turn, 6 U-turn, 7 on-ramp, 8 off-ramp, 9 fork, 10 merge,
 *   11 enter a roundabout, 12 leave it, 13 go through it, 14 straight on, 16/17 ferry, 19 arrive.
 * - `turnSide` Int: 1 left, 2 right, 3 neither. For an arrival it is the side of the road the destination is on.
 * - `roundaboutClockwise` Boolean: which way the roundabout is driven, where the app says it.
 * - `turnAngle`, `turnNumber` Int: a roundabout's exit angle (1..360, measured along the roundabout's direction
 *   from the way in: 180 straight on, below it exits on the traffic side) and its number.
 * - `road` String: the road turned into. `currentRoad` String: the one driven on.
 * - `meters` Int: to the turn. `metersLeft` Int, `secondsLeft` Long: to the destination.
 * - `distanceUnit` Int: `androidx.car.app.model.Distance` unit code (1 m, 2/3 km, 4/5 mi, 6 ft, 7 yd).
 * - `stopsLeft` Int: remaining stops including the final destination; only Car App Library apps say it.
 * - `destination` String: its name as shown when the route was started, else its address.
 */
class NavigationService : Service() {

    private class Subscription(val death: IBinder.DeathRecipient) {
        val states = ConcurrentHashMap<String, Map<String, Any>>()
        var lastSent: Map<String, Any>? = null
    }

    private val sources: List<ProjectionNavigationSource> = listOf(MapsNavigation, CarAppNavigation)

    private val subscriptions = ConcurrentHashMap<IBinder, Subscription>()

    private val incoming = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(message: Message) {
            val client = message.replyTo ?: return
            when (message.what) {
                MSG_SUBSCRIBE -> subscribe(client)
                MSG_UNSUBSCRIBE -> unsubscribe(client.binder)
            }
        }
    }

    private val messenger by lazy { Messenger(incoming) }

    override fun onBind(intent: Intent): IBinder = messenger.binder

    private fun subscribe(client: Messenger) {
        val binder = client.binder
        if (subscriptions.containsKey(binder)) return
        // Told of its end, since a client that says nothing may get nothing sent for hours.
        val death = IBinder.DeathRecipient { unsubscribe(binder) }
        try {
            binder.linkToDeath(death, 0)
        } catch (_: RemoteException) {
            return
        }
        val sub = Subscription(death)
        subscriptions[binder] = sub
        sources.forEach { source ->
            sub.states[source.id] = source.currentState
            source.addListener(this, binder) { state ->
                synchronized(sub) {
                    sub.states[source.id] = state
                    sendCombined(client, binder, sub)
                }
            }
        }
        sendCombined(client, binder, sub)
    }

    private fun sendCombined(client: Messenger, binder: IBinder, sub: Subscription) {
        val state = sources.mapNotNull { sub.states[it.id] }.firstOrNull { it["active"] == true }
            ?: sub.states[sources.first().id]
            ?: mapOf("active" to false)
        if (state == sub.lastSent) return
        sub.lastSent = state
        val message = Message.obtain(null, MSG_STATE)
        message.data = bundleOf(state)
        try {
            client.send(message)
        } catch (_: RemoteException) {
            unsubscribe(binder)
        }
    }

    private fun unsubscribe(binder: IBinder) {
        val subscription = subscriptions.remove(binder) ?: return
        runCatching { binder.unlinkToDeath(subscription.death, 0) }
        sources.forEach { it.removeListener(binder) }
    }

    private fun bundleOf(state: Map<String, Any>) = Bundle().apply {
        for ((key, value) in state) when (value) {
            is Boolean -> putBoolean(key, value)
            is Int -> putInt(key, value)
            is Long -> putLong(key, value)
            is String -> putString(key, value)
        }
    }

    override fun onDestroy() {
        // Not by way of toList: it throws if a client that dies just now takes the last one away.
        for (binder in subscriptions.keys) unsubscribe(binder)
        super.onDestroy()
    }

    companion object {
        const val ACTION = "de.marcely.testauto.action.NAVIGATION"
        const val MSG_SUBSCRIBE = 1
        const val MSG_UNSUBSCRIBE = 2
        const val MSG_STATE = 3
    }
}
