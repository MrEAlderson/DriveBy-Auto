package de.marcely.testauto

import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * Getting the official Android Auto app onto the phone — only needed for Google Maps, whose car
 * screen can't be hosted without Android Auto's own services. Everything else works without it.
 *
 * Accepts a plain APK or a split bundle (.apkm / .apks / .xapk / .zip), and installs it only if
 * every part really is Android Auto signed with one of Android Auto's certificates. Installs
 * through the system installer, or with root (`pm install`), which also replaces a conflicting
 * non-system copy and marks Play Store as the installer.
 */
object AndroidAutoInstaller {
    const val PACKAGE = "com.google.android.projection.gearhead"

    /**
     * SHA-256 digests of Android Auto's signing certificates: the original release key, the rotated
     * key (APK Signature Scheme v3 lineage, used from Android 13), and the other keys car apps'
     * host allow-lists accept for Android Auto.
     */
    private val AA_CERTS = setOf(
        "FDB00C43DBDE8B51CB312AA81D3B5FA17713ADB94B28F598D77F8EB89DACEEDF",
        "1CA8DCC0BED3CBD872D2CB791200C0292CA9975768A82D676B8B424FB65B5295",
        "70811A3EACFD2E83E18DA9BFEDE52DF16CE91F2E69A44D21F18AB66991130771",
        "1975B2F17177BC89A5DFF31F9E64A6CAE281A53DC1D1D59B1D147FE1C82AFA00",
    )

