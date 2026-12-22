package de.marcely.testauto.update

import android.app.Application
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import de.marcely.testauto.R
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.util.backgroundThread
import java.io.File

enum class UpdatePhase { IDLE, CHECKING, UP_TO_DATE, CHECK_FAILED, AVAILABLE, DOWNLOADING, NEEDS_PERMISSION, INSTALLING, INSTALL_FAILED }

/** Why an update didn't work out, as the dialog tells it. */
enum class UpdateProblem(@param:StringRes val text: Int) {
    DOWNLOAD(R.string.update_problem_download),
    NO_SPACE(R.string.update_problem_space),
    INSTALL(R.string.update_problem_install),
    DOES_NOT_FIT(R.string.update_problem_conflict),
    BLOCKED(R.string.update_problem_blocked),
    NO_INSTALLER(R.string.update_problem_installer),
}

data class UpdateUiState(
    val currentVersion: String = "",
    val phase: UpdatePhase = UpdatePhase.IDLE,
    /** The newer release, once one was found. */
    val release: AppRelease? = null,
    /** 0 to 100. */
    val downloadPercent: Int = 0,
    val problem: UpdateProblem? = null,
    val isDialogVisible: Boolean = false,
    /** The user is back from Android's installer, which may have been confirmed, or left without a word. */
    val isInstallCancellable: Boolean = false,
) {
    val isBusy: Boolean get() = phase == UpdatePhase.DOWNLOADING || phase == UpdatePhase.INSTALLING
}

/**
 * Looks for updates and takes a found one through download and installation. Main thread only; the
 * work is handed to [background], and its results come back by way of [main].
 */
