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
 * Lets other apps follow the turn-by-turn guidance of the Maps on our car screen, for instance to draw
 * it on a car's instrument cluster. Maps on its own screen isn't covered. It holds where the user is going, so binding takes the permission
 * `de.marcely.testauto.permission.NAVIGATION`, which the user grants like any other.
 *
 * A client binds [ACTION] and speaks [Messenger]: it sends [MSG_SUBSCRIBE] with its own messenger as
 * `replyTo`, and gets [MSG_STATE] at once and on every change, the state as the message's data:
 *
 * - `active` Boolean: whether Maps is guiding.
 * - `rerouting` Boolean: present (true) while Maps works out a new route during guidance.
 * - `error` String: why Maps' guidance can't be read, for people to read; absent while it can.
 * - `speedLimit` Int, `speedLimitMph` Boolean: the limit Maps' sign shows, while it shows one, guiding
 *   or not. The rest is only there while Maps guides, and each only where Maps says it.
 * - `turnEvent` Int: what comes next, as Android Auto's turn events: 1 depart, 2 the road changes
 *   name, 3 slight turn, 4 turn, 5 sharp turn, 6 U-turn, 7 on-ramp, 8 off-ramp, 9 fork, 10 merge,
 *   11 enter a roundabout, 12 leave it, 13 go through it, 14 straight on, 16/17 ferry, 19 arrive.
 * - `turnSide` Int: 1 left, 2 right, 3 neither. For an arrival it is the side of the road the destination is
 *   on; for a roundabout (13) it is the side traffic keeps to: 2 drives anti-clockwise, 1 clockwise.
 * - `turnAngle`, `turnNumber` Int: a roundabout's exit angle (1..360, measured along the roundabout's direction
 *   from the way in: 180 straight on, below it exits on the traffic side) and its number.
 * - `road` String: the road turned into. `currentRoad` String: the one driven on.
 * - `meters` Int: to the turn. `metersLeft` Int, `secondsLeft` Long: to the destination.
 * - `destination` String: its name as Maps showed it when the route was started, else its address.
 */
class NavigationService : Service() {

    private class Subscription(val death: IBinder.DeathRecipient)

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
        subscriptions[binder] = Subscription(death)
        MapsNavigation.addListener(this, binder) { state ->
            val message = Message.obtain(null, MSG_STATE)
            message.data = bundleOf(state)
            try {
                client.send(message)
            } catch (_: RemoteException) {
                unsubscribe(binder)
            }
        }
    }

    private fun unsubscribe(binder: IBinder) {
        val subscription = subscriptions.remove(binder) ?: return
        runCatching { binder.unlinkToDeath(subscription.death, 0) }
        MapsNavigation.removeListener(binder)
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
        subscriptions.keys.toList().forEach(::unsubscribe)
        super.onDestroy()
    }

    companion object {
        const val ACTION = "de.marcely.testauto.action.NAVIGATION"
        const val MSG_SUBSCRIBE = 1
        const val MSG_UNSUBSCRIBE = 2
        const val MSG_STATE = 3
    }
}
