package de.marcely.testauto.setup

import android.app.Activity
import android.content.Context
import de.marcely.testauto.R
import de.marcely.testauto.install.AndroidAutoInstaller
import de.marcely.testauto.ui.CarRail

/**
 * Why a car screen can't be shown, when the reason is in this app's Android Auto setup: what to tell
 * the user instead of the app's technical error, and what fixes it.
 */
class SetupProblem(
    val message: String,
    /** The button that fixes it, then the other ways out. */
    val fixes: List<Pair<String, () -> Unit>>,
) {
    companion object {
        /**
         * What is wrong with the setup after [appLabel] failed, or null if nothing known is.
         * [refused]: the app turned us down as a car host. With the real Android Auto the module is
         * optional, so only then is a missing or inactive one the reason.
         */
        fun diagnose(activity: Activity, appLabel: CharSequence, refused: Boolean): SetupProblem? {
            val real = CarRail.Settings.aaMode(activity) == CarRail.Settings.AaMode.REAL
            if (real && !AndroidAutoInstaller.isInstalled(activity)) return androidAutoMissing(activity, appLabel)
            val module = SpoofModule.state(activity)
            return when {
                module == SpoofModule.State.OUTDATED -> moduleOutdated(activity, appLabel)
                module == SpoofModule.State.READY || (real && !refused) -> null
                module == SpoofModule.State.NOT_INSTALLED -> moduleMissing(activity, appLabel, real)
                else -> moduleInactive(activity, appLabel, real)
            }
        }

        private fun androidAutoMissing(activity: Activity, appLabel: CharSequence) = SetupProblem(
            activity.getString(
                when {
                    AndroidAutoInstaller.isHidden(activity) -> R.string.problem_aa_hidden
                    AndroidAutoInstaller.isStubInstalled(activity) -> R.string.problem_aa_stub
                    else -> R.string.problem_aa_missing
                },
                appLabel,
            ),
            listOf(
                activity.getString(R.string.aa_install_store) to { AndroidAutoInstaller.openStore(activity) },
                useMode(activity, R.string.problem_use_spoof, CarRail.Settings.AaMode.SPOOF),
            ),
        )

        private fun moduleMissing(activity: Activity, appLabel: CharSequence, real: Boolean) = SetupProblem(
            activity.getString(if (real) R.string.problem_module_needed else R.string.problem_module_missing, appLabel),
            listOfNotNull(
                activity.getString(R.string.spoof_install) to { SpoofModule.install(activity) },
                useRealInstead(activity, real),
            ),
        )

        private fun moduleOutdated(activity: Activity, appLabel: CharSequence) = SetupProblem(
            activity.getString(R.string.problem_module_outdated, appLabel,
                SpoofModule.installedVersion(activity), SpoofModule.appVersion(activity)),
            listOf(activity.getString(R.string.spoof_update) to { SpoofModule.install(activity) }),
        )

        private fun moduleInactive(activity: Activity, appLabel: CharSequence, real: Boolean) = SetupProblem(
            activity.getString(if (real) R.string.problem_module_inactive_real else R.string.problem_module_inactive, appLabel),
            listOfNotNull(
                activity.getString(R.string.spoof_activate) to { SpoofModule.activate(activity) },
                activity.getString(R.string.spoof_restart) to { SpoofModule.restartApp(activity) },
                useRealInstead(activity, real),
            ),
        )

        /** Only worth offering where the real Android Auto is there to be used. */
        private fun useRealInstead(activity: Activity, real: Boolean) =
            if (real || !AndroidAutoInstaller.isInstalled(activity)) null
            else useMode(activity, R.string.problem_use_real, CarRail.Settings.AaMode.REAL)

        /** Open car screens follow the setting by themselves. */
        private fun useMode(ctx: Context, label: Int, mode: CarRail.Settings.AaMode): Pair<String, () -> Unit> =
            ctx.getString(label) to { CarRail.Settings.setAaMode(ctx, mode) }
    }
}
