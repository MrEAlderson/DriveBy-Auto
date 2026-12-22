package de.marcely.testauto.assistant

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import de.marcely.testauto.apps.AppIdentity
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.util.RootShell
import de.marcely.testauto.headunit.HeadUnits
import de.marcely.testauto.headunit.PhoneBook

/**
 * The copies of the Google app the assistant can run in: Google's own and patched ones, which
 * Morphe and the like name after it with a suffix (`com.google.android.googlequicksearchbox.morphe`).
 * Only a copy that still has Android Auto's assistant counts.
 */
object GoogleApps {
    const val STOCK = "com.google.android.googlequicksearchbox"
    /** Android Auto's way into the assistant, which every usable copy has. */
    const val CAR_ASSISTANT_SERVICE =
        "com.google.android.libraries.assistant.auto.jumpboost.gearhead.grpc.endpoint.CarAssistantService"

    fun isGoogleApp(pkg: String?) = pkg == STOCK || pkg?.startsWith("$STOCK.") == true

    /** The usable copies, Google's own first. */
    fun installed(ctx: Context): List<String> {
        val pm = ctx.packageManager
        return pm.getInstalledApplications(0).map { it.packageName }.filter { isGoogleApp(it) && usable(pm, it) }
            .sortedWith(compareBy<String> { it != STOCK }.thenBy { it })
    }

    private fun usable(pm: PackageManager, pkg: String) = try {
        pm.getServiceInfo(ComponentName(pkg, CAR_ASSISTANT_SERVICE), PackageManager.MATCH_DISABLED_COMPONENTS)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    /**
     * The patched GmsCore (microG) copies: the ones with their own GServices provider, not the
     * stock Google services. The module must be in them, so that they take [pkg] for Google.
     * Blocking.
     */
    fun microg(ctx: Context): List<String> = try {
        ctx.packageManager.getInstalledPackages(PackageManager.GET_PROVIDERS).filter { pi ->
            pi.providers?.any { p ->
                p.authority?.split(';')?.any { it.endsWith(".gsf.gservices") && it != "com.google.android.gsf.gservices" } == true
            } == true
        }.map { it.packageName }
    } catch (e: Exception) {
        emptyList()
    }

    /** The one to use: as chosen, else [automatic]. */
    fun chosen(ctx: Context): String {
        // Asked on every call the Google app makes: looked up again only now and then.
        val now = SystemClock.elapsedRealtime()
        cached?.let { (at, pkg) -> if (now - at < CACHE_MS) return pkg }
        val found = installed(ctx)
        val pkg = CarRail.Settings.googleApp(ctx)?.takeIf { it in found } ?: automatic(ctx, found)
        cached = now to pkg
        return pkg
    }

    @Volatile private var cached: Pair<Long, String>? = null
    private const val CACHE_MS = 3000L

    /** After the choice changed. */
    fun forget() { cached = null }

    /**
     * Without a choice: the copy patched like the phone's assistant (Gemini by Morphe goes with
     * the Google app by Morphe), else Google's own, else any.
     */
    fun automatic(ctx: Context, found: List<String> = installed(ctx)): String {
        val assistant = listOf("voice_interaction_service", "assistant")
            .mapNotNull { Settings.Secure.getString(ctx.contentResolver, it) }
            .mapNotNull { ComponentName.unflattenFromString(it)?.packageName }
        val suffixes = assistant.mapNotNull { pkg -> pkg.substringAfterLast('.').takeIf { it in SUFFIXES } }
        suffixes.firstNotNullOfOrNull { suffix -> "$STOCK.$suffix".takeIf { it in found } }?.let { return it }
        return found.firstOrNull() ?: STOCK
    }

    /**
     * Gives [pkg] what the assistant needs in the car and could only ask for on the phone's screen:
     * the microphone it hears through, calling, the contacts it calls and writes to by name, and
     * where the car is (the weather, places nearby).
     * A newly installed or patched copy has none of them yet. Needs root; without it the user
     * allows them in the app's settings. Blocking.
     */
    fun prepare(ctx: Context, pkg: String): List<String> {
        if (!isGoogleApp(pkg)) return emptyList()
        // On a head unit, a message would leave from its own SIM, not the phone's: not there,
        // unless messages go through the connected phone (the module catches them on the way).
        val viaPhone = de.marcely.testauto.assistant.actions.PhoneActions.target(ctx) ==
            de.marcely.testauto.assistant.actions.PhoneActions.Target.PHONE
        val onHeadUnit = HeadUnits.active(ctx) != null
        val needed = if (onHeadUnit && !viaPhone) NEEDED else NEEDED + SEND_SMS
        grant(ctx, pkg, needed)
        // There the last calls are those of the connected phone (PhoneBook). Android may keep this one
        // to itself: not together with the others, which it would hold up.
        if (onHeadUnit) grant(ctx, pkg, listOf(Manifest.permission.READ_CALL_LOG))
        // The calls the assistant places are started by this app ([CarIntents]).
        grant(ctx, ctx.packageName, listOf(Manifest.permission.CALL_PHONE))
        // The contacts and last calls it looks up come from the head unit, through this app too.
        PhoneBook.permissions(ctx).forEach { grant(ctx, ctx.packageName, listOf(it)) }
        PhoneBook.update(ctx)
        // What is still missing now (no root, or taken away): the caller tells the user.
        return needed.filter { ctx.packageManager.checkPermission(it, pkg) != PackageManager.PERMISSION_GRANTED }
            .map { NAMES[it] ?: it.substringAfterLast('.') }.distinct()
    }

    private val NAMES = mapOf(
        "android.permission.RECORD_AUDIO" to "microphone",
        "android.permission.CALL_PHONE" to "phone",
        "android.permission.READ_PHONE_STATE" to "phone",
        "android.permission.READ_CONTACTS" to "contacts",
        "android.permission.ACCESS_COARSE_LOCATION" to "location",
        "android.permission.ACCESS_FINE_LOCATION" to "location",
        "android.permission.SEND_SMS" to "SMS",
    )

    /** With root: each once, so that one the user takes away again stays away. */
    private fun grant(ctx: Context, pkg: String, needed: List<String>) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // A reinstalled app has none of its permissions any more: what was given before counts
        // for that install only.
        val install = try { ctx.packageManager.getPackageInfo(pkg, 0).firstInstallTime } catch (_: Exception) { 0L }
        val missing = needed.filter {
            ctx.packageManager.checkPermission(it, pkg) != PackageManager.PERMISSION_GRANTED && !prefs.getBoolean("$pkg/$install/$it", false)
        }
        if (missing.isEmpty()) return
        try {
            // Remembered once given: without root it is tried again next time.
            if (RootShell.run(missing.joinToString(" && ") { "pm grant $pkg $it" }, 8).code == 0) {
                val edit = prefs.edit()
                missing.forEach { edit.putBoolean("$pkg/$install/$it", true) }
                edit.apply()
            }
        } catch (e: Exception) {
            Log.i("GoogleApps", "no root to give $pkg $missing", e)
        }
    }

