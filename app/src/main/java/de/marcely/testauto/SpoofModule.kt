package de.marcely.testauto

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import de.marcely.testauto.carapp.ModuleScope
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * The AA Spoof module (:aahook), which this app ships as an asset: whether it is installed, active
 * and the very build that belongs to this app, and installing it.
 */
object SpoofModule {
    const val PACKAGE = "de.marcely.aahook"
    private const val ASSET = "aahook.apk"

    enum class State { NOT_INSTALLED, OUTDATED, INACTIVE, READY }

    fun state(ctx: Context): State {
        val pi = installed(ctx) ?: return State.NOT_INSTALLED
        return when {
            !matchesApp(ctx, pi) -> State.OUTDATED
            !SpoofBridge.moduleLoaded() -> State.INACTIVE
            else -> State.READY
        }
    }

    /** Version of the installed module, or "?" if there is none. */
    fun installedVersion(ctx: Context): String = installed(ctx)?.versionName ?: "?"

    /** Version of this app, which is also that of the module bundled with it. */
    fun appVersion(ctx: Context): String = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"

    private fun installed(ctx: Context): PackageInfo? = try {
        ctx.packageManager.getPackageInfo(PACKAGE, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /**
     * Same version *and* same build: Android keeps the APK as it was installed, so comparing it to
     * the bundled one also notices module changes made without a version bump.
     */
    private fun matchesApp(ctx: Context, pi: PackageInfo): Boolean {
        val app = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (pi.longVersionCode != app.longVersionCode) return false
        val key = "${pi.applicationInfo?.sourceDir}@${pi.lastUpdateTime}"
        match?.let { (k, same) -> if (k == key) return same }
        val same = try {
            val bundled = ctx.assets.open(ASSET).use { sha256(it) }
            val installed = File(pi.applicationInfo!!.sourceDir).inputStream().use { sha256(it) }
            bundled.contentEquals(installed)
        } catch (e: Exception) {
            android.util.Log.w("SpoofModule", "can't compare the module, going by its version", e)
            true
        }
        match = key to same
        return same
    }

    /** Last comparison, per installed APK. */
    @Volatile private var match: Pair<String, Boolean>? = null

    private fun sha256(input: InputStream): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf)
            if (n < 0) return md.digest()
            md.update(buf, 0, n)
        }
    }

    /** Installs or updates the module to the bundled build; with root it is activated as well. */
    fun install(activity: Activity) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.spoof_install_title)
            .setMessage(activity.getString(R.string.spoof_install_confirm, appVersion(activity)))
            .setPositiveButton(R.string.aa_install_root) { _, _ -> installRoot(activity) }
            .setNeutralButton(R.string.aa_install_normal) { _, _ -> installSession(activity) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun installSession(activity: Activity) = Thread {
        try {
            ApkInstaller.session(activity, PACKAGE, listOf(extract(activity)))
        } catch (e: Exception) {
            fail(activity, e.message ?: e.toString())
        }
    }.start()

    private fun installRoot(activity: Activity) {
        Toast.makeText(activity, R.string.spoof_installing, Toast.LENGTH_SHORT).show()
        Thread {
            try {
                ApkInstaller.root(activity, PACKAGE, listOf(extract(activity))) { error ->
                    if (error != null) fail(activity, error) else activateBlocking(activity)
                }
            } catch (e: Exception) {
                fail(activity, e.message ?: e.toString())
            }
        }.start()
    }

    /** Enables the module for this app with root and restarts this app, so that it gets loaded. */
    fun activate(activity: Activity) {
        Toast.makeText(activity, R.string.spoof_activating, Toast.LENGTH_SHORT).show()
        Thread { activateBlocking(activity) }.start()
    }

    private fun activateBlocking(activity: Activity) {
        val ok = ModuleScope.activate(activity.packageName)
        activity.runOnUiThread {
            if (ok) restartApp(activity)
            else if (!activity.isFinishing && !activity.isDestroyed) AlertDialog.Builder(activity)
                .setMessage(R.string.spoof_activate_failed)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    private fun fail(activity: Activity, error: String) = activity.runOnUiThread {
        Toast.makeText(activity, activity.getString(R.string.aa_install_failed, error), Toast.LENGTH_LONG).show()
    }

    private fun extract(ctx: Context): File {
        val file = File(ctx.cacheDir, ASSET)
        ctx.assets.open(ASSET).use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    /** Modules are only injected when a process starts. */
    fun restartApp(ctx: Context) {
        val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.component ?: return
        ctx.startActivity(Intent.makeRestartActivityTask(launch))
        Runtime.getRuntime().exit(0)
    }
}
