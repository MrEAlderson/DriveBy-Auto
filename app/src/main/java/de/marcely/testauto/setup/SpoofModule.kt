package de.marcely.testauto.setup

import de.marcely.testauto.voice.Assistants
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import de.marcely.testauto.carapp.ModuleScope
import java.io.File
import java.io.InputStream
import java.lang.ref.WeakReference
import java.security.MessageDigest
import de.marcely.testauto.R
import de.marcely.testauto.install.ApkInstaller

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

    // Root calls can take minutes: what runs on a thread of its own gets the application context,
    // and the screen only weakly.

    private fun installSession(activity: Activity) = sessionThread(activity.applicationContext)

    private fun sessionThread(ctx: Context) = Thread {
        try {
            ApkInstaller.session(ctx, PACKAGE, listOf(extract(ctx)))
        } catch (e: Exception) {
            fail(ctx, e.message ?: e.toString())
        }
    }.start()

    private fun installRoot(activity: Activity) {
        Toast.makeText(activity, R.string.spoof_installing, Toast.LENGTH_SHORT).show()
        rootThread(activity.applicationContext, WeakReference(activity))
    }

    private fun rootThread(ctx: Context, screen: WeakReference<Activity>) = Thread {
        try {
            ApkInstaller.root(screen, PACKAGE, listOf(extract(ctx))) { error ->
                if (error != null) fail(ctx, error) else activateBlocking(ctx, screen)
            }
        } catch (e: Exception) {
            fail(ctx, e.message ?: e.toString())
        }
    }.start()

    /** Enables the module for this app with root and restarts this app, so that it gets loaded. */
    fun activate(activity: Activity) {
        Toast.makeText(activity, R.string.spoof_activating, Toast.LENGTH_SHORT).show()
        activateThread(activity.applicationContext, WeakReference(activity))
    }

    private fun activateThread(ctx: Context, screen: WeakReference<Activity>) =
        Thread { activateBlocking(ctx, screen) }.start()

    private fun activateBlocking(ctx: Context, screen: WeakReference<Activity>) {
        val ok = ModuleScope.activate(ctx.packageName, Assistants.packages(ctx))
        onMain(ctx) {
            if (ok) {
                restartApp(ctx)
                return@onMain
            }
            val activity = screen.get()?.takeUnless { it.isFinishing || it.isDestroyed }
            if (activity != null) AlertDialog.Builder(activity)
                .setMessage(R.string.spoof_activate_failed)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            else Toast.makeText(ctx, R.string.spoof_activate_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun fail(ctx: Context, error: String) = onMain(ctx) {
        Toast.makeText(ctx, ctx.getString(R.string.aa_install_failed, error), Toast.LENGTH_LONG).show()
    }

    private fun onMain(ctx: Context, run: () -> Unit) = ContextCompat.getMainExecutor(ctx).execute(run)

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
