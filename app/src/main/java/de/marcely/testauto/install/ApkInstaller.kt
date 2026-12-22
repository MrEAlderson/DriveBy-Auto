package de.marcely.testauto.install

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import java.io.File
import java.lang.ref.WeakReference
import de.marcely.testauto.R
import de.marcely.testauto.setup.SpoofModule
import de.marcely.testauto.util.RootShell
import de.marcely.testauto.util.startSafely

/** Installs APKs through the system installer, or silently with root (`pm install`). */
object ApkInstaller {

    /** The system installer (asks the user to confirm; may first ask for the permission to install). */
    fun session(context: Context, pkg: String, parts: List<File>) {
        val app = context.applicationContext
        if (!app.packageManager.canRequestPackageInstalls()) {
            app.startSafely(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(pkg) }
        commit(app, params) { session ->
            parts.forEach { apk ->
                session.openWrite(apk.name, 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; session.fsync(out) }
            }
        }
    }

    /**
     * Commits a session of the system installer once [fill] has written into it. One that fails
     * on the way is abandoned: left alone it would stay, with what was written. [receiver] is told
     * what becomes of it.
     */
    fun commit(
        context: Context, params: PackageInstaller.SessionParams,
        receiver: Class<out BroadcastReceiver> = ResultReceiver::class.java, fill: (PackageInstaller.Session) -> Unit,
    ) {
        val app = context.applicationContext
        val installer = app.packageManager.packageInstaller
        val id = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(id).use { session ->
                fill(session)
                val pi = PendingIntent.getBroadcast(app, id, Intent(app, receiver),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                session.commit(pi.intentSender)
                committed = true
            }
        } finally {
            if (!committed) try {
                installer.abandonSession(id)
            } catch (e: Exception) {
                android.util.Log.w("ApkInstaller", "can't abandon session $id", e)
            }
        }
    }

    /**
     * Root install with `pm`: no confirmation dialog, downgrades allowed. If a copy with a
     * different certificate (or one that can't be downgraded) blocks it, the user is asked before
     * that copy is removed, data and all. A differently signed *system* package can't be replaced
     * this way.
     *
     * [done] gets an error, or null on success, on a background thread. [cancelled] runs in its
     * place if the user declines, or has left [screen] before being asked. Blocking: call off
     * the main thread, which is also why the screen is only held weakly.
     */
    fun root(
        screen: WeakReference<Activity>, pkg: String, parts: List<File>, installerPackage: String? = null,
        cancelled: () -> Unit = {}, done: (String?) -> Unit,
    ) {
        // Both end up in shell commands: only what a package name can be.
        if (!PACKAGE_NAME.matches(pkg) || installerPackage != null && !PACKAGE_NAME.matches(installerPackage)) {
            done("invalid package name")
            return
        }
        val out = rootInstall(parts, installerPackage)
        if (BLOCKED.none { it in out }) {
            done(outcome(out))
            return
        }
        Handler(Looper.getMainLooper()).post {
            val activity = screen.get()?.takeUnless { it.isFinishing || it.isDestroyed }
            if (activity == null) {
                cancelled()
                return@post
            }
            AlertDialog.Builder(activity)
                .setTitle(R.string.replace_title)
                .setMessage(activity.getString(R.string.replace_body, pkg, pmError(out)))
                .setPositiveButton(R.string.replace_confirm) { _, _ ->
                    Thread {
                        val error = try {
                            su("pm uninstall $pkg")
                            outcome(rootInstall(parts, installerPackage))
                        } catch (e: Exception) {
                            android.util.Log.w("ApkInstaller", "replacing $pkg failed", e)
                            e.message ?: e.toString()
                        }
                        done(error)
                    }.start()
                }
                .setNegativeButton(android.R.string.cancel) { _, _ -> cancelled() }
                .setOnCancelListener { cancelled() }
                .show()
        }
    }

    private fun outcome(out: String): String? = if (out.contains("Success")) null else pmError(out)

    private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

    private val BLOCKED = listOf("INSTALL_FAILED_UPDATE_INCOMPATIBLE", "signatures do not match", "INSTALL_FAILED_VERSION_DOWNGRADE")

    private fun rootInstall(parts: List<File>, installerPackage: String?): String {
        // --bypass-low-target-sdk-block only exists from Android 14; older pm rejects unknown options.
        val bypass = if (Build.VERSION.SDK_INT >= 34) " --bypass-low-target-sdk-block" else ""
        val from = if (installerPackage != null) " -i $installerPackage" else ""
        val created = su("pm install-create -r -d$from$bypass -S ${parts.sumOf { it.length() }}")
        val sid = Regex("\\[(\\d+)]").find(created)?.groupValues?.get(1)
            ?: return if (created.isBlank()) "root access denied" else created
        for (apk in parts) {
            val w = su("pm install-write -S ${apk.length()} $sid ${apk.name} ${apk.absolutePath}")
            if (!w.contains("Success")) { su("pm install-abandon $sid"); return w }
        }
        return su("pm install-commit $sid")
    }

    /** The meaningful line of pm's output: the failure or exception message, not a stack frame. */
    private fun pmError(out: String): String {
        val lines = out.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return lines.firstOrNull { it.startsWith("Failure") || it.startsWith("Error") }
            ?: lines.firstOrNull { "Exception:" in it }?.substringAfter("Exception:")?.trim()
            ?: lines.lastOrNull { !it.startsWith("at ") }
            ?: "pm failed"
    }

    private fun su(cmd: String): String = try {
        val result = RootShell.run(cmd, 120)
        if (result.code == RootShell.TIMED_OUT) result.output + "Error: root command timed out" else result.output
    } catch (e: Exception) {
        e.toString()
    }

    /** Receives the installer's status: asks the user to confirm, then reports the outcome. */
    class ResultReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                    ctx.startSafely(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                PackageInstaller.STATUS_SUCCESS -> Toast.makeText(ctx, when (intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)) {
                    AndroidAutoInstaller.PACKAGE -> R.string.aa_install_done
                    SpoofModule.PACKAGE -> R.string.spoof_install_done
                    else -> R.string.app_install_done
                }, Toast.LENGTH_LONG).show()
                else -> Toast.makeText(ctx, ctx.getString(R.string.aa_install_failed,
                    intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "?"), Toast.LENGTH_LONG).show()
            }
        }
    }
}
