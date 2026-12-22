package de.marcely.testauto.carapp

import de.marcely.testauto.util.RootShell
import de.marcely.testauto.setup.SpoofModule
import de.marcely.testauto.projection.CarProjection

/**
 * Unlocks an app for the car host via root: enables its car service and adds it to the AA Spoof
 * module's scope through the Vector (LSPosed) CLI. Magisk asks the user to allow root the first
 * time. An app that was newly scoped is restarted so the module is injected into it.
 * Blocking: call off the main thread.
 */
object ModuleScope {
    private const val MODULE = SpoofModule.PACKAGE
    private const val CLI = "/data/adb/lspd/cli"
    /** Prints the packages of the installed copies of Maps, as [CarProjection.mapsPackages] finds. */
    private const val LIST_MAPS = "cmd package query-services --brief -a android.intent.action.MAIN " +
        "-c ${CarProjection.CATEGORY_PROJECTION} | " +
        "sed -n 's|^ *\\([A-Za-z0-9_.]*\\)/${CarProjection.MAPS_SERVICE}\$|\\1|p'"
    private const val FYT_MEDIA = "com.syu.music"
    /** The Bluetooth phone of FYT head units, which runs all the time. */
    const val FYT_PHONE = "com.syu.bt"
    private const val EXIT_ALREADY = 10

    enum class Result { ALREADY, CHANGED, FAILED }

    /** Packages already ensured in this process, so each app costs at most one root call. */
    private val ensured = HashSet<String>()

    /** How long root is left alone after it was slow to fail, and what counts as slow. */
    private const val LEAVE_ROOT_MS = 60_000L
    private const val SLOW_MS = 10_000L
    /** Until when (elapsedRealtime) [ensure] doesn't ask root: it hangs, and every screen would wait for it in turn. */
    @Volatile private var rootStuckUntil = 0L

    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    /**
     * Takes over what [de.marcely.testauto.setup.SystemCheck] found in the module's scope: [listing]
     * has a line per app, its package and user. Not synchronized with [ensure], which may be
     * waiting for root.
     */
    fun noteScoped(listing: String) {
        val found = listing.lineSequence().map { it.trim().split(Regex("\\s+")) }
            .filter { it.size == 2 && '.' in it[0] && it[1].toIntOrNull() != null }
            .map { it[0] }.toList()
        synchronized(ensured) { ensured += found }
        // Root has answered.
        rootStuckUntil = 0
    }

    /**
     * What every screen does before it talks to [pkg]: where the module stands in for Android
     * Auto, the app must be in its scope, or it knows this app by its real name. Some apps then
     * still show their screens but ignore playback commands, which only Android Auto may give.
     * [then] runs on the main thread, at once where the module plays no part.
     */
    fun ensureThen(context: android.content.Context, pkg: String, then: () -> Unit) {
        if (!de.marcely.testauto.setup.SpoofBridge.active(context)) {
            then()
            return
        }
        val app = context.applicationContext
        Thread {
            // The screen waits for this: it goes on whatever happens here.
            try {
                // The Google app also needs the patched GmsCore it talks to to take it for Google.
                val packages = listOf(pkg) +
                    if (de.marcely.testauto.assistant.GoogleApps.isGoogleApp(pkg)) de.marcely.testauto.assistant.GoogleApps.microg(app) else emptyList()
                packages.forEach { ensureKnown(app, it) }
            } catch (e: Exception) {
                android.util.Log.w("ModuleScope", "can't ensure $pkg", e)
            }
            main.post { then() }
        }.start()
    }

    /**
     * [ensure] for one app. A reinstalled app gets a new uid, and the framework then no longer
     * injects the module into it although it is still listed in the scope: it is put into the
     * scope anew.
     */
    private fun ensureKnown(context: android.content.Context, pkg: String) {
        val uid = try { context.packageManager.getApplicationInfo(pkg, 0).uid } catch (_: Exception) { null }
        val known = context.getSharedPreferences("module_scope_uids", android.content.Context.MODE_PRIVATE)
        val before = known.getInt(pkg, -1)
        val result = ensure(pkg, rescope = uid != null && before != -1 && before != uid)
        if (uid != null && result != Result.FAILED) known.edit().putInt(pkg, uid).apply()
    }

