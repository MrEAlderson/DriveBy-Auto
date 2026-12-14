package de.marcely.testauto.apps

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.ContextCompat
import de.marcely.testauto.install.ApkBuilder
import de.marcely.testauto.install.ApkSigner
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import de.marcely.testauto.CarLaunchActivity
import de.marcely.testauto.R
import de.marcely.testauto.install.ApkInstaller
import de.marcely.testauto.util.startSafely

/**
 * "Install as app": builds a real, separately installed launcher app for one car screen — its own
 * package (installed next to the original app, never replacing it), name and icon — from the
 * bundled `carstub.apk` template, signs it on the device and installs it with the system
 * installer. Opening it opens the car screen here ([CarLaunchActivity]).
 */
object CarAppPackages {
    private const val PREFIX = "de.marcely.testauto.car."
    private const val TEMPLATE_PACKAGE = "de.marcely.carstub"

    /** Stable, valid package name per car screen, e.g. `de.marcely.testauto.car.com_spotify_music`. */
    fun packageFor(app: MediaApp): String {
        val base = app.packageName.replace(Regex("[^A-Za-z0-9_.]"), "_").replace('.', '_')
        val suffix = when {
            app.isCarApp -> "_cal" + hash(app.serviceClass)
            app.messaging -> "_msg"
            else -> ""
        }
        return PREFIX + "a" + base + suffix
    }

    private fun hash(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).take(4).joinToString("") { "%02x".format(it) }

    /**
     * The package installed for [app], if there is one. A media app has the same one in both of
     * its forms: whichever it was installed in, it follows the setting.
     */
    private fun installedPackage(ctx: Context, app: MediaApp): String? {
        val own = packageFor(app)
        if (isInstalled(ctx, own)) return own
        val other = when {
            app.carAppCategory == MediaApp.CATEGORY_MEDIA -> app.copy(serviceClass = "", carAppCategory = null)
            !app.isCarApp && !app.messaging && !app.projection && !app.android ->
                MediaApp.templatedMediaService(ctx, app.packageName)
                    ?.let { app.copy(serviceClass = it, carAppCategory = MediaApp.CATEGORY_MEDIA) }
            else -> null
        }
        return other?.let(::packageFor)?.takeIf { isInstalled(ctx, it) }
    }

    fun isInstalled(ctx: Context, pkg: String): Boolean = try {
        ctx.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun isInstalled(ctx: Context, app: MediaApp): Boolean = installedPackage(ctx, app) != null

    fun install(activity: Activity, app: MediaApp) = installStub(activity, packageFor(app), app.label) { ctx ->
        build(ctx, packageFor(app), ctx.getString(R.string.shortcut_label, app.label), app.uri.toString(),
            Shortcuts.badgedIcon(ctx, app))
    }

    /** Builds an app with [apk] and installs it, or updates the one installed as [pkg]. */
    fun installStub(activity: Activity, pkg: String, name: String, apk: (Context) -> ByteArray) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            activity.startSafely(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            return
        }
        Toast.makeText(activity, activity.getString(R.string.installing_app, name), Toast.LENGTH_SHORT).show()
        buildAndCommit(activity.applicationContext, pkg, apk)
    }

    /** Apart from [installStub], so that the thread has no way to the screen. */
    private fun buildAndCommit(ctx: Context, pkg: String, apk: (Context) -> ByteArray) = Thread {
        val error = try {
            commit(ctx, pkg, apk(ctx))
            null
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
        if (error != null) ContextCompat.getMainExecutor(ctx).execute {
            Toast.makeText(ctx, ctx.getString(R.string.install_app_failed, error), Toast.LENGTH_LONG).show()
        }
    }.start()

    fun uninstall(activity: Activity, app: MediaApp) =
        uninstall(activity, installedPackage(activity, app) ?: packageFor(app))

    fun uninstall(activity: Activity, pkg: String) {
        activity.startSafely(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")))
    }

    /** The template with the given package name, label, launch target and icon, signed. */
    fun build(ctx: Context, pkg: String, label: String, target: String, picture: Bitmap?): ByteArray {
        val template = ctx.assets.open("carstub.apk").use { it.readBytes() }
        val icon = picture?.let { png(it) }
        val entries = ApkBuilder.readZip(template)
            .filter { (name, _) -> !name.startsWith("META-INF/") }
            .map { (name, data) ->
                when {
                    name == "AndroidManifest.xml" -> ApkBuilder.Entry(name, ApkBuilder.rewriteManifestStrings(data, mapOf(
                        TEMPLATE_PACKAGE to pkg,
                        "CARSTUB_LABEL" to label,
                        "CARSTUB_TARGET" to target,
                    )), store = false)
                    // The template's only image is its launcher icon.
                    name.startsWith("res/") && name.endsWith(".png") && icon != null -> ApkBuilder.Entry(name, icon, store = true)
                    name == "resources.arsc" -> ApkBuilder.Entry(name, data, store = true)
                    else -> ApkBuilder.Entry(name, data, store = false)
                }
            }
        return ApkSigner.sign(ApkBuilder.writeZip(entries))
    }

    private fun png(b: Bitmap) = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    private fun commit(ctx: Context, pkg: String, apk: ByteArray) {
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(pkg)
            // We installed these apps, so updating one (its new icon) needs no confirmation.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        ApkInstaller.commit(ctx, params) { session ->
            session.openWrite("base.apk", 0, apk.size.toLong()).use { out -> out.write(apk); session.fsync(out) }
        }
    }
}
