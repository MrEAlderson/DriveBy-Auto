package de.marcely.testauto.assistant.actions

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.util.Log
import android.widget.Toast
import de.marcely.testauto.R
import de.marcely.testauto.ui.CarRail

/**
 * Alarms, timers and text messages the assistant sets or sends: on this device, as the assistant
 * does it, or on the phone connected through InsaneNotifSync ([NotifSyncBridge]) as chosen in
 * the settings.
 */
object PhoneActions {
    private const val TAG = "PhoneActions"
    /** The Google app's way of talking to Google's own clock app. */
    private const val CLOCK_SCHEME = "clock-app"

    enum class Target { THIS_DEVICE, PHONE }

    /** Where they go now; null while turned off. */
    fun target(ctx: Context): Target? =
        if (!CarRail.Settings.phoneActions(ctx)) null else CarRail.Settings.phoneActionsTarget(ctx)

    /**
     * Whether [intent], a result of the assistant, was an alarm or timer and has been taken care
     * of. False for anything else, and for these too where they go to this device's clock as
     * the assistant said. Blocks: not on the main thread.
     */
    fun carryOut(ctx: Context, intent: Intent): Boolean {
        val action = clockAction(intent) ?: return false
        val target = target(ctx)
        if (target == Target.THIS_DEVICE) return false
        if (target == null) {
            Log.i(TAG, "turned off: $action dropped")
            tell(ctx, ctx.getString(R.string.phone_actions_turned_off))
            return true
        }
        val answer = NotifSyncBridge.run(ctx, action)
        if (!answer.result.ok || CarRail.Settings.phoneActionsNotice(ctx)) tell(ctx, describe(ctx, action, answer))
        return true
    }

    /** The alarm or timer [intent] sets, stops or snoozes, by the clock API or Google Clock's own links; null if none. */
    fun clockAction(intent: Intent): PhoneAction? = try {
        when {
            intent.action == AlarmClock.ACTION_SET_ALARM -> {
                val hour = intent.getIntExtra(AlarmClock.EXTRA_HOUR, -1)
                val minute = intent.getIntExtra(AlarmClock.EXTRA_MINUTES, 0)
                if (hour !in 0..23 || minute !in 0..59) null
                else PhoneAction.Alarm(hour, minute, intent.getStringExtra(AlarmClock.EXTRA_MESSAGE),
                    intent.getIntegerArrayListExtra(AlarmClock.EXTRA_DAYS).orEmpty().filter { it in 1..7 })
            }
            intent.action == AlarmClock.ACTION_SET_TIMER -> {
                val seconds = intent.getIntExtra(AlarmClock.EXTRA_LENGTH, 0)
                if (seconds !in 1..PhoneAction.MAX_TIMER_S) null
                else PhoneAction.Timer(seconds, intent.getStringExtra(AlarmClock.EXTRA_MESSAGE))
            }
            // Stopping and snoozing, as the assistant asks a clock app other than Google's.
            intent.action == AlarmClock.ACTION_DISMISS_TIMER -> PhoneAction.StopTimer()
            intent.action == AlarmClock.ACTION_DISMISS_ALARM -> PhoneAction.StopAlarm()
            intent.action == AlarmClock.ACTION_SNOOZE_ALARM -> PhoneAction.SnoozeAlarm(snoozeMinutes(intent))
            intent.data?.scheme == CLOCK_SCHEME -> clockLink(intent.data!!)
            else -> null
        }
    } catch (e: Exception) {
        Log.w(TAG, "can't read $intent", e)
        null
    }

    /**
     * `clock-app://com.google.android.deskclock/alarm/create?hour=7&minute=30&dayOfWeek=Monday`,
     * `.../timer/create?length=<ms>`, or several of them in `.../multi?action=/timer/create?...`.
     */
    private fun clockLink(link: Uri): PhoneAction? {
        val segments = link.pathSegments
        if (segments.firstOrNull() == "multi") {
            return link.getQueryParameters("action").firstNotNullOfOrNull { part ->
                clockLink(Uri.parse("$CLOCK_SCHEME://${link.authority}" + if (part.startsWith("/")) part else "/$part"))
            }
        }
        // `.../timer/<id>/delete`, `.../timer/<id>/edit?timerStatus=Reset`, `.../alarm/<id>/dismiss`,
        // `.../alarm/<id>/snooze` (deleting an alarm isn't passed on): the phone's clock
        // app picks the one ringing (or running) itself.
        val number = segments.getOrNull(1)?.toIntOrNull()
        val target = number?.let { ClockContext.target(segments[0], it) }
        if (segments.getOrNull(0) == "timer" && segments.getOrNull(2) == "edit") {
            // Gemini pauses for "stop the timer", as Google Clock does; other clock apps take no pause
            // from outside, so pausing stops it too. Restarting stays on the phone.
            return when (link.getQueryParameter("timerStatus")) {
                "Paused", "Reset" -> PhoneAction.StopTimer(target)
                else -> null
            }
        }
        when (segments.getOrNull(0) to segments.getOrNull(2)) {
            "timer" to "delete", "timer" to "dismiss" -> return PhoneAction.StopTimer(target)
            "alarm" to "dismiss" -> return PhoneAction.StopAlarm(target)
            "alarm" to "snooze" -> return PhoneAction.SnoozeAlarm(link.getQueryParameter("snoozeLength")?.toIntOrNull()?.takeIf { it in 1..60 } ?: 0, target)
        }
        if (segments.size < 2 || segments[1] != "create") return null
        val message = link.getQueryParameter("message")?.takeIf { it.isNotBlank() }
        return when (segments[0]) {
            "alarm" -> {
                val hour = link.getQueryParameter("hour")?.toIntOrNull()?.takeIf { it in 0..23 } ?: return null
                val minute = link.getQueryParameter("minute")?.toIntOrNull()?.takeIf { it in 0..59 } ?: 0
                val days = link.getQueryParameters("dayOfWeek").mapNotNull { DAYS[it.lowercase()] }
                PhoneAction.Alarm(hour, minute, message, days)
            }
            "timer" -> {
                val ms = link.getQueryParameter("length")?.toLongOrNull() ?: return null
                val seconds = ((ms + 999) / 1000).toInt()
                if (seconds !in 1..PhoneAction.MAX_TIMER_S) null else PhoneAction.Timer(seconds, message)
            }
            else -> null
        }
    }

