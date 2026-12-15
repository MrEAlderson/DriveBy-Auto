package de.marcely.testauto.assistant.actions

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log
import com.google.android.gearhead.sdk.assistant.MessagingInfo

/**
 * InsaneNotifSync on this device, which passes [PhoneAction]s on to the phone it is connected to
 * and carries them out there. Its provider decides itself whether it takes them from us (its own
 * setting, and it only listens to this app).
 */
object NotifSyncBridge {
    private const val TAG = "NotifSyncBridge"
    const val PACKAGE = "de.marcely.notifsyncer"
    // As in InsaneNotifSync's AssistantActionsProvider.
    private val URI: Uri = Uri.parse("content://$PACKAGE.assistant")
    private const val METHOD_RUN = "run"
    private const val METHOD_STATUS = "status"
    private const val METHOD_MESSAGES = "messages"
    private const val KEY_CONVERSATIONS = "conversations"
    private const val METHOD_CLOCK = "clock"
    private const val KEY_CLOCK = "clock"
    private const val KEY_RESULT = "result"
    private const val KEY_DEVICE = "device"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_CONNECTED = "connected"

    fun installed(ctx: Context): Boolean = ctx.packageManager.resolveContentProvider(URI.authority!!, 0) != null

    /** The answer for one action, and the name of the phone it went to, if known. */
    data class Answer(val result: PhoneActionResult, val device: String?)

    /** Carries out [action] on the connected phone. Blocks for up to half a minute: not on the main thread. */
    fun run(ctx: Context, action: PhoneAction): Answer {
        if (!installed(ctx)) return Answer(PhoneActionResult.NOT_INSTALLED, null)
        return try {
            val answer = ctx.contentResolver.call(URI, METHOD_RUN, null, action.toBundle())
            Log.i(TAG, "$action -> ${answer?.getString(KEY_RESULT)}")
            // An InsaneNotifSync without assistant actions has the provider of another version or none.
            if (answer == null || !answer.containsKey(KEY_RESULT)) Answer(PhoneActionResult.NOT_INSTALLED, null)
            else Answer(PhoneActionResult.of(answer.getString(KEY_RESULT)), answer.getString(KEY_DEVICE))
        } catch (e: SecurityException) {
            Log.w(TAG, "not trusted", e)
            Answer(PhoneActionResult.NOT_TRUSTED, null)
        } catch (e: Exception) {
            Log.w(TAG, "can't reach InsaneNotifSync", e)
            Answer(PhoneActionResult.NOT_INSTALLED, null)
        }
    }

    /**
     * The conversations InsaneNotifSync's overlay shows unread, for the assistant to read out and
     * answer (their actions reply or mark read through InsaneNotifSync); empty if it has none to give
     * (off, not trusted, missing). Quick, but not on the main thread.
     */
    fun conversations(ctx: Context): List<MessagingInfo> = try {
        if (!installed(ctx)) emptyList()
        else ctx.contentResolver.call(URI, METHOD_MESSAGES, null, Bundle())
            ?.takeIf { it.getBoolean(KEY_ENABLED) }
            ?.also { it.classLoader = android.app.Notification::class.java.classLoader }
            ?.getParcelableArrayList<Bundle>(KEY_CONVERSATIONS)
            ?.map(::MessagingInfo)
            .orEmpty()
    } catch (e: Exception) {
        Log.i(TAG, "no conversations", e)
        emptyList()
    }

    /**
     * The phone's timers and alarms as InsaneNotifSync's overlay shows them (bundles: kind, id,
     * status, end / remaining, label, hour, minute); empty if it has none to give. Quick, but not on
     * the main thread.
     */
    fun clock(ctx: Context): List<Bundle> = try {
        if (!installed(ctx)) emptyList()
        else ctx.contentResolver.call(URI, METHOD_CLOCK, null, Bundle())
            ?.takeIf { it.getBoolean(KEY_ENABLED) }
            ?.getParcelableArrayList<Bundle>(KEY_CLOCK)
            .orEmpty()
    } catch (e: Exception) {
        Log.i(TAG, "no clock", e)
        emptyList()
    }

    /** What the settings show: null if InsaneNotifSync can't say. Quick, but not on the main thread. */
    data class Status(val enabled: Boolean, val connectedTo: String?)

    fun status(ctx: Context): Status? = try {
        if (!installed(ctx)) null
        else ctx.contentResolver.call(URI, METHOD_STATUS, null, Bundle())
            ?.takeIf { it.containsKey(KEY_ENABLED) }
            ?.let { Status(it.getBoolean(KEY_ENABLED), it.getString(KEY_DEVICE)?.takeIf { _ -> it.getBoolean(KEY_CONNECTED) }) }
    } catch (e: Exception) {
        Log.i(TAG, "no status", e)
        null
    }
}
