package de.marcely.testauto.carapp

import java.util.concurrent.TimeUnit

/**
 * Unlocks an app for the car host via root: enables its car service and adds it to the AA Spoof
 * module's scope through the Vector (LSPosed) CLI. Magisk asks the user to allow root the first
 * time. An app that was newly scoped is restarted so the module is injected into it.
 * Blocking: call off the main thread.
 */
object ModuleScope {
    private const val MODULE = "de.marcely.aahook"
    private const val CLI = "/data/adb/lspd/cli"
    private const val EXIT_ALREADY = 10

    enum class Result { ALREADY, CHANGED, FAILED }

    /** Packages already ensured in this process, so each app costs at most one root call. */
    private val ensured = HashSet<String>()

    /**
     * Makes sure [pkg] is in the module scope (and [disabledService], a car service the caller
     * found disabled, gets enabled), without touching it if nothing is missing. Only a changed app
     * is force-stopped, so a running app the module is already injected into keeps playing.
     */
    fun ensure(pkg: String, disabledService: String? = null): Result {
        val service = disabledService
        synchronized(ensured) { if (pkg in ensured && service == null) return Result.ALREADY }
        checkNames(pkg, service)
        val script = "[ -x $CLI ] || exit 1; need=${if (service != null) 1 else 0}; " +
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
        return result
    }

    /**
     * Prepares [pkg] for our car host unconditionally: switches its car service on (apps keep it
     * disabled until Android Auto is installed), adds it to the module scope, and restarts it.
     */
    fun prepare(pkg: String, service: String?): Boolean {
        checkNames(pkg, service)
        val enable = service?.let { "pm enable '$pkg/$it' >/dev/null; " } ?: ""
        val scope = "[ -x $CLI ] && $CLI scope add $MODULE $pkg/0 >/dev/null; "
        val ok = run("$enable$scope am force-stop $pkg") == 0
        if (ok) synchronized(ensured) { ensured += pkg }
        return ok
    }

    private fun checkNames(pkg: String, service: String?) {
        val safe = Regex("[A-Za-z0-9_.$]+")
        require(pkg.matches(safe) && (service == null || service.matches(safe))) { "bad component name" }
    }

    /** Runs [cmd] as root and returns its exit code, or -1 if root is unavailable. */
    private fun run(cmd: String): Int = try {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        p.inputStream.bufferedReader().readText()
        if (p.waitFor(30, TimeUnit.SECONDS)) p.exitValue() else { p.destroy(); -1 }
    } catch (_: Exception) {
        -1
    }
}
