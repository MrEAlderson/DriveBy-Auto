package de.marcely.testauto.headunit

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import de.marcely.testauto.ui.CarRail

/** The head units supported ([HeadUnit]) and the one this device is, if any. */
object HeadUnits {
    private const val TAG = "HeadUnits"

    /** Every supported kind. Add new ones here. */
    private val ALL: List<HeadUnit> = listOf(FytHeadUnit)

    @Volatile private var detected: HeadUnit? = null
    @Volatile private var looked = false

    /** The head unit this device is; null on any other device. */
    fun current(ctx: Context): HeadUnit? {
        if (!looked) {
            detected = ALL.firstOrNull { runCatching { it.detect(ctx) }.getOrDefault(false) }
            looked = true
        }
        return detected
    }

    /** The one to use now: none while the setting is off. */
    fun active(ctx: Context): HeadUnit? = if (CarRail.Settings.headUnitSupport(ctx)) current(ctx) else null

    /**
     * Whether the head unit placed the call [intent] asks for (`tel:` with ACTION_CALL). Blocking,
     * not on the main thread.
     */
    fun call(ctx: Context, intent: Intent): Boolean {
        val number = number(intent) ?: return false
        val unit = active(ctx) ?: return false
        val done = try {
            unit.dial(ctx, number)
        } catch (e: Exception) {
            Log.w(TAG, "${unit.name} can't call", e)
            false
        }
        Log.i(TAG, "${unit.name} calls: $done")
        return done
    }

    /** The number [intent] calls, or null if it is no call. */
    fun number(intent: Intent): String? {
        if (intent.action != Intent.ACTION_CALL && intent.action != ACTION_CALL_PRIVILEGED) return null
        val data: Uri = intent.data ?: return null
        if (data.scheme != "tel") return null
        return data.schemeSpecificPart?.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
            ?.takeIf { it.isNotEmpty() }
    }

    private const val ACTION_CALL_PRIVILEGED = "android.intent.action.CALL_PRIVILEGED"
}
