package de.marcely.testauto.assistant.actions

import android.os.Bundle
import de.marcely.testauto.assistant.Wire

/**
 * The phone's timers and alarms (InsaneNotifSync's [NotifSyncBridge.clock]) laid out as the
 * Google app reads Google Clock's: its timer list and alarm list messages. The module puts them
 * where Gemini looks for them, so "stop the timer" or "snooze" find something to stop. Gemini then
 * asks a clock app other than Google's with DISMISS_TIMER / DISMISS_ALARM / SNOOZE_ALARM, which
 * [PhoneActions] forwards to the phone.
 */
object ClockContext {

    /** What the assistant was last told, by kind: its ids number these from 1. */
    @Volatile private var lastTimers: List<Bundle> = emptyList()
    @Volatile private var lastAlarms: List<Bundle> = emptyList()

    /** The phone's notification behind the assistant's id ("timer" or "alarm", 1 on); null if unknown. */
    fun target(kind: String, number: Int): PhoneAction.ClockTarget? {
        val item = (if (kind == "timer") lastTimers else lastAlarms).getOrNull(number - 1) ?: return null
        val pkg = item.getString("package") ?: return null
        if (!item.containsKey("notification_id")) return null
        return PhoneAction.ClockTarget(pkg, item.getInt("notification_id"))
    }

    /**
     * As Google Clock names them: Gemini builds its links from the id (`<id>/edit?timerStatus=Reset`,
     * `<id>/dismiss`), which [PhoneActions] then reads. The phone's clock app picks the one itself.
     */
    private fun id(kind: String, index: Int) = "clock-app://com.google.android.deskclock/$kind/${index + 1}"

    /** Google Clock's timer list: 1 = timers {1 id, 2 status, 4 remaining ms, 5 ends at (ms), 6 label}. */
    fun timers(items: List<Bundle>): ByteArray = Wire.Writer().apply {
        val timers = items.filter { it.getString("kind") == "timer" }
        lastTimers = timers
        for ((i, item) in timers.withIndex()) {
            message(1) {
                string(1, id("timer", i))
                when (item.getString("status")) {
                    "running" -> { int(2, 1); int(5, item.getLong("end")) }
                    "paused" -> { int(2, 2); int(4, item.getLong("remaining")) }
                    "firing" -> { int(2, 3); int(5, item.getLong("end")) }
                }
                item.getString("label")?.let { string(6, it) }
            }
        }
    }.toByteArray()

    /** Google Clock's alarm list: 1 = alarms {1 id, 2 time {1 hour, 2 minute}, 5 status, 7 label}. */
    fun alarms(items: List<Bundle>): ByteArray = Wire.Writer().apply {
        val alarms = items.filter { it.getString("kind") == "alarm" }
        lastAlarms = alarms
        for ((i, item) in alarms.withIndex()) {
            message(1) {
                string(1, id("alarm", i))
                message(2) { int(1, item.getInt("hour")); int(2, item.getInt("minute")) }
                int(5, if (item.getString("status") == "firing") 2 else 1)
                item.getString("label")?.let { string(7, it) }
            }
        }
    }.toByteArray()
}
