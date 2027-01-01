package de.marcely.testauto.voice

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Display
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.util.Errand
import de.marcely.testauto.util.onMainWithin

/**
 * Where :aahook, inside an assistant, asks before the assistant opens an app: "can a car screen
 * do this instead?". For a destination no car screen on show can take, the answer is how to open
 * one. Only assistants ([Assistants]) are listened to and root's shell, while
 * "Assistant commands in car apps" is on. NotifSync with the destinations shared to it, if signed
 * with our key or asking as root, is listened to either way: that is no assistant's command, and
 * it has a switch of its own there.
 */
class VoiceCommandProvider : ContentProvider() {

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val answer = Bundle()
        val ctx = context ?: return answer
        if (method != METHOD || !allowed(ctx)) return answer
        val mayOpen = isAssistant(ctx)
        val identity = Binder.clearCallingIdentity()
        try {
            return handle(ctx, extras?.getString(EXTRA_INTENT) ?: return answer, extras.getLong(EXTRA_SINCE), mayOpen) ?: answer
        } catch (e: Exception) {
            // Whatever goes wrong, the assistant goes on as without us.
            Log.w(TAG, "can't take the command", e)
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
        return answer
    }

    private fun allowed(ctx: Context): Boolean {
        val uid = Binder.getCallingUid()
        // Root is how NotifSync asks if it is signed with another key.
        if (uid == Process.myUid() || uid == ROOT_UID) return true
        val callers = ctx.packageManager.getPackagesForUid(uid).orEmpty()
        if (NOTIFSYNC_PACKAGE in callers &&
            ctx.packageManager.checkSignatures(uid, Process.myUid()) == PackageManager.SIGNATURE_MATCH
        ) return true
        return isAssistant(ctx)
    }

    /** Whether an assistant asks, or the shell in place of one, while its commands may go to car screens. */
    private fun isAssistant(ctx: Context): Boolean {
        if (!CarRail.Settings.voiceCommandsToCar(ctx)) return false
        val uid = Binder.getCallingUid()
        return uid == Process.SHELL_UID ||
            ctx.packageManager.getPackagesForUid(uid).orEmpty().any { it in Assistants.packages(ctx) }
    }

    /** [mayOpen]: whether the one asking gets a car screen to open where none on show takes the command. */
    private fun handle(ctx: Context, uri: String, since: Long, mayOpen: Boolean): Bundle? {
        val intent = Intent.parseUri(uri, Intent.URI_INTENT_SCHEME)
        val named = intent.component?.packageName ?: intent.`package`
        val command = VoiceCommand.of(intent.action, intent.dataString, named) { key ->
            intent.getStringExtra(key)
        } ?: return null
        // The assistant's own main thread waits for the answer: Android calls it hung after 5 s.
        val until = SystemClock.elapsedRealtime() + WAIT_MS
        fun left() = (until - SystemClock.elapsedRealtime()).coerceAtLeast(LEAST_MS)
        val onShow = onMainWithin(left(), FINISH_MS) { CarScreens.seen(since).isNotEmpty() } == true
        val opens = mayOpen && (command is VoiceCommand.Navigate || command is VoiceCommand.Show)
        // Without a car screen to take it there is no need to go through the apps.
        if (!onShow && !opens) return null
        // With none on show this app may only just have started, and not know the apps yet: if that
        // takes too long, the phone app opens this time.
        val apps = if (onShow) MediaApp.discoverRecent(ctx) else {
            val look = Errand { MediaApp.discoverRecent(ctx) }
            Thread(look, "voice-command-apps").start()
            look.await(left(), 0) ?: return null
        }
        // Not run late: the assistant has gone on by then.
        return onMainWithin(left(), FINISH_MS) {
            val answer = Bundle()
            val outcome = VoiceRedirect.handle(ctx, command, apps, since)
            answer.putBoolean(RESULT_HANDLED, outcome.handled)
            answer.putBoolean(RESULT_COVERED, outcome.covered)
            if (!outcome.handled && opens) {
                VoiceRedirect.screenToOpen(ctx, command, apps)?.let { answer.putParcelable(RESULT_START, opening(ctx, it)) }
            }
            answer
        }
    }

    /** [screen] for the assistant to open: it is in front, while this app may not open anything. */
    private fun opening(ctx: Context, screen: Intent): PendingIntent = PendingIntent.getActivity(
        ctx, OPEN_REQUEST, screen, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        // On the real screen, not on a car app's virtual display.
        ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle(),
    )

    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    private companion object {
        const val TAG = "VoiceCommands"
        // As in :aahook's VoiceCommands.
        const val METHOD = "command"
        const val EXTRA_INTENT = "intent"
        const val EXTRA_SINCE = "since"
        const val RESULT_HANDLED = "handled"
        const val RESULT_COVERED = "covered"
        const val RESULT_START = "start"
        const val OPEN_REQUEST = 8
        const val ROOT_UID = 0
        const val NOTIFSYNC_PACKAGE = "de.marcely.notifsyncer"
        const val WAIT_MS = 3_000L
        /** However long finding the apps took, the main thread gets this much. */
        const val LEAST_MS = 500L
        /** For what has begun by the end of it. */
        const val FINISH_MS = 1_000L
    }
}
