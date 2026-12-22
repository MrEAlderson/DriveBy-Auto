package de.marcely.testauto.util

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Runs [work] on a thread of its own. What it throws is logged: uncaught, it would end the app. */
fun backgroundThread(name: String, work: () -> Unit) {
    Thread({
        try {
            work()
        } catch (e: Exception) {
            Log.e("Threads", "$name failed", e)
        }
    }, name).start()
}

/**
 * For what a receiver other apps can reach does with the intent: one with extras that can't be read
 * (of a class this app doesn't have, for one) throws, and would end the app.
 */
inline fun receiveSafely(receive: () -> Unit) {
    try {
        receive()
    } catch (e: RuntimeException) {
        Log.w("Threads", "can't take a broadcast", e)
    }
}

/**
 * Something done on one thread while another waits for its answer, but not forever. Given up
 * before it has begun, it isn't done at all: the one waiting has gone on by then, and it would
 * come too late, or a second time.
 */
internal class Errand<T : Any>(private val action: () -> T?) : Runnable {
    private val taken = AtomicBoolean()
    private val done = CountDownLatch(1)
    @Volatile private var answer: T? = null

    override fun run() {
        if (!taken.compareAndSet(false, true)) return
        try {
            answer = action()
        } finally {
            done.countDown()
        }
    }

    /**
     * The answer; null if there is none, or it hasn't begun after [waitMs]. One under way can't be
     * taken back: it is given [finishMs] more.
     */
    fun await(waitMs: Long, finishMs: Long): T? {
        if (done.await(waitMs, TimeUnit.MILLISECONDS)) return answer
        if (taken.compareAndSet(false, true)) return null
        done.await(finishMs, TimeUnit.MILLISECONDS)
        return answer
    }
}

/** Runs [action] on the main thread and waits for its answer, see [Errand]. Null also if it throws. */
fun <T : Any> onMainWithin(waitMs: Long, finishMs: Long = waitMs, action: () -> T?): T? {
    val errand = Errand {
        try {
            action()
        } catch (e: Exception) {
            Log.w("Threads", "failed on the main thread", e)
            null
        }
    }
    if (Looper.getMainLooper().isCurrentThread) {
        errand.run()
        return errand.await(0, 0)
    }
    val main = Handler(Looper.getMainLooper())
    main.post(errand)
    return errand.await(waitMs, finishMs).also { main.removeCallbacks(errand) }
}