    /**
     * Makes sure [pkg] is in the module scope (and [disabledService], a car service the caller
     * found disabled, gets enabled), without touching it if nothing is missing. Only a changed app
     * is force-stopped, so a running app the module is already injected into keeps playing.
     */
    @Synchronized // One at a time: two screens must not stop the same app over each other.
    fun ensure(pkg: String, disabledService: String? = null, rescope: Boolean = false): Result {
        val service = disabledService
        synchronized(ensured) { if (pkg in ensured && service == null && !rescope) return Result.ALREADY }
        checkNames(pkg, service)
        val began = android.os.SystemClock.elapsedRealtime()
        if (began < rootStuckUntil) return Result.FAILED
        val script = "[ -x $CLI ] || exit 1; need=${if (service != null || rescope) 1 else 0}; " +
            // Listed but stale (see [ensureThen]): taken out first, so that adding it counts.
            (if (rescope) "$CLI scope rm $MODULE $pkg/0 >/dev/null 2>&1; " else "") +
            "$CLI scope ls $MODULE | awk -v p='$pkg' '\$1==p{f=1} END{exit !f}' || need=1; " +
            "[ \$need = 0 ] && exit $EXIT_ALREADY; " +
            (service?.let { "pm enable '$pkg/$it' >/dev/null; " } ?: "") +
            // `scope add` may complain when the app is already scoped; verify the outcome instead.
            "$CLI scope add $MODULE $pkg/0 >/dev/null 2>&1; " +
            "$CLI scope ls $MODULE | awk -v p='$pkg' '\$1==p{f=1} END{exit !f}' || exit 1; " +
            "am force-stop '$pkg'"
        val result = when (run(script)) {
            0 -> Result.CHANGED
            EXIT_ALREADY -> Result.ALREADY
            else -> Result.FAILED
        }
        if (result != Result.FAILED) synchronized(ensured) { ensured += pkg }
        else android.os.SystemClock.elapsedRealtime().let { now ->
            if (now - began >= SLOW_MS) rootStuckUntil = now + LEAVE_ROOT_MS
        }
        return result
    }

    /** Assistants ensured in this process. */
    private val assistants = HashSet<String>()

    /**
     * Adds the voice assistants to the module scope. One that was newly added is only killed,
     * not force-stopped, which would take away its place as the phone's assistant; it comes
     * back with the module in it.
     */
    @Synchronized
    fun addAssistants(packages: Set<String>): Boolean {
        val missing = packages.filter { it !in assistants }
        if (missing.isEmpty()) return true
        missing.forEach { checkNames(it, null) }
        val listed = "$CLI scope ls $MODULE | awk -v p=\$p '\$1==p{f=1} END{exit !f}'"
        val script = "[ -x $CLI ] || exit 1; failed=0; for p in ${missing.joinToString(" ")}; do " +
            "$listed && continue; $CLI scope add $MODULE \$p/0 >/dev/null 2>&1; " +
            "$listed || { failed=1; continue; }; ${kill("\$p")}; done; exit \$failed"
        val ok = run(script) == 0
        if (ok) assistants += missing
        return ok
    }

    /** The module build (by its time of installation) the head unit's phone is known to run with. */
    private var phoneReadyFor = 0L

    /**
     * Has the head unit's Bluetooth phone run with the installed module: adds it to the scope, and
     * restarts it if it wasn't there or has been running since before the module was installed.
     * [activate] does that too, but only where this app installs the module. As the phone runs
     * from boot on, it would otherwise go without until the next one. [then] runs on the main
     * thread, whatever happens.
     */
    fun ensurePhoneThen(context: android.content.Context, then: () -> Unit) {
        val app = context.applicationContext
        Thread {
            try {
                ensurePhone(app)
            } catch (e: Exception) {
                android.util.Log.w("ModuleScope", "can't ensure the head unit's phone", e)
            }
            main.post { then() }
        }.start()
    }

