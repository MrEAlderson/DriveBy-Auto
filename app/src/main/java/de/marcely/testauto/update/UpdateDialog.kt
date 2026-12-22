package de.marcely.testauto.update

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import android.text.method.ScrollingMovementMethod
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.isVisible
import com.google.android.material.progressindicator.LinearProgressIndicator
import de.marcely.testauto.R
import de.marcely.testauto.util.startSafely

/** Offers a found update and follows it through download and installation. */
class UpdateDialog(private val activity: Activity, private val updates: UpdateViewModel) {
    private var dialog: AlertDialog? = null

    /** Opens, changes or closes the dialog, as [state] has it. */
    fun show(state: UpdateUiState) {
        val release = state.release
        if (release == null || !state.isDialogVisible) {
            close()
            return
        }
        val dialog = dialog ?: create().also { dialog = it }
        // A running download is only stopped by its Cancel button, not by an accidental tap.
        dialog.setCancelable(!state.isBusy)
        dialog.setTitle(when (state.phase) {
            UpdatePhase.DOWNLOADING -> R.string.update_title_downloading
            UpdatePhase.INSTALLING -> R.string.update_title_installing
            UpdatePhase.NEEDS_PERMISSION -> R.string.update_title_permission
            UpdatePhase.INSTALL_FAILED -> R.string.update_title_failed
            else -> R.string.update_title_available
        })
        showContent(dialog, state, release)
        showButtons(dialog, state)
    }

    /** Takes the dialog off the screen, which is going away or has nothing more to show. */
    fun close() {
        dialog?.dismiss()
        dialog = null
    }

    private fun create(): AlertDialog {
        val icon = AppCompatResources.getDrawable(activity, R.drawable.ic_update)?.mutate()
        icon?.setTint(activity.getColor(R.color.ui_accent))
        // The buttons need a text to be there at all; showButtons gives them theirs.
        val dialog = AlertDialog.Builder(activity)
            .setIcon(icon)
            .setTitle(R.string.update_title_available)
            .setView(R.layout.dialog_update)
            .setPositiveButton(R.string.update_now, null)
            .setNeutralButton(R.string.update_install, null)
            .setNegativeButton(R.string.later, null)
            .setOnCancelListener {
                dialog = null
                updates.dismissDialog()
            }
            .show()
        dialog.findViewById<TextView>(R.id.update_notes)!!.movementMethod = ScrollingMovementMethod()
        return dialog
    }

    private fun showContent(dialog: AlertDialog, state: UpdateUiState, release: AppRelease) {
        val message = dialog.findViewById<TextView>(R.id.update_message)!!
        val progress = dialog.findViewById<LinearProgressIndicator>(R.id.update_progress)!!
        val notes = dialog.findViewById<TextView>(R.id.update_notes)!!
        val offered = when (state.phase) {
            UpdatePhase.DOWNLOADING, UpdatePhase.INSTALLING, UpdatePhase.NEEDS_PERMISSION, UpdatePhase.INSTALL_FAILED -> false
            else -> true
        }

        val waiting = state.phase == UpdatePhase.INSTALLING
        // It can only be made indeterminate while it is out of sight.
        if (progress.isIndeterminate != waiting) {
            progress.visibility = View.GONE
            progress.isIndeterminate = waiting
        }
        if (!waiting) progress.progress = state.downloadPercent
        progress.isVisible = state.isBusy

        message.text = when (state.phase) {
            UpdatePhase.DOWNLOADING -> activity.getString(R.string.update_percent, state.downloadPercent)
            UpdatePhase.INSTALLING -> activity.getString(R.string.update_installing_body)
            UpdatePhase.NEEDS_PERMISSION -> activity.getString(R.string.update_permission_body)
            UpdatePhase.INSTALL_FAILED -> state.problem?.let { activity.getString(it.text) }.orEmpty()
            else -> {
                val versions = activity.getString(R.string.update_versions, state.currentVersion, release.version)
                if (release.apkSize > 0) "$versions · ${Formatter.formatShortFileSize(activity, release.apkSize)}" else versions
            }
        }
        notes.isVisible = offered && release.notes.isNotEmpty()
        if (notes.text.toString() != release.notes) notes.text = release.notes
    }

    private fun showButtons(dialog: AlertDialog, state: UpdateUiState) {
        val phase = state.phase
        val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val install = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        val later = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
        // Listeners of their own: the builder's would close the dialog.
        fun Button.does(text: Int, action: () -> Unit) {
            setText(text)
            setOnClickListener { action() }
        }
        positive.isVisible = phase != UpdatePhase.INSTALLING || state.isInstallCancellable
        when (phase) {
            UpdatePhase.DOWNLOADING -> positive.does(android.R.string.cancel, updates::cancelDownload)
            UpdatePhase.INSTALLING -> positive.does(android.R.string.cancel, updates::cancelInstall)
            UpdatePhase.NEEDS_PERMISSION -> positive.does(R.string.update_open_settings) {
                activity.startSafely(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            }
            UpdatePhase.INSTALL_FAILED -> positive.does(R.string.update_retry, updates::installUpdate)
            else -> positive.does(R.string.update_now, updates::installUpdate)
        }
        install.isVisible = phase == UpdatePhase.NEEDS_PERMISSION
        install.does(R.string.update_install, updates::installUpdate)
        later.isVisible = phase != UpdatePhase.DOWNLOADING && phase != UpdatePhase.INSTALLING
        later.does(R.string.later, updates::dismissDialog)
    }
}
