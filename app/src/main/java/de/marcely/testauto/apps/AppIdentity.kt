package de.marcely.testauto.apps

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable

/**
 * An app's name and icon as the launcher shows them. Apps that let the user change either (YT
 * Morphe, for one) do it by enabling another launcher `activity-alias`, so the launcher entry
 * decides; the `<application>` values never change and are only the fallback.
 */
object AppIdentity {
    private fun query() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    /**
     * The launcher entry in use: one the app switched on itself (`enabled` is the manifest's value)
     * before its default, which some apps leave on as well.
     */
    private fun entry(ctx: Context, pkg: String): ActivityInfo? =
        choose(ctx.packageManager.queryIntentActivities(query().setPackage(pkg), 0).map { it.activityInfo })

    private fun choose(entries: List<ActivityInfo>) = entries.firstOrNull { !it.enabled } ?: entries.firstOrNull()

    /** [label] for many apps with a single launcher query. */
    class Labels(ctx: Context) {
        private val pm = ctx.packageManager
        private val entries = pm.queryIntentActivities(query(), 0).map { it.activityInfo }
            .groupBy { it.packageName }.mapValues { choose(it.value) }

        operator fun get(pkg: String): String = label(pm, pkg, entries[pkg]) ?: pkg
    }

    /** The app's name, or null if it isn't installed. */
    fun label(ctx: Context, pkg: String): String? = label(ctx.packageManager, pkg, entry(ctx, pkg))

    private fun label(pm: PackageManager, pkg: String, entry: ActivityInfo?): String? =
        entry?.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: appLabel(pm, pkg)

    /** The name the app declares for itself, whatever the user changed it to. */
    fun appLabel(pm: PackageManager, pkg: String): String? = try {
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** Changes whenever the app switches to another icon. */
    fun iconKey(ctx: Context, pkg: String): String = entry(ctx, pkg)?.let { "$pkg/${it.name}/${it.iconResource}" } ?: pkg

    fun icon(ctx: Context, pkg: String): Drawable? = try {
        val pm = ctx.packageManager
        entry(ctx, pkg)?.loadIcon(pm) ?: pm.getApplicationIcon(pkg)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** True if the launcher shows another icon than the one the app declares for itself. */
    fun hasCustomIcon(ctx: Context, pkg: String): Boolean =
        entry(ctx, pkg)?.let { it.iconResource != it.applicationInfo.icon } ?: false
}
