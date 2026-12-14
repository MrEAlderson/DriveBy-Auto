package de.marcely.testauto.util

import android.content.Context
import android.os.Build
import java.io.File
import java.util.Date

/**
 * Keeps what crashed the app in a file: on a head unit there is usually no logcat to look at
 * afterwards. Read it with
 * `adb pull /sdcard/Android/data/de.marcely.testauto/files/crash.log`.
 */
object CrashLog {
    private const val NAME = "crash.log"
    /** Beyond this the file starts over. */
    private const val MAX_BYTES = 256 * 1024L

    fun install(context: Context) {
        val app = context.applicationContext
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val file = File(app.getExternalFilesDir(null) ?: app.filesDir, NAME)
                if (file.length() > MAX_BYTES) file.delete()
                file.appendText("${Date()} Android ${Build.VERSION.SDK_INT}, thread ${thread.name}\n" +
                    "${error.stackTraceToString()}\n")
            } catch (_: Throwable) {
                // The crash goes on its way whether or not it could be written down.
            }
            next?.uncaughtException(thread, error)
        }
    }
}