    private fun installed(ctx: Context): PackageInfo? = try {
        ctx.packageManager.getPackageInfo(PACKAGE, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** The full Android Auto app (not the system placeholder some images ship). */
    fun isInstalled(ctx: Context): Boolean = installed(ctx)?.let { !isStub(it) } ?: false

    /** Only Android Auto's system placeholder is present (possibly removed for this user). */
    fun isStubInstalled(ctx: Context): Boolean = try {
        isStub(ctx.packageManager.getPackageInfo(PACKAGE, PackageManager.MATCH_UNINSTALLED_PACKAGES)) && !isInstalled(ctx)
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun isStub(pi: PackageInfo) = pi.versionName?.contains("stub", ignoreCase = true) == true

    /** Opens Android Auto's store page in the Play Store or Aurora Store. */
    fun openStore(ctx: Context) {
        val market = Uri.parse("market://details?id=$PACKAGE")
        for (store in listOf("com.android.vending", "com.aurora.store", null)) {
            try {
                val i = Intent(Intent.ACTION_VIEW, market).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (store != null) i.setPackage(store)
                ctx.startActivity(i)
                return
            } catch (_: ActivityNotFoundException) {
            }
        }
        Toast.makeText(ctx, R.string.aa_no_store, Toast.LENGTH_LONG).show()
    }

    /** Any file: bundles like .apkm have no registered type, so the content is checked instead. */
    fun pickIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("*/*")

    /** What was found in the picked file. */
    private class Bundle(val parts: List<File>, val version: String, val cert: String)

    /**
     * Reads and verifies the picked file off the main thread, then asks the user to confirm,
     * showing which Android Auto version and certificate were found.
     */
    fun installWithConfirmation(activity: Activity, uri: Uri) {
        Toast.makeText(activity, R.string.aa_installing, Toast.LENGTH_SHORT).show()
        Thread {
            val result = try { inspect(activity, uri) } catch (e: Exception) { e.message ?: e.toString() }
            activity.runOnUiThread {
                if (result is String) {
                    AlertDialog.Builder(activity).setMessage(result).setPositiveButton(android.R.string.ok, null).show()
                    return@runOnUiThread
                }
                val b = result as Bundle
                AlertDialog.Builder(activity)
                    .setTitle(R.string.aa_confirm_title)
                    .setMessage(activity.getString(R.string.aa_confirm_body, b.version, b.parts.size, b.cert.take(16)))
                    .setPositiveButton(R.string.aa_install_normal) { _, _ -> Thread { report(activity, installSession(activity, b)) }.start() }
                    .setNeutralButton(R.string.aa_install_root) { _, _ -> Thread { report(activity, installRoot(b)) }.start() }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }.start()
    }

    private fun report(activity: Activity, error: String?) = activity.runOnUiThread {
        if (error != null) Toast.makeText(activity, activity.getString(R.string.aa_install_failed, error), Toast.LENGTH_LONG).show()
    }

    private fun inspect(ctx: Context, uri: Uri): Any {
        val dir = File(ctx.cacheDir, "aa-install").apply { deleteRecursively(); mkdirs() }
        val parts = try { extract(ctx, uri, dir) } catch (e: Exception) {
            android.util.Log.w("AAInstaller", "can't read bundle", e)
            return ctx.getString(R.string.aa_bad_file)
        }
        if (parts.isEmpty()) return ctx.getString(R.string.aa_bad_file)
        val pm = ctx.packageManager
        var version: String? = null
        var cert: String? = null
        // The base APK must be Android Auto, signed with one of Android Auto's certificates.
        val base = parts.firstOrNull { !it.name.startsWith("split_") } ?: return ctx.getString(R.string.aa_bad_file)
        @Suppress("DEPRECATION")
        val info = pm.getPackageArchiveInfo(base.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: return ctx.getString(R.string.aa_bad_file).also { android.util.Log.w("AAInstaller", "unparseable base ${base.name}") }
        val digests = certDigests(info)
        if (info.packageName != PACKAGE || digests.none { it in AA_CERTS }) {
            return ctx.getString(R.string.aa_not_aa, "${info.packageName} / ${digests.firstOrNull()?.take(16) ?: "unsigned"}")
        }
        version = info.versionName
        cert = digests.first { it in AA_CERTS }
        // Splits must belong to Android Auto too; the installer itself rejects any split that isn't
        // signed with the same key as the base.
        for (split in parts - base) {
            val pkg = try {
                java.util.zip.ZipFile(split).use { z ->
                    z.getInputStream(z.getEntry("AndroidManifest.xml")).use { de.marcely.testauto.apk.ApkBuilder.manifestStrings(it.readBytes()) }
                }
            } catch (_: Exception) { emptyList() }
            if (PACKAGE !in pkg) return ctx.getString(R.string.aa_not_aa, split.name)
        }
        return Bundle(parts, version ?: "?", cert ?: "")
    }

    @Suppress("DEPRECATION")
    private fun certDigests(info: PackageInfo): List<String> {
        val si = info.signingInfo
        val sigs = when {
            si == null -> info.signatures?.toList().orEmpty()
            si.hasMultipleSigners() -> si.apkContentsSigners.toList()
            else -> si.signingCertificateHistory.toList()
        }
        return sigs.map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02X".format(it) } }
    }

    private fun extract(ctx: Context, uri: Uri, dir: File): List<File> {
        val raw = File(dir, "picked")
        ctx.contentResolver.openInputStream(uri)?.use { input -> raw.outputStream().use { input.copyTo(it) } }
            ?: error("Can't read the file")
        // Random access via the central directory: bundles (e.g. APKMirror's .apkm) store their
        // APKs uncompressed with data descriptors, which the streaming zip reader can't handle.
        ZipFile(raw).use { zip ->
            // A plain APK has AndroidManifest.xml at its root; a bundle holds several .apk entries.
            if (zip.getEntry("AndroidManifest.xml") != null) return listOf(File(dir, "base.apk").also { raw.renameTo(it) })
            val abis = Build.SUPPORTED_ABIS.map { it.replace('-', '_') }.toSet()
            val knownAbis = setOf("arm64_v8a", "armeabi_v7a", "armeabi", "x86", "x86_64")
            val out = mutableListOf<File>()
            for (e in zip.entries()) {
                val name = e.name.substringAfterLast('/')
                if (e.isDirectory || !name.endsWith(".apk") || !name.matches(Regex("[A-Za-z0-9_.\\-]+"))) continue
                // Skip native-code splits for ABIs this device can't run.
                val abi = name.removePrefix("split_config.").removeSuffix(".apk")
                if (abi in knownAbis && abi !in abis) continue
                File(dir, name).also { f -> zip.getInputStream(e).use { i -> f.outputStream().use { i.copyTo(it) } }; out += f }
            }
            raw.delete()
            return out
        }
    }

    /** The system installer (asks the user to confirm). Returns an error, or null once started. */
    private fun installSession(activity: Activity, b: Bundle): String? {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            return null
        }
        val installer = activity.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(PACKAGE) }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            b.parts.forEach { apk ->
                session.openWrite(apk.name, 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; session.fsync(out) }
            }
            val pi = PendingIntent.getBroadcast(activity, id, Intent(activity, ResultReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            session.commit(pi.intentSender)
        }
        return null
    }

    /**
     * Root install with `pm`: no confirmation dialog, Play Store recorded as installer, downgrades
     * allowed. If a non-system copy with a different certificate blocks the update, it is removed
     * first. A differently signed *system* package can't be replaced this way.
     */
    private fun installRoot(b: Bundle): String? {
        var out = rootInstall(b)
        if (out.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") || out.contains("signatures do not match")) {
            su("pm uninstall $PACKAGE")
            out = rootInstall(b)
        }
        return if (out.contains("Success")) null else pmError(out)
    }

    /** The meaningful line of pm's output: the failure or exception message, not a stack frame. */
    private fun pmError(out: String): String {
        val lines = out.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return lines.firstOrNull { it.startsWith("Failure") || it.startsWith("Error") }
            ?: lines.firstOrNull { "Exception:" in it }?.substringAfter("Exception:")?.trim()
            ?: lines.lastOrNull { !it.startsWith("at ") }
            ?: "pm failed"
    }

    private fun rootInstall(b: Bundle): String {
        // --bypass-low-target-sdk-block only exists from Android 14; older pm rejects unknown options.
        val bypass = if (Build.VERSION.SDK_INT >= 34) " --bypass-low-target-sdk-block" else ""
        val created = su("pm install-create -r -d -i com.android.vending$bypass -S ${b.parts.sumOf { it.length() }}")
        val sid = Regex("\\[(\\d+)]").find(created)?.groupValues?.get(1)
            ?: return if (created.isBlank()) "root access denied" else created
        for (apk in b.parts) {
            val w = su("pm install-write -S ${apk.length()} $sid ${apk.name} ${apk.absolutePath}")
            if (!w.contains("Success")) { su("pm install-abandon $sid"); return w }
        }
        return su("pm install-commit $sid")
    }

    private fun su(cmd: String): String = try {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor(120, TimeUnit.SECONDS)
        text
    } catch (e: Exception) {
        e.toString()
    }

    /** Receives the installer's status: asks the user to confirm, then reports the outcome. */
    class ResultReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                    ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                PackageInstaller.STATUS_SUCCESS -> Toast.makeText(ctx, R.string.aa_install_done, Toast.LENGTH_LONG).show()
                else -> Toast.makeText(ctx, ctx.getString(R.string.aa_install_failed,
                    intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "?"), Toast.LENGTH_LONG).show()
            }
        }
    }
}
