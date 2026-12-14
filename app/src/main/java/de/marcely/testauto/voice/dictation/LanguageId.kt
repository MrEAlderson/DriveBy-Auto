package de.marcely.testauto.voice.dictation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Executors

/**
 * Which of the chosen languages is spoken: SpeechBrain's VoxLingua107 ECAPA-TDNN, a model made
 * only for telling languages apart, run on the phone with ONNX Runtime. It takes the audio as it
 * is (16 kHz) and gives how likely each of 107 languages is; only the chosen ones are compared, so
 * that a short phrase from a car's microphone is never taken for a language nobody speaks.
 *
 * One per process (every car screen runs in this one), loaded on a thread of its own and kept;
 * given back when Android runs short of memory while the app is in the background.
 */
internal object LanguageId {
    private const val TAG = "VoiceInput"
    /** Made by the build from the published model (see app/build.gradle.kts). */
    private const val MODEL = "voice/lang-id.onnx"

    /** The model's 107 outputs, in order: ISO 639-1 codes (and a few others). */
    private val LABELS = listOf(
        "ab", "af", "am", "ar", "as", "az", "ba", "be", "bg", "bn", "bo", "br", "bs", "ca", "ceb",
        "cs", "cy", "da", "de", "el", "en", "eo", "es", "et", "eu", "fa", "fi", "fo", "fr", "gl",
        "gn", "gu", "gv", "ha", "haw", "hi", "hr", "ht", "hu", "hy", "ia", "id", "is", "it", "iw",
        "ja", "jw", "ka", "kk", "km", "kn", "ko", "la", "lb", "ln", "lo", "lt", "lv", "mg", "mi",
        "mk", "ml", "mn", "mr", "ms", "mt", "my", "ne", "nl", "nn", "no", "oc", "pa", "pl", "ps",
        "pt", "ro", "ru", "sa", "sco", "sd", "si", "sk", "sl", "sn", "so", "sq", "sr", "su", "sv",
        "sw", "ta", "te", "tg", "th", "tk", "tl", "tr", "tt", "uk", "ur", "uz", "vi", "war", "yi",
        "yo", "zh",
    )

    /** Codes Android uses that the model knows by another name. */
    private val ALIASES = mapOf("he" to "iw", "nb" to "no", "jv" to "jw", "fil" to "tl")

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "VoiceInput-langid") }
    @Volatile private var model: Model? = null
    /** No ONNX Runtime for this processor: for good. */
    @Volatile private var broken = false
    /** Any other failure (memory, say) is tried again after a while. */
    @Volatile private var retryAt = 0L
    /** The samples of the last look, kept for the next (only the worker's thread touches it). */
    private var samples = FloatArray(0)
    @Volatile private var watching = false

    private class Model(val env: OrtEnvironment, val session: OrtSession, val input: String)

    fun available(context: Context): Boolean = !broken && SystemClock.uptimeMillis() >= retryAt && try {
        context.assets.openFd(MODEL).close()
        true
    } catch (_: IOException) {
        false
    }

    /** Loads it ahead, so that the first listening doesn't wait for it. */
    fun warm(context: Context) {
        if (model != null || !available(context)) return
        watchMemory(context.applicationContext)
        worker.execute { load(context) }
    }

    /**
     * How likely each of [codes] ("de", "en") is the language of the audio in [pcm] from byte
     * [from] to [to] (16-bit mono, 16 kHz), among them alone; null if it can't tell. The audio is
     * turned into samples here, on the worker, not by the caller. [done] runs on the worker, with
     * how long it took.
     */
    fun identify(
        context: Context, pcm: ByteArray, from: Int, to: Int, codes: List<String>,
        done: (Map<String, Float>?, Long) -> Unit,
    ) {
        worker.execute {
            val t = SystemClock.uptimeMillis()
            val odds = try {
                val count = (to - from) / 2
                if (samples.size < count) samples = FloatArray(count + count / 4)
                for (i in 0 until count) {
                    val at = from + 2 * i
                    samples[i] = ((pcm[at].toInt() and 0xFF) or (pcm[at + 1].toInt() shl 8)).toShort() / 32768f
                }
                load(context)?.let { score(it, samples, count, codes) }
            } catch (e: Throwable) {
                Log.w(TAG, "Language identification failed", e)
                null
            }
            done(odds, SystemClock.uptimeMillis() - t)
        }
    }

    private fun load(context: Context): Model? {
        model?.let { return it }
        if (broken || SystemClock.uptimeMillis() < retryAt) return null
        return try {
            val t = SystemClock.uptimeMillis()
            val env = OrtEnvironment.getEnvironment()
            // Not all the cores: the speech recognizer and the microphone want theirs.
            val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 3)
            val session = OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(threads)
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                env.createSession(mapAsset(context, MODEL), options)
            }
            Model(env, session, session.inputNames.first()).also {
                model = it
                Log.d(TAG, "Language model loaded in ${SystemClock.uptimeMillis() - t} ms")
            }
        } catch (e: Throwable) {
            // No ONNX Runtime for this processor (an x86 emulator), or a model not as expected.
            Log.w(TAG, "Language model could not be loaded", e)
            // Missing native code stays missing; anything else (memory) may pass.
            if (e is LinkageError) broken = true else retryAt = SystemClock.uptimeMillis() + RETRY_AFTER_MS
            null
        }
    }

    /** The model as it lies in the APK (stored uncompressed), mapped rather than read in. */
    private fun mapAsset(context: Context, name: String): ByteBuffer =
        context.assets.openFd(name).use { fd ->
            FileInputStream(fd.fileDescriptor).channel.use { channel ->
                channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }

    private const val RETRY_AFTER_MS = 30_000L

    private fun score(model: Model, samples: FloatArray, count: Int, codes: List<String>): Map<String, Float>? {
        val wanted = codes.distinct().mapNotNull { code ->
            LABELS.indexOf(ALIASES[code] ?: code).takeIf { it >= 0 }?.let { code to it }
        }
        if (wanted.isEmpty() || count <= 0) return null
        OnnxTensor.createTensor(model.env, FloatBuffer.wrap(samples, 0, count).slice(), longArrayOf(1, count.toLong())).use { input ->
            model.session.run(mapOf(model.input to input)).use { out ->
                // [1, 107], probabilities over all languages: shared out among the chosen.
                val probs = (out.get(0) as OnnxTensor).floatBuffer
                val raw = wanted.map { (code, i) -> code to probs.get(i) }
                val sum = raw.sumOf { it.second.toDouble() }
                if (sum <= 0) return null
                return raw.associate { (code, p) -> code to (p / sum).toFloat() }
            }
        }
    }

    /**
     * About 90 MB: given back once the app is in the background and Android asks for memory,
     * and loaded again on the next listening.
     */
    private fun watchMemory(app: Context) {
        if (watching) return
        watching = true
        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                @Suppress("DEPRECATION")
                if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) release()
            }
            override fun onConfigurationChanged(newConfig: Configuration) {}
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = release()
        })
    }

    /** Lets the model go, if it is loaded (also when only one language is left to listen in). */
    fun release() {
        if (model == null) return
        worker.execute {
            model?.let {
                Log.d(TAG, "Language model released")
                it.session.close()
            }
            model = null
        }
    }
}
