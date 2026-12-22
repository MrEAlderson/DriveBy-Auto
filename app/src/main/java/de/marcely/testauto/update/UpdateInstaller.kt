package de.marcely.testauto.update

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import de.marcely.testauto.install.ApkInstaller
import de.marcely.testauto.util.RootShell
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** What became of an install that went through Android's package installer. */
sealed interface InstallResult {
    /** Android's confirmation has been opened. It doesn't always say so when the user leaves it. */
    data object Confirming : InstallResult
    /** The user closed Android's confirmation. */
    data object Cancelled : InstallResult
    data class Failed(val problem: UpdateProblem) : InstallResult
}

/** An update that can't go on for a [problem] that is known. */
class UpdateException(val problem: UpdateProblem) : IOException(problem.name)

/** The user has to let this app install others first. */
class InstallNotAllowedException : IOException("Not allowed to install apps")

/** Downloads a release and installs it over this app. All of it blocks: not for the main thread. */
interface UpdateInstaller {
    /** Android only lets apps the user has allowed open its installer. Not needed with root. */
    fun canInstall(): Boolean

    /**
     * Returns the verified APK, reusing an earlier complete download of the same release.
     * [onProgress] gets 0 to 1. Throws once [isCancelled].
     */
    fun download(release: AppRelease, isCancelled: () -> Boolean, onProgress: (Float) -> Unit): File

    /** A successful install ends this process. Throws [InstallNotAllowedException] if root won't do after all. */
    fun install(apk: File)

    /** Gives up an install the user hasn't confirmed: Android would keep its copy of the APK for days. */
    fun discard()
}

class ApkUpdateInstaller(context: Context) : UpdateInstaller {
    private val context = context.applicationContext

    override fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls() || hasRoot()

    override fun download(release: AppRelease, isCancelled: () -> Boolean, onProgress: (Float) -> Unit): File {
        // Android itself rejects an APK that isn't signed with the key of the installed app.
        val directory = directory(context).apply { mkdirs() }
        val target = File(directory, "DriveBy-Auto-${release.version.filter { it.isLetterOrDigit() || it == '.' }}.apk")
        directory.listFiles()?.filter { it != target }?.forEach { it.delete() }
        if (target.isFile && isValid(target, release)) return target
        target.delete()
        if (directory.usableSpace < release.apkSize) throw UpdateException(UpdateProblem.NO_SPACE)

        // A name of its own: a cancelled download may still be on its way out.
        val partial = File.createTempFile("update", ".part", directory)
        try {
            val connection = URL(release.apkUrl).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                connection.setRequestProperty("User-Agent", "DriveBy-Auto")
                if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${connection.responseCode}")
                val total = release.apkSize.takeIf { it > 0 } ?: connection.contentLengthLong
                connection.inputStream.use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        while (true) {
                            if (isCancelled()) throw InterruptedIOException("Cancelled")
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            written += read
                            if (total > 0) onProgress((written.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
            if (!isValid(partial, release)) throw IOException("The downloaded file is damaged")
            if (isCancelled()) throw InterruptedIOException("Cancelled")
            if (!partial.renameTo(target)) throw IOException("Can't keep the downloaded file")
        } finally {
            partial.delete()
        }
        return target
    }

    private fun isValid(apk: File, release: AppRelease): Boolean {
        if (release.apkSize > 0 && apk.length() != release.apkSize) return false
        val expected = release.apkSha256
        if (expected != null && sha256(apk) != expected) return false
        return context.packageManager.getPackageArchiveInfo(apk.path, 0)?.packageName == context.packageName
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * With root the update installs silently. Otherwise (or if that fails) Android's installer takes
     * over, which [UpdateReceiver] reports on; the user may have to confirm there.
     */
    override fun install(apk: File) {
        // Only reopen afterwards if the user is looking at the app right now.
        UpdateRelaunch.request(context, isInForeground())
        if (hasRoot()) {
            // Piped, because the package manager itself may not open files of an app.
            val result = RootShell.run("cat '${apk.absolutePath}' | pm install -r -S ${apk.length()}", INSTALL_TIMEOUT_S)
            // Normally not reached: replacing the app kills this process.
            if (result.code == 0) return
            Log.w(TAG, "root install failed (${result.code}): ${result.output.trim()}")
            // It may still be at it, and must not be joined by a second install.
            if (result.code == RootShell.TIMED_OUT) throw IOException("The installation took too long")
            // Android's installer would refuse it just the same.
            refusal(result.output)?.let { throw UpdateException(it) }
        }
        // Android's own request for it doesn't tell when the user turns it down.
        if (!context.packageManager.canRequestPackageInstalls()) throw InstallNotAllowedException()
        // Of an earlier try that this process didn't see the end of.
        discard()
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        // Android 12+ skips the confirmation when an app updates itself and installed itself before.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        ApkInstaller.commit(context, params, UpdateReceiver::class.java) { session ->
            session.openWrite("update.apk", 0, apk.length()).use { output ->
                apk.inputStream().use { it.copyTo(output) }
                session.fsync(output)
            }
        }
    }

    override fun discard() {
        val installer = context.packageManager.packageInstaller
        for (session in installer.mySessions) {
            if (session.appPackageName != context.packageName) continue
            try {
                installer.abandonSession(session.sessionId)
            } catch (e: Exception) {
                Log.w(TAG, "can't abandon session ${session.sessionId}", e)
            }
        }
    }

    private fun refusal(output: String): UpdateProblem? = when {
        "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in output || "INSTALL_FAILED_NO_MATCHING_ABIS" in output ||
            "INSTALL_FAILED_VERSION_DOWNGRADE" in output -> UpdateProblem.DOES_NOT_FIT
        "INSTALL_FAILED_INSUFFICIENT_STORAGE" in output -> UpdateProblem.NO_SPACE
        else -> null
    }

    private fun hasRoot(): Boolean = try {
        RootShell.run("id -u", ROOT_TIMEOUT_S).let { it.code == 0 && it.output.trim() == "0" }
    } catch (_: IOException) {
        false // there is no su to start
    }

    private fun isInForeground(): Boolean {
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    companion object {
        private const val TAG = "UpdateInstaller"
        private const val TIMEOUT_MS = 15_000
        private const val ROOT_TIMEOUT_S = 30L
        private const val INSTALL_TIMEOUT_S = 5 * 60L

        /** Where downloaded updates are kept until they are installed. */
        fun directory(context: Context) = File(context.cacheDir, "update")
    }
}
