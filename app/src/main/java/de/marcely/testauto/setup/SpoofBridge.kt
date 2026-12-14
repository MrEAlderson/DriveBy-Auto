package de.marcely.testauto.setup

import android.content.Context
import android.content.ContextWrapper
import de.marcely.testauto.install.AndroidAutoInstaller
import de.marcely.testauto.ui.CarRail

/**
 * Bridges to the optional Vector/Xposed module ([de.marcely.aahook]). When that module is
 * injected into this process it sets a JVM property; we then present our media browser client
 * as Android Auto so allowlisted media apps (Spotify, YT Music, …) expose their full library.
 *
 * Without the module nothing changes: [active] is false and we connect under our own identity,
 * falling back to notification-access playback controls as before.
 */
object SpoofBridge {
    private const val FLAG_PROPERTY = "de.marcely.aahook.active"
    const val GEARHEAD = "com.google.android.projection.gearhead"

    /**
     * Whether we present ourselves as Android Auto. While the real one is missing the module has to
     * make it up, which it may only do for us if the user chose the spoof.
     */
    fun active(ctx: Context): Boolean = moduleLoaded() &&
        (CarRail.Settings.aaMode(ctx) == CarRail.Settings.AaMode.SPOOF || AndroidAutoInstaller.isInstalled(ctx))

    /** The module is injected into this process. */
    fun moduleLoaded(): Boolean = try {
        System.getProperty(FLAG_PROPERTY) == "1"
    } catch (_: Throwable) {
        false
    }

    /**
     * A context that reports Android Auto's package name. The platform MediaBrowser sends this
     * as the calling package; the module makes the OS vouch for it inside the media app.
     */
    fun gearheadContext(base: Context): Context = object : ContextWrapper(base) {
        override fun getPackageName(): String = GEARHEAD
    }
}
