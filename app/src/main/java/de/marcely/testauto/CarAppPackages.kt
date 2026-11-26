package de.marcely.testauto

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import de.marcely.testauto.apk.ApkBuilder
import de.marcely.testauto.apk.ApkSigner
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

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

    fun isInstalled(ctx: Context, app: MediaApp): Boolean = try {
        ctx.packageManager.getPackageInfo(packageFor(app), 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun install(activity: Activity, app: MediaApp) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            return
        }
        Toast.makeText(activity, activity.getString(R.string.installing_app, app.label), Toast.LENGTH_SHORT).show()
        Thread {
            val error = try {
                val apk = build(activity, app)
                commit(activity, packageFor(app), apk)
                null
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            if (error != null) activity.runOnUiThread {
                Toast.makeText(activity, activity.getString(R.string.install_app_failed, error), Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    fun uninstall(activity: Activity, app: MediaApp) {
        activity.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${packageFor(app)}")))
    }

    /** The template with this app's package name, label, launch target and badged icon, signed. */
    private fun build(ctx: Context, app: MediaApp): ByteArray {
        val template = ctx.assets.open("carstub.apk").use { it.readBytes() }
        val target = app.uri.toString()
        val label = ctx.getString(R.string.shortcut_label, app.label)
        val icon = Shortcuts.badgedIcon(ctx, app)?.let { png(it) }
        val entries = ApkBuilder.readZip(template)
            .filter { (name, _) -> !name.startsWith("META-INF/") }
            .map { (name, data) ->
                when {
                    name == "AndroidManifest.xml" -> ApkBuilder.Entry(name, ApkBuilder.rewriteManifestStrings(data, mapOf(
                        TEMPLATE_PACKAGE to packageFor(app),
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

    private fun commit(activity: Activity, pkg: String, apk: ByteArray) {
        val installer = activity.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(pkg) }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.size.toLong()).use { out -> out.write(apk); session.fsync(out) }
            val pi = PendingIntent.getBroadcast(activity, id, Intent(activity, AndroidAutoInstaller.ResultReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            session.commit(pi.intentSender)
        }
    }
}