class UpdateViewModel(
    currentVersion: String,
    private val checksOnOpen: () -> Boolean,
    private val fetchLatest: () -> AppRelease?,
    private val installer: UpdateInstaller,
    private val background: (String, () -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val clock: () -> Long,
    private val log: (Exception) -> Unit,
) : ViewModel() {

    var state = UpdateUiState(currentVersion = currentVersion)
        private set(value) {
            if (field == value) return
            field = value
            onChange?.invoke(value)
        }

    /** The screen showing [state]. */
    var onChange: ((UpdateUiState) -> Unit)? = null

    private var isChecking = false
    /** Whether the running check was asked for by hand, and so has to report its outcome. */
    private var isManualCheck = false
    private var lastSuccessfulCheckAt: Long? = null

    /** A download and the installation after it. */
    private class Install {
        @Volatile var isCancelled = false
    }

    /** The one under way: what an earlier, cancelled one still has to say doesn't count. */
    private var current: Install? = null

    /** Android's installer has been opened and hasn't answered yet. */
    private var isConfirming = false

    private val onInstallResult: (InstallResult) -> Unit = { result ->
        isConfirming = result == InstallResult.Confirming
        if (state.release != null) when (result) {
            InstallResult.Confirming -> Unit
            InstallResult.Cancelled -> state = state.copy(phase = UpdatePhase.AVAILABLE)
            is InstallResult.Failed -> fail(result.problem)
        }
    }

    init {
        UpdateReceiver.listener = onInstallResult
    }

    override fun onCleared() {
        current?.isCancelled = true
        // Another screen's may have taken its place already.
        if (UpdateReceiver.listener === onInstallResult) UpdateReceiver.listener = null
    }

    /** The user opened the app. Silent unless there is something to install. */
    fun checkOnOpen() {
        if (!checksOnOpen()) return
        val last = lastSuccessfulCheckAt
        if (last != null && clock() - last < RECHECK_AFTER_MS) return
        check(manual = false)
    }

    fun checkNow() = check(manual = true)

    private fun check(manual: Boolean) {
        if (state.isBusy) {
            if (manual) state = state.copy(isDialogVisible = true)
            return
        }
        if (manual) {
            isManualCheck = true
            state = state.copy(phase = UpdatePhase.CHECKING, problem = null)
        }
        if (isChecking) return
        isChecking = true
        isManualCheck = manual
        background("update-check") {
            val result = runCatching(fetchLatest)
            main { onChecked(result) }
        }
    }

    private fun onChecked(result: Result<AppRelease?>) {
        isChecking = false
        // An update found earlier was started meanwhile.
        if (state.isBusy) return
        if (result.isFailure) {
            // An automatic check stays quiet and leaves whatever was shown before.
            if (isManualCheck) state = state.copy(phase = UpdatePhase.CHECK_FAILED)
            return
        }
        lastSuccessfulCheckAt = clock()
        val release = result.getOrNull()?.takeIf { UpdateChecker.isNewer(it.version, state.currentVersion) }
        state = if (release != null) state.copy(
            phase = UpdatePhase.AVAILABLE, release = release, problem = null, isDialogVisible = true,
        ) else state.copy(
            phase = if (isManualCheck) UpdatePhase.UP_TO_DATE else UpdatePhase.IDLE, release = null, isDialogVisible = false,
        )
    }

    fun showDialog() {
        if (state.release != null) state = state.copy(isDialogVisible = true)
    }

    /**
     * The user is back at the app. Android's installer closes as soon as it is confirmed and goes on
     * unseen, so this doesn't tell whether it was: the user gets a way out, in case it wasn't.
     */
    fun onReturn() {
        if (isConfirming && state.phase == UpdatePhase.INSTALLING) state = state.copy(isInstallCancellable = true)
    }

    fun cancelInstall() {
        if (state.phase != UpdatePhase.INSTALLING || !state.isInstallCancellable) return
        isConfirming = false
        state = state.copy(phase = UpdatePhase.AVAILABLE, isInstallCancellable = false)
        background("update-discard") { installer.discard() }
    }

    /** "Later": the update stays listed in the settings. */
    fun dismissDialog() {
        if (!state.isBusy) state = state.copy(isDialogVisible = false)
    }

    fun installUpdate() {
        val release = state.release ?: return
        if (state.isBusy) return
        val install = Install()
        current = install
        state = state.copy(phase = UpdatePhase.DOWNLOADING, downloadPercent = 0, problem = null, isDialogVisible = true)

        /** Back on the main thread, unless the user has cancelled meanwhile. */
        fun report(change: () -> Unit) = main { if (current === install && !install.isCancelled) change() }

        background("update-install") {
            var apk: File? = null
            try {
                var shown = 0
                apk = installer.download(release, { install.isCancelled }) { progress ->
                    val percent = (progress * 100).toInt()
                    if (percent != shown) {
                        shown = percent
                        report { state = state.copy(downloadPercent = percent) }
                    }
                }
                val allowed = installer.canInstall()
                if (!install.isCancelled) {
                    if (allowed) {
                        report { state = state.copy(phase = UpdatePhase.INSTALLING, isInstallCancellable = false) }
                        installer.install(apk)
                    } else report { state = state.copy(phase = UpdatePhase.NEEDS_PERMISSION) }
                }
            } catch (_: InstallNotAllowedException) {
                report { state = state.copy(phase = UpdatePhase.NEEDS_PERMISSION) }
            } catch (e: Exception) {
                if (!install.isCancelled) log(e)
                report {
                    fail(when {
                        e is UpdateException -> e.problem
                        apk == null -> UpdateProblem.DOWNLOAD
                        else -> UpdateProblem.INSTALL
                    })
                }
            }
        }
    }

    fun cancelDownload() {
        if (state.phase != UpdatePhase.DOWNLOADING) return
        current?.isCancelled = true
        current = null
        state = state.copy(phase = UpdatePhase.AVAILABLE, isDialogVisible = false)
    }

    private fun fail(problem: UpdateProblem) {
        state = state.copy(phase = UpdatePhase.INSTALL_FAILED, problem = problem, isDialogVisible = true)
    }

    companion object {
        /** Reopening the app within this time doesn't ask GitHub again. */
        private const val RECHECK_AFTER_MS = 60 * 60_000L

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app: Application = checkNotNull(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY])
                val handler = Handler(Looper.getMainLooper())
                UpdateViewModel(
                    currentVersion = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty(),
                    checksOnOpen = { CarRail.Settings.updateCheckOnOpen(app) },
                    fetchLatest = { UpdateChecker.fetchLatest(Build.SUPPORTED_ABIS.toList()) },
                    installer = ApkUpdateInstaller(app),
                    background = ::backgroundThread,
                    main = { handler.post(it) },
                    clock = SystemClock::elapsedRealtime,
                    log = { Log.w("UpdateViewModel", "update failed", it) },
                )
            }
        }
    }
}
