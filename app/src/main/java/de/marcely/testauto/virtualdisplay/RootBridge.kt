package de.marcely.testauto.virtualdisplay

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.util.Log
import android.view.MotionEvent
import androidx.core.content.ContextCompat
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** An activity to start: our own or another app's [Intent], or an app's [PendingIntent]. */
sealed class LaunchTarget {
    /**
     * @param ownTask start it afresh even if the app runs it elsewhere. Without, as from a
     *   launcher: what runs already comes over, so that the app isn't running twice.
     */
    data class Explicit(val intent: Intent, val ownTask: Boolean = true) : LaunchTarget()
    data class Pending(val pendingIntent: PendingIntent) : LaunchTarget()
}

/**
 * The app's line to its root process ([RootHelper]), one for the whole app, started on first use
 * (Magisk then asks the user to allow root).
 */
object RootBridge {
    private const val TAG = "RootBridge"
    /** The user may have a root prompt to answer first. */
    private const val CONNECT_TIMEOUT_S = 20L

    @Volatile private var helper: IBinder? = null
    /** Dies with this process, which tells the helper to leave too. */
    private val life = Binder()

    /** Starts the helper unless it runs. False without root. Blocks: not for the main thread. */
    @Synchronized
    fun connect(context: Context): Boolean {
        if (helper?.isBinderAlive == true) return true
        val ctx = context.applicationContext
        val token = "${Process.myUid() / 100000}:${UUID.randomUUID()}"
        val arrived = CountDownLatch(1)
        var received: IBinder? = null
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val extras = intent.getBundleExtra(RootProtocol.EXTRA_BUNDLE) ?: return
                if (extras.getString(RootProtocol.KEY_TOKEN) != token) return
                received = extras.getBinder(RootProtocol.KEY_BINDER)
                arrived.countDown()
            }
        }
        // Exported: root isn't this app. The token keeps others out.
        ContextCompat.registerReceiver(ctx, receiver, IntentFilter(RootProtocol.ACTION_CONNECTED),
            ContextCompat.RECEIVER_EXPORTED)
        var process: java.lang.Process? = null
        var attached = false
        try {
            val command = "CLASSPATH='${ctx.applicationInfo.sourceDir}' exec app_process /system/bin " +
                "${RootHelper::class.java.name} ${ctx.packageName} $token"
            val started = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            process = started
            // Its output must be read, or it stops once the pipe is full. Ending early (no root)
            // ends the wait.
            Thread {
                try {
                    started.inputStream.bufferedReader().forEachLine { Log.i(TAG, "helper: $it") }
                } catch (_: Exception) {}
                arrived.countDown()
            }.apply { isDaemon = true }.start()
            arrived.await(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
            received?.let { binder ->
                attached = transact(binder, RootProtocol.ATTACH) {
                    writeInt(Process.myUid())
                    writeStrongBinder(life)
                } != null
                if (attached) helper = binder
            }
        } catch (e: Exception) {
            Log.w(TAG, "no root helper", e)
        } finally {
            ctx.unregisterReceiver(receiver)
            // Left alone, an unanswered root prompt would keep su and its reader for good.
            if (!attached) process?.destroyForcibly()
        }
        return attached
    }

    /**
     * Starts [target] on a display of ours. Blocks: not for the main thread.
     *
     * @param followHandOff should what is started leave the display empty and another window open
     *   on the default one instead, that one is moved onto the display.
     */
    fun start(target: LaunchTarget, displayId: Int, followHandOff: Boolean = false): Boolean = request(RootProtocol.START) {
        writeInt(displayId)
        writeInt(if (target is LaunchTarget.Explicit && !target.ownTask) 0 else 1)
        writeInt(if (followHandOff) 1 else 0)
        when (target) {
            is LaunchTarget.Explicit -> {
                writeInt(RootProtocol.KIND_INTENT)
                target.intent.writeToParcel(this, 0)
            }
            is LaunchTarget.Pending -> {
                writeInt(RootProtocol.KIND_PENDING_INTENT)
                target.pendingIntent.writeToParcel(this, 0)
            }
        }
    } == 1

    /** The number of tasks showing on a display, or -1 if unknown. Blocks briefly. */
    fun taskCount(displayId: Int): Int = request(RootProtocol.TASKS) { writeInt(displayId) } ?: -1

    fun sendMotion(event: MotionEvent, displayId: Int) = send(RootProtocol.MOTION) {
        writeInt(displayId)
        event.writeToParcel(this, 0)
    }

    fun sendKey(keyCode: Int, displayId: Int) = send(RootProtocol.KEY) {
        writeInt(displayId)
        writeInt(keyCode)
    }

    private fun request(code: Int, write: Parcel.() -> Unit): Int? = helper?.let { transact(it, code, write) }

    private fun transact(binder: IBinder, code: Int, write: Parcel.() -> Unit): Int? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.write()
            if (!binder.transact(code, data, reply, 0)) null
            else if (reply.dataSize() > 0) reply.readInt() else 0
        } catch (e: Exception) {
            Log.w(TAG, "request $code failed", e)
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** Doesn't wait for the helper; calls arrive in the order made. */
    private fun send(code: Int, write: Parcel.() -> Unit) {
        val binder = helper ?: return
        val data = Parcel.obtain()
        try {
            data.write()
            binder.transact(code, data, null, IBinder.FLAG_ONEWAY)
        } catch (e: Exception) {
            Log.w(TAG, "request $code failed", e)
        } finally {
            data.recycle()
        }
    }
}
