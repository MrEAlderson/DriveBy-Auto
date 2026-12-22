package de.marcely.testauto.update

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import de.marcely.testauto.MainActivity
import de.marcely.testauto.util.RootShell
import de.marcely.testauto.util.backgroundThread

/** Receives the package installer's answer about an update, and notices that this app was replaced. */
class UpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) onUpdated(context.applicationContext)
        else onInstallStatus(context, intent)
    }

    private fun onInstallStatus(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                report(InstallResult.Confirming)
                try {
                    // Not the one of an earlier try, which may still be open.
                    context.startActivity(confirm!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                } catch (e: Exception) {
                    Log.w(TAG, "can't open the installer", e)
                    report(InstallResult.Failed(UpdateProblem.NO_INSTALLER))
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> report(InstallResult.Cancelled)
            else -> {
                Log.w(TAG, "update failed ($status): ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                report(InstallResult.Failed(when (status) {
                    PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                        UpdateProblem.DOES_NOT_FIT
                    PackageInstaller.STATUS_FAILURE_STORAGE -> UpdateProblem.NO_SPACE
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> UpdateProblem.BLOCKED
                    else -> UpdateProblem.INSTALL
                }))
            }
        }
    }

    private fun onUpdated(context: Context) {
        val pending = goAsync()
        backgroundThread("updated") {
            try {
                // Not for updates installed some other way (Android Studio, a file manager).
                val relaunch = UpdateRelaunch.take(context)
                ApkUpdateInstaller.directory(context).deleteRecursively()
                ApkUpdateInstaller(context).discard()
                // A background receiver may not open activities, but the shell may.
                if (relaunch) RootShell.run(
                    "am start -n ${context.packageName}/${MainActivity::class.java.name}", RELAUNCH_TIMEOUT_S)
            } finally {
                pending?.finish()
            }
        }
    }

    companion object {
        private const val TAG = "UpdateReceiver"
        /** Within the time the system gives a receiver. */
        private const val RELAUNCH_TIMEOUT_S = 8L

        /** Who shows what becomes of an install. Main thread only. */
        internal var listener: ((InstallResult) -> Unit)? = null

        private fun report(result: InstallResult) {
            listener?.invoke(result)
        }
    }
}

/** Remembers, across the end of this process, that the app was open as an update was installed. */
object UpdateRelaunch {
    private const val PREFS = "update"
    private const val KEY_REQUESTED_AT = "relaunch_requested_at"
    private const val WINDOW_MS = 10 * 60_000L

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // commit(): the process is killed by the installation that follows.
    @SuppressLint("ApplySharedPref")
    fun request(context: Context, wanted: Boolean) {
        prefs(context).edit().putLong(KEY_REQUESTED_AT, if (wanted) System.currentTimeMillis() else 0L).commit()
    }

    /** Whether the app is to be opened again. True only once. */
    fun take(context: Context): Boolean {
        val requestedAt = prefs(context).getLong(KEY_REQUESTED_AT, 0L)
        request(context, false)
        return System.currentTimeMillis() - requestedAt in 0..WINDOW_MS
    }
}