    @Synchronized
    private fun ensurePhone(context: android.content.Context) {
        val installed = try {
            context.packageManager.getPackageInfo(MODULE, 0).lastUpdateTime
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            return
        }
        if (installed == phoneReadyFor) return
        // As the kernel counts a process' start: in hundredths of a second since boot.
        val since = (android.os.SystemClock.elapsedRealtime() - (System.currentTimeMillis() - installed)) / 10
        val listed = "$CLI scope ls $MODULE | awk -v p='$FYT_PHONE' '\$1==p{f=1} END{exit !f}'"
        val script = "[ -x $CLI ] || exit 1; new=0; " +
            "$listed || { $CLI scope add $MODULE $FYT_PHONE/0 >/dev/null 2>&1; $listed || exit 1; new=1; }; " +
            "for i in \$(ps -A -o PID,NAME | awk -v p=$FYT_PHONE '\$2==p || index(\$2, p\":\")==1 {print \$1}'); do " +
            "start=\$(sed 's/.*) //' /proc/\$i/stat | cut -d' ' -f20); " +
            "[ \$new = 1 ] || [ \"\$start\" -lt $since ] || continue; " +
            // Only once it is gone does a launch start it anew. Android does so by itself too.
            "kill \$i; for n in 1 2 3 4 5 6 7 8 9 10; do [ -d /proc/\$i ] || break; sleep 0.2; done; " +
            "[ -d /proc/\$i ] && exit 1; done; exit 0"
        if (run(script) == 0) phoneReadyFor = installed
        else android.util.Log.w("ModuleScope", "the head unit's phone runs without the module")
    }

    /** The shell commands that kill the processes of the package in [variable]. */
    private fun kill(variable: String) = "for i in \$(ps -A -o PID,NAME | awk -v p=$variable " +
        "'\$2==p || index(\$2, p\":\")==1 {print \$1}'); do kill \$i; done"

    /**
     * Prepares [pkg] for our car host unconditionally: switches its car service on (apps keep it
     * disabled until Android Auto is installed), adds it to the module scope, and restarts it.
     */
    @Synchronized
    fun prepare(pkg: String, service: String?): Boolean {
        checkNames(pkg, service)
        val enable = service?.let { "pm enable '$pkg/$it' >/dev/null; " } ?: ""
        val scope = "[ -x $CLI ] && $CLI scope add $MODULE $pkg/0 >/dev/null; "
        val ok = run("$enable$scope am force-stop $pkg") == 0
        if (ok) synchronized(ensured) { ensured += pkg }
        return ok
    }

    /**
     * Enables the (just installed) module for [ownPackage] and Maps, and stops the apps in its scope
     * so they load its current build the next time they start. [ownPackage] itself isn't stopped.
     */
    @Synchronized
    fun activate(ownPackage: String, voiceAssistants: Set<String>): Boolean {
        checkNames(ownPackage, null)
        voiceAssistants.forEach { checkNames(it, null) }
        val inScope = "$CLI scope ls $MODULE | awk -v p='$ownPackage' '\$1==p{f=1} END{exit !f}'"
        val script = "[ -x $CLI ] || exit 1; " +
            // The framework only learns about a new package with some delay.
            "for i in 1 2 3 4 5 6; do $CLI modules enable $MODULE >/dev/null 2>&1; " +
            "$CLI scope add $MODULE $ownPackage/0 >/dev/null 2>&1; " +
            "$inScope && break; sleep 1; done; " +
            "$inScope || exit 1; " +
            "for p in \$($LIST_MAPS); do $CLI scope add $MODULE \$p/0 >/dev/null 2>&1; done; " +
            // On FYT head units the module also enlarges their media app's screens in our pane.
            "pm path $FYT_MEDIA >/dev/null 2>&1 && $CLI scope add $MODULE $FYT_MEDIA/0 >/dev/null 2>&1; " +
            // And fits their Bluetooth phone to it.
            "pm path $FYT_PHONE >/dev/null 2>&1 && $CLI scope add $MODULE $FYT_PHONE/0 >/dev/null 2>&1; " +
            // Only real app packages (with a dot): the scope may also hold "system" or "android".
            "for p in \$($CLI scope ls $MODULE | awk '\$1 ~ /^[A-Za-z0-9_]+[.][A-Za-z0-9_.]+\$/{print \$1}'); do " +
            "[ \$p = $ownPackage ] && continue; " +
            // Force-stopped, an assistant would lose its place as the phone's ([addAssistants]).
            // Nor would the head unit's phone hear of calls: it runs all the time, and starts again itself.
            "case ' ${(voiceAssistants + FYT_PHONE).joinToString(" ")} ' in *\" \$p \"*) ${kill("\$p")};; " +
            "*) am force-stop \$p;; esac; done; exit 0"
        return run(script) == 0
    }

    private fun checkNames(pkg: String, service: String?) {
        val safe = Regex("[A-Za-z0-9_.$]+")
        require(pkg.matches(safe) && (service == null || service.matches(safe))) { "bad component name" }
    }

    /** Runs [cmd] as root and returns its exit code, or -1 if root is unavailable. */
    private fun run(cmd: String): Int = try {
        RootShell.run(cmd, 30).code
    } catch (_: Exception) {
        -1
    }
}
