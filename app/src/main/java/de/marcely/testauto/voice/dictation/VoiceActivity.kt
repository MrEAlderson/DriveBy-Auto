package de.marcely.testauto.voice.dictation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.max

/**
 * Whether somebody is speaking: Silero VAD (MIT; 6.x, same inputs and outputs as 5), a small neural model run with ONNX Runtime,
 * in place of a loudness threshold, which in a car takes bumps, indicators and the engine for
 * a voice. One model for the process, loaded ahead on a thread of its own; [open] gives each
 * listening its own [Stream]. Null from [open] where the model isn't there (yet, or at all): the
 * caller then goes by loudness.
 */
internal object VoiceActivity {
    private const val TAG = "VoiceInput"
    /** Made by the build from the published model (see app/build.gradle.kts). */
    private const val MODEL = "voice/vad.onnx"

    internal class Model(val env: OrtEnvironment, val session: OrtSession)

    @Volatile private var model: Model? = null
    /** No ONNX Runtime for this processor: for good. */
    @Volatile private var broken = false
    /** Any other failure (memory, say) is tried again after a while. */
    @Volatile private var retryAt = 0L
    @Volatile private var loading = false

    /** Loads it ahead (once). */
    fun warm(context: Context) {
        if (model != null || broken || loading || SystemClock.uptimeMillis() < retryAt) return
        loading = true
        val app = context.applicationContext
        Thread({
            try {
                val bytes = app.assets.open(MODEL).use { it.readBytes() }
                val env = OrtEnvironment.getEnvironment()
                val session = OrtSession.SessionOptions().use { options ->
                    // It is run on every 32 ms of audio: one thread, and no thread pool to wake.
                    options.setIntraOpNumThreads(1)
                    options.setInterOpNumThreads(1)
                    env.createSession(bytes, options)
                }
                model = Model(env, session)
                Log.d(TAG, "Voice activity model loaded")
            } catch (e: Throwable) {
                Log.w(TAG, "Voice activity model could not be loaded", e)
                if (e is LinkageError) broken = true else retryAt = SystemClock.uptimeMillis() + RETRY_AFTER_MS
            } finally {
                loading = false
            }
        }, "VoiceInput-vad-load").start()
    }

    /** A detector for one listening; null if the model isn't loaded. */
    fun open(): Stream? = model?.let { Stream(it) }

    /**
     * One listening's detector: 16 kHz 16-bit mono audio goes in, as it comes (any length), and
     * how likely it is speech comes out. Not for more than one thread.
     */
    class Stream internal constructor(private val model: Model) {
        /** The model failed once: its answers are no longer to be had. */
        var broken = false
            private set

        private var state = FloatArray(STATE_SIZE)
        /** The model is given the end of the frame before as well. */
        private val input = FloatArray(CONTEXT + FRAME)
        private var filled = 0
        private val srTensorData = longArrayOf(16000L)

        /**
         * Speech probability, the highest of the frames that [pcm] (from [off], [len] bytes)
         * completed; -1 if it completed none, or the model failed.
         */
        fun feed(pcm: ByteArray, off: Int, len: Int): Float {
            if (broken) return -1f
            var best = -1f
            try {
                var i = off
                val end = off + (len and 1.inv())
                while (i < end) {
                    val s = ((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort()
                    input[CONTEXT + filled] = s / 32768f
                    filled++
                    i += 2
                    if (filled == FRAME) {
                        best = max(best, run())
                        // The next frame starts with the end of this one.
                        System.arraycopy(input, FRAME, input, 0, CONTEXT)
                        filled = 0
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Voice activity model failed", e)
                broken = true
                return -1f
            }
            return best
        }

        private fun run(): Float {
            val env = model.env
            OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, input.size.toLong())).use { x ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(state), longArrayOf(2, 1, 128)).use { s ->
                    // A single number, not a list of one.
                    OnnxTensor.createTensor(env, LongBuffer.wrap(srTensorData), longArrayOf()).use { sr ->
                        model.session.run(mapOf("input" to x, "state" to s, "sr" to sr)).use { out ->
                            val p = (out.get(0) as OnnxTensor).floatBuffer.get(0)
                            val next = (out.get(1) as OnnxTensor).floatBuffer
                            val fresh = FloatArray(STATE_SIZE)
                            next.get(fresh)
                            state = fresh
                            return p
                        }
                    }
                }
            }
        }
    }

    /** What the model is given at a time, at 16 kHz (32 ms), and how much of the last it keeps. */
    private const val FRAME = 512
    private const val CONTEXT = 64
    private const val STATE_SIZE = 2 * 128
    private const val RETRY_AFTER_MS = 30_000L
}
