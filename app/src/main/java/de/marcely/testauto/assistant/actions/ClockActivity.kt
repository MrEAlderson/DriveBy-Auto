package de.marcely.testauto.assistant.actions

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.AlarmClock
import android.util.Log
import de.marcely.testauto.util.backgroundThread

/**
 * The clock app of a device that has none, such as a head unit: Gemini only offers alarms and
 * timers where some app takes them. In the car they reach us with the assistant's results; asked
 * for any other way, they come here. Either way they go to the connected phone ([PhoneActions]).
 * Shows nothing. Only turned on where they go to the phone and no real clock app is installed.
 */
class ClockActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val app = applicationContext
        val asked = Intent(intent)
        backgroundThread("clock-action") { PhoneActions.carryOut(app, asked) }
        finish()
    }

    companion object {
        private const val TAG = "ClockActivity"

        /** Turns it on or off as needed now. Not on the main thread. */
        fun update(ctx: Context) {
            try {
                val pm = ctx.packageManager
                val others = pm.queryIntentActivities(Intent(AlarmClock.ACTION_SET_ALARM), 0)
                    .any { it.activityInfo.packageName != ctx.packageName }
                val wanted = !others && PhoneActions.target(ctx) == PhoneActions.Target.PHONE
                val component = ComponentName(ctx, ClockActivity::class.java)
                val state = if (wanted) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                if (pm.getComponentEnabledSetting(component) == state) return
                pm.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
                Log.i(TAG, if (wanted) "standing in for a clock app" else "not standing in for a clock app")
            } catch (e: Exception) {
                Log.w(TAG, "can't change the stand-in clock app", e)
            }
        }
    }
}
