package de.marcely.testauto.voice

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.util.Log
import android.widget.Toast
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.R
import de.marcely.testauto.setup.SpoofModule
import de.marcely.testauto.carapp.ModuleScope

/**
 * The voice assistants on this phone, whose commands can go to car screens: every app that
 * registers as one, and those the user adds.
 */
object Assistants {
    private const val SERVICE = "android.service.voice.VoiceInteractionService"
    /** Known ones, in case a version of theirs doesn't register. */
    private val KNOWN = listOf(
        "org.stypox.dicio", "org.stypox.dicio.master", "com.google.android.googlequicksearchbox",
        "com.google.android.apps.googleassistant",
    )

    fun packages(ctx: Context): Set<String> = usable(ctx, registered(ctx) + CarRail.Settings.addedAssistants(ctx))

    /** Those found without the user's help. */
    fun detected(ctx: Context): Set<String> = usable(ctx, registered(ctx))

    private fun registered(ctx: Context): Set<String> {
        val pm = ctx.packageManager
        val found = LinkedHashSet<String>()
        pm.queryIntentServices(Intent(SERVICE), PackageManager.MATCH_DISABLED_COMPONENTS)
            .forEach { found += it.serviceInfo.packageName }
        for (action in listOf(Intent.ACTION_ASSIST, Intent.ACTION_VOICE_COMMAND)) {
            pm.queryIntentActivities(Intent(action), 0).forEach { found += it.activityInfo.packageName }
        }
        found += KNOWN
        return found
    }

    /** Of [found], those installed that the module may go into. */
    private fun usable(ctx: Context, found: Set<String>): Set<String> {
        val pm = ctx.packageManager
        return found.filterTo(LinkedHashSet()) { pkg ->
            pkg != ctx.packageName && try {
                // Nothing of the system's own plumbing, which the module must stay out of.
                pm.getApplicationInfo(pkg, 0).uid % 100_000 >= Process.FIRST_APPLICATION_UID
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
    }

    /**
     * Puts the module into the assistants, where it has to be to see what they open. Needs root.
     * Does nothing while the setting is off. [report] says it if that fails.
     */
    fun prepare(context: Context, report: Boolean) {
        val ctx = context.applicationContext
        if (!CarRail.Settings.voiceCommandsToCar(ctx)) return
        Thread {
            val ok = try {
                SpoofModule.state(ctx) != SpoofModule.State.NOT_INSTALLED && ModuleScope.addAssistants(packages(ctx))
            } catch (e: Exception) {
                Log.w("Assistants", "can't prepare the assistants", e)
                false
            }
            if (!ok && report) android.os.Handler(android.os.Looper.getMainLooper()).post {
                Toast.makeText(ctx, R.string.voice_commands_setup_failed, Toast.LENGTH_LONG).show()
            }
        }.start()
    }
}
