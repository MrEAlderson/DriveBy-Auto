package de.marcely.testauto.util

import java.io.IOException
import java.util.concurrent.TimeUnit

/** Runs a command as root, never for longer than asked. */
object RootShell {
    /** The [Result.code] of a command that was still running when its time was up. */
    const val TIMED_OUT = -1
    /** How long the last of the output may take to come in after the command has ended. */
    private const val DRAIN_MS = 1000L

    class Result(val code: Int, val output: String)

    /** Throws [IOException] if there is no `su` to start. Blocking: not for the main thread. */
    @Throws(IOException::class)
    fun run(command: String, timeoutSeconds: Long): Result {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val output = StringBuffer()
        // Read aside: reading ends only when su does, which an unanswered root prompt never does.
        val reader = Thread {
            try {
                process.inputStream.bufferedReader().forEachLine { output.append(it).append('\n') }
            } catch (_: IOException) {}
        }.apply { isDaemon = true }
        return try {
            reader.start()
            if (process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                reader.join(DRAIN_MS)
                Result(process.exitValue(), output.toString())
            } else Result(TIMED_OUT, output.toString())
        } finally {
            process.destroyForcibly()
        }
    }
}
