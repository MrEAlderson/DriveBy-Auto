package de.marcely.testauto.voice

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.apps.MediaApp
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Where :aahook, inside an assistant, asks before the assistant opens an app: "can a car screen
 * do this instead?". Only assistants ([Assistants]) are listened to and root's shell, while
 * "Assistant commands in car apps" is on. NotifSync with the destinations shared to it, if signed
 * with our key or asking as root, is listened to either way: that is no assistant's command, and
 * it has a switch of its own there.
 */
class VoiceCommandProvider : ContentProvider() {

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val answer = Bundle()
        val ctx = context ?: return answer
        if (method != METHOD || !allowed(ctx)) return answer
        val identity = Binder.clearCallingIdentity()
        try {
            val outcome = handle(ctx, extras?.getString(EXTRA_INTENT) ?: return answer, extras.getLong(EXTRA_SINCE))
            answer.putBoolean(RESULT_HANDLED, outcome?.handled == true)
            answer.putBoolean(RESULT_COVERED, outcome?.covered == true)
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
        if (!CarRail.Settings.voiceCommandsToCar(ctx)) return false
        return uid == Process.SHELL_UID || callers.any { it in Assistants.packages(ctx) }
    }

    private fun handle(ctx: Context, uri: String, since: Long): VoiceRedirect.Outcome? {
        val intent = Intent.parseUri(uri, Intent.URI_INTENT_SCHEME)
        val named = intent.component?.packageName ?: intent.`package`
        val command = VoiceCommand.of(intent.action, intent.dataString, named) { key ->
            intent.getStringExtra(key)
        } ?: return null
        val apps = MediaApp.discover(ctx)
        val result = AtomicReference<VoiceRedirect.Outcome>()
        val done = CountDownLatch(1)
        val main = Handler(Looper.getMainLooper())
        val task = Runnable {
            try {
                result.set(VoiceRedirect.handle(ctx, command, apps, since))
            } catch (e: Exception) {
                Log.w(TAG, "can't carry out the command", e)
            } finally {
                done.countDown()
            }
        }
        main.post(task)
        if (!done.await(WAIT_S, TimeUnit.SECONDS)) {
            // Not run late: the assistant has gone on by then.
            main.removeCallbacks(task)
        }
        return result.get()
    }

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
        const val ROOT_UID = 0
        const val NOTIFSYNC_PACKAGE = "de.marcely.notifsyncer"
        const val WAIT_S = 5L
    }
}
