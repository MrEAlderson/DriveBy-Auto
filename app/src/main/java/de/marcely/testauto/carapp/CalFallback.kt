package de.marcely.testauto.carapp

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.setup.SpoofModule

/**
 * Media apps whose own templated car screen failed to start here (e.g. YouTube Music builds that
 * declare a car service they don't ship, or an app our host module can't reach). Remembered per
 * app version, so an update gets another try; until then they open in the classic media view.
 */
object CalFallback {
    private const val PREFS = "cal_fallback"

    // No "pkg/class" key looks like this (those hold a slash).
    private const val KEY_MODULE_STAMP = "module_stamp"

    /**
     * A failure may have been the module's (not the app's): once it is updated or reinstalled,
     * everything marked broken gets another try.
     */
    private fun resetOnModuleUpdate(ctx: Context) {
        val stamp = try {
            ctx.packageManager.getPackageInfo(SpoofModule.PACKAGE, 0).lastUpdateTime
        } catch (_: Exception) {
            return
        }
        val p = prefs(ctx)
        if (p.getLong(KEY_MODULE_STAMP, -1) == stamp) return
        p.edit().clear().putLong(KEY_MODULE_STAMP, stamp).apply()
    }

    fun isBroken(ctx: Context, app: MediaApp): Boolean {
        resetOnModuleUpdate(ctx)
        val version = version(ctx, app.packageName) ?: return false
        return prefs(ctx).getLong(key(app), -1) == version
    }

    fun markBroken(ctx: Context, app: MediaApp) {
        resetOnModuleUpdate(ctx)
        val version = version(ctx, app.packageName) ?: return
        prefs(ctx).edit().putLong(key(app), version).apply()
    }

    private fun key(app: MediaApp) = "${app.packageName}/${app.serviceClass}"

    private fun version(ctx: Context, pkg: String): Long? = try {
        PackageInfoCompat.getLongVersionCode(ctx.packageManager.getPackageInfo(pkg, 0))
    } catch (_: Exception) {
        null
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
