package de.marcely.testauto.setup

import android.content.Context
import de.marcely.testauto.ui.ArtLoader
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.util.RootShell

/**
 * Tells the Xposed module (which runs inside the patched apps, not in this one) which patches the
 * user turned off. It reads [KEY] from the global system settings, where every process can; only
 * root can write it. A patch not named there is on.
 */
object AppPatches {
    /** Must be the same name as in the module's `Patches`. */
    private const val KEY = "testauto_disabled_patches"

    /** Writes the current choices. Asynchronous; harmless without root, where nothing is patched anyway. */
    fun publish(ctx: Context) {
        val app = ctx.applicationContext
        val off = CarRail.Settings.Patch.entries
            .filter { it.inModule && !CarRail.Settings.patchEnabled(app, it) }
            .joinToString(",") { it.key }
        ArtLoader.background {
            try {
                // An empty list is removed: the value of a key that is not there is unambiguous.
                RootShell.run(if (off.isEmpty()) "settings delete global $KEY" else "settings put global $KEY $off", 10)
            } catch (_: Exception) {
                // No root.
            }
        }
    }
}
