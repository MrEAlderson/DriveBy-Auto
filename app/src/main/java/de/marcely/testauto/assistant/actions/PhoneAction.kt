package de.marcely.testauto.assistant.actions

import android.os.Bundle

/**
 * What the assistant does with the phone's own apps that can be carried out elsewhere: alarms and
 * timers (the Google app hands their intents to the car) and text messages (it sends them itself,
 * see :aahook's PhoneActionHooks). Calendar events and notes need nothing of the sort: Gemini saves
 * them to the Google account, which every device signed in to it shows.
 *
 * [toBundle] is the form shared with InsaneNotifSync (its AssistantActionsProvider): change it only
 * by adding keys.
 */
sealed class PhoneAction {
    /** [days]: as AlarmClock.EXTRA_DAYS (Calendar.SUNDAY = 1 ...); empty: once. */
    data class Alarm(val hour: Int, val minute: Int, val message: String?, val days: List<Int> = emptyList()) : PhoneAction()

    data class Timer(val seconds: Int, val message: String?) : PhoneAction()

    /** Which timer or alarm: its notification on the phone. Without one, the phone picks. */
    data class ClockTarget(val packageName: String, val notificationId: Int)

    /** Stops [target], or else the timer that rings, or else the newest running. */
    data class StopTimer(val target: ClockTarget? = null) : PhoneAction()

    /** Stops [target], or else the alarm that rings. */
    data class StopAlarm(val target: ClockTarget? = null) : PhoneAction()

    /** [minutes]: 0 = as long as the clock app snoozes. */
    data class SnoozeAlarm(val minutes: Int, val target: ClockTarget? = null) : PhoneAction()

    /** [to]: the number the assistant found for the contact. */
    data class Sms(val to: String, val text: String) : PhoneAction()

    fun toBundle(): Bundle = Bundle().apply {
        putInt(KEY_VERSION, VERSION)
        when (val a = this@PhoneAction) {
            is Alarm -> {
                putString(KEY_KIND, "alarm"); putInt(KEY_HOUR, a.hour); putInt(KEY_MINUTE, a.minute)
                putString(KEY_MESSAGE, a.message); putIntegerArrayList(KEY_DAYS, ArrayList(a.days))
            }
            is Timer -> { putString(KEY_KIND, "timer"); putInt(KEY_SECONDS, a.seconds); putString(KEY_MESSAGE, a.message) }
            is Sms -> { putString(KEY_KIND, "sms"); putString(KEY_TO, a.to); putString(KEY_TEXT, a.text) }
            is StopTimer -> { putString(KEY_KIND, "stop_timer"); putTarget(a.target) }
            is StopAlarm -> { putString(KEY_KIND, "stop_alarm"); putTarget(a.target) }
            is SnoozeAlarm -> { putString(KEY_KIND, "snooze_alarm"); putInt(KEY_MINUTES, a.minutes); putTarget(a.target) }
        }
    }

    private fun Bundle.putTarget(target: ClockTarget?) {
        target ?: return
        putString(KEY_TARGET_PACKAGE, target.packageName)
        putInt(KEY_TARGET_ID, target.notificationId)
    }

    companion object {
        const val VERSION = 1
        private const val KEY_VERSION = "v"
        private const val KEY_KIND = "kind"
        private const val KEY_HOUR = "hour"
        private const val KEY_MINUTE = "minute"
        private const val KEY_DAYS = "days"
        private const val KEY_SECONDS = "seconds"
        private const val KEY_MESSAGE = "message"
        private const val KEY_TO = "to"
        private const val KEY_TEXT = "text"
        private const val KEY_MINUTES = "minutes"
        private const val KEY_TARGET_PACKAGE = "target_package"
        private const val KEY_TARGET_ID = "target_id"
        /** As much as clock apps take. */
        const val MAX_TIMER_S = 24 * 3600
        const val MAX_TEXT = 5000
    }
}

/** How carrying out a [PhoneAction] went. The names are shared with InsaneNotifSync: only add new ones. */
enum class PhoneActionResult(val ok: Boolean) {
    DONE(true),
    /** Android may have kept the phone from opening its clock app: a notification there does it. */
    TAP_NOTIFICATION(true),
    NO_APP(false),
    NO_PERMISSION(false),
    /** Turned off in this app. */
    DISABLED(false),
    /** Turned off in InsaneNotifSync on this device. */
    BRIDGE_DISABLED(false),
    /** Receiving them is turned off in InsaneNotifSync on the phone. */
    PHONE_DISABLED(false),
    NOT_INSTALLED(false),
    NOT_CONNECTED(false),
    /** The connected phone runs an InsaneNotifSync without assistant actions. */
    PHONE_OUTDATED(false),
    /** InsaneNotifSync doesn't take them from this copy of DriveBy-Auto. */
    NOT_TRUSTED(false),
    TIMEOUT(false),
    FAILED(false);

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: FAILED
    }
}