    /** The Google app puts a long there, the API says int. */
    private fun snoozeMinutes(intent: Intent): Int =
        (intent.extras?.get(AlarmClock.EXTRA_ALARM_SNOOZE_DURATION) as? Number)?.toInt()?.takeIf { it in 1..60 } ?: 0

    /** As Calendar numbers them, like AlarmClock.EXTRA_DAYS. */
    private val DAYS = mapOf("sunday" to 1, "monday" to 2, "tuesday" to 3, "wednesday" to 4, "thursday" to 5, "friday" to 6, "saturday" to 7)

    /**
     * How the Google app's text message goes out, as the module asks it ([sendSms]): "phone",
     * "local" (it sends it itself), or "off".
     */
    fun smsRoute(ctx: Context): String = when (target(ctx)) {
        Target.PHONE -> "phone"
        Target.THIS_DEVICE -> "local"
        null -> "off"
    }

    /** Sends the Google app's message through the phone. Blocks. */
    fun sendSms(ctx: Context, to: String, text: String): PhoneActionResult {
        if (target(ctx) != Target.PHONE) return PhoneActionResult.DISABLED
        val number = to.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (number.isEmpty() || text.isBlank() || text.length > PhoneAction.MAX_TEXT) return PhoneActionResult.FAILED
        val action = PhoneAction.Sms(number, text)
        val answer = NotifSyncBridge.run(ctx, action)
        // The assistant says whether it was sent; what went wrong is ours to say.
        if (!answer.result.ok) tell(ctx, describe(ctx, action, answer))
        return answer.result
    }

    /** What to show the driver about [answer]. */
    fun describe(ctx: Context, action: PhoneAction, answer: NotifSyncBridge.Answer): String {
        val phone = answer.device ?: ctx.getString(R.string.phone_actions_your_phone)
        return when (answer.result) {
            PhoneActionResult.DONE -> when (action) {
                is PhoneAction.Alarm -> ctx.getString(R.string.phone_actions_alarm_set, phone, "%02d:%02d".format(action.hour, action.minute))
                is PhoneAction.Timer -> ctx.getString(R.string.phone_actions_timer_set, phone)
                is PhoneAction.Sms -> ctx.getString(R.string.phone_actions_sms_sent, phone)
                is PhoneAction.StopTimer -> ctx.getString(R.string.phone_actions_timer_stopped, phone)
                is PhoneAction.StopAlarm -> ctx.getString(R.string.phone_actions_alarm_stopped, phone)
                is PhoneAction.SnoozeAlarm -> ctx.getString(R.string.phone_actions_alarm_snoozed, phone)
            }
            PhoneActionResult.TAP_NOTIFICATION -> ctx.getString(R.string.phone_actions_tap_notification, phone)
            PhoneActionResult.NO_APP -> ctx.getString(R.string.phone_actions_no_app, phone)
            PhoneActionResult.NO_PERMISSION -> ctx.getString(R.string.phone_actions_no_permission, phone)
            PhoneActionResult.DISABLED -> ctx.getString(R.string.phone_actions_turned_off)
            PhoneActionResult.BRIDGE_DISABLED -> ctx.getString(R.string.phone_actions_bridge_disabled)
            PhoneActionResult.PHONE_DISABLED -> ctx.getString(R.string.phone_actions_phone_disabled, phone)
            PhoneActionResult.NOT_INSTALLED -> ctx.getString(R.string.phone_actions_not_installed)
            PhoneActionResult.NOT_CONNECTED -> ctx.getString(R.string.phone_actions_not_connected)
            PhoneActionResult.PHONE_OUTDATED -> ctx.getString(R.string.phone_actions_phone_outdated, phone)
            PhoneActionResult.NOT_TRUSTED -> ctx.getString(R.string.phone_actions_not_trusted)
            PhoneActionResult.TIMEOUT -> ctx.getString(R.string.phone_actions_timeout, phone)
            PhoneActionResult.FAILED -> ctx.getString(R.string.phone_actions_failed, phone)
        }
    }

    private fun tell(ctx: Context, text: String) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(ctx.applicationContext, text, Toast.LENGTH_LONG).show() }
    }
}