    /**
     * Whether to ask the user to let this app call: once, where root has not granted it and this
     * device places the calls itself.
     */
    fun askToCall(ctx: Context): Boolean {
        if (ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) return false
        if (!ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) || HeadUnits.active(ctx) != null) return false
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_ASKED_TO_CALL, false)) return false
        prefs.edit().putBoolean(KEY_ASKED_TO_CALL, true).apply()
        return true
    }

    private const val KEY_ASKED_TO_CALL = "asked_to_call"
    private const val PREFS = "assistant_grants"
    private const val SEND_SMS = "android.permission.SEND_SMS"
    private val NEEDED = listOf(
        "android.permission.RECORD_AUDIO",
        "android.permission.CALL_PHONE",
        "android.permission.READ_CONTACTS",
        "android.permission.READ_PHONE_STATE",
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.ACCESS_FINE_LOCATION",
    )

    /** "Google" or "Google (Morphe)". */
    fun label(ctx: Context, pkg: String): String {
        val name = AppIdentity.label(ctx, pkg) ?: "Google"
        val suffix = pkg.removePrefix(STOCK).trimStart('.')
        // A patched copy may say so in its name already ("Google (Morphe)").
        if (suffix.isEmpty() || name.contains(suffix, ignoreCase = true)) return name
        return "$name (${suffix.replaceFirstChar { it.uppercase() }})"
    }

    /** What patchers add to the names of the apps they patch. */
    private val SUFFIXES = setOf("morphe", "revanced")
}
