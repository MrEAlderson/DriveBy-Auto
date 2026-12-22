package de.marcely.testauto.setup

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import de.marcely.testauto.carapp.ModuleScope
import java.io.IOException
import de.marcely.testauto.R
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.util.RootShell

/**
 * What no car screen works without: root, the Vector framework, and the AA Spoof module enabled
 * in it with this app in its scope. Until all of that is there, car screens stay closed behind
 * [SetupGateActivity] (which lets them open ahead of the first check where the module is loaded
 * already); only with the real Android Auto chosen may the module be left out. Only looks, never
 * changes anything.
 */
object SystemCheck {
    private const val CLI = "/data/adb/lspd/cli"

    // The script's own exit codes; any other means that su didn't run it.
    private const val NOT_ROOT = 40
    private const val NO_CLI = 41
    private const val NOT_ENABLED = 42
    private const val NOT_IN_SCOPE = 43

    /** This soon after the device has started, root and Vector may just not be ready yet. */
    private const val BOOTING_MS = 3 * 60_000L
    /** The waits between further tries during that time. */
    private val BOOT_RETRY_MS = longArrayOf(2_000, 5_000, 10_000)

    enum class State(val title: Int, val body: Int) {
        OK(0, 0),
        NO_ROOT(R.string.gate_no_root_title, R.string.gate_no_root),
        ROOT_DENIED(R.string.gate_denied_title, R.string.gate_denied),
        NO_VECTOR(R.string.gate_no_vector_title, R.string.gate_no_vector),
        MODULE_MISSING(R.string.gate_module_missing_title, R.string.gate_module_missing),
        MODULE_DISABLED(R.string.gate_disabled_title, R.string.gate_disabled),
        NOT_IN_SCOPE(R.string.gate_scope_title, R.string.gate_scope),
        NOT_LOADED(R.string.gate_not_loaded_title, R.string.gate_not_loaded),
    }

    /** What the latest check found, or null before the first one. */
    @Volatile var last: State? = null
        private set

    /** The checks asked for so far, and which of them [last] is from. Main thread only. */
    private var asked = 0
    private var answered = 0

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /**
     * Checks off the main thread; [then] runs on it. Call on the main thread. Checks can
     * overlap and finish out of turn: [then] gets what the latest one to have been asked for
     * and finished has found, so an old result never replaces a newer one.
     */
    fun check(ctx: Context, then: (State) -> Unit) {
        val app = ctx.applicationContext
        val number = ++asked
        Thread {
            val state = checkPatiently(app)
            main.post {
                if (number > answered) {
                    answered = number
                    last = state
                }
                then(last ?: state)
            }
        }.start()
    }

    private fun checkPatiently(ctx: Context): State {
        var state = checkSafely(ctx)
        for (wait in BOOT_RETRY_MS) {
            val mayBeEarly = state == State.NO_ROOT || state == State.ROOT_DENIED || state == State.NO_VECTOR
            if (!mayBeEarly || SystemClock.elapsedRealtime() > BOOTING_MS) break
            SystemClock.sleep(wait)
            state = checkSafely(ctx)
        }
        return state
    }

    private fun checkSafely(ctx: Context): State = try {
        checkBlocking(ctx)
    } catch (e: Exception) {
        android.util.Log.w("SystemCheck", "check failed", e)
        State.ROOT_DENIED
    }

    private fun checkBlocking(ctx: Context): State {
        val module = SpoofModule.PACKAGE
        val user = android.os.Process.myUid() / 100000
        val script = "[ \"\$(id -u)\" = 0 ] || exit $NOT_ROOT; " +
            "[ -x $CLI ] || exit $NO_CLI; " +
            "mods=\$($CLI modules ls) || exit $NO_CLI; " +
            "echo \"\$mods\" | awk '\$1==\"$module\" && \$NF==\"enabled\"{f=1} END{exit !f}' || exit $NOT_ENABLED; " +
            // Printed for [ModuleScope], which then needn't ask about these apps again.
            "scope=\$($CLI scope ls $module); echo \"\$scope\"; " +
            "echo \"\$scope\" | awk '\$1==\"${ctx.packageName}\" && \$2==\"$user\"{f=1} END{exit !f}' " +
            "|| exit $NOT_IN_SCOPE; exit 0"
        val result = try {
            RootShell.run(script, 30)
        } catch (_: IOException) {
            return State.NO_ROOT // there is no su to start
        }
        val code = result.code
        if (code == 0 || code == NOT_IN_SCOPE) ModuleScope.noteScoped(result.output)
        val installed = SpoofModule.state(ctx) != SpoofModule.State.NOT_INSTALLED
        // With the real Android Auto chosen, doing without the module altogether is allowed.
        if (!installed && (code == NOT_ENABLED || code == NOT_IN_SCOPE) &&
            CarRail.Settings.aaMode(ctx) == CarRail.Settings.AaMode.REAL) return State.OK
        // No answer in time says nothing about root: a head unit just woken can take that long. The
        // module in this very process says that the setup worked as it started, so no car screen is
        // closed over it.
        if (code == RootShell.TIMED_OUT && SpoofBridge.moduleLoaded()) {
            android.util.Log.w("SystemCheck", "no answer from root in time: going by the loaded module")
            return State.OK
        }
        return when (code) {
            0 -> if (SpoofBridge.moduleLoaded()) State.OK else State.NOT_LOADED
            NO_CLI -> State.NO_VECTOR
            NOT_ENABLED -> if (installed) State.MODULE_DISABLED else State.MODULE_MISSING
            NOT_IN_SCOPE -> if (installed) State.NOT_IN_SCOPE else State.MODULE_MISSING
            else -> State.ROOT_DENIED
        }
    }

    /** The button that fixes [state], where this app can do that itself. */
    fun fix(activity: Activity, state: State): Pair<Int, () -> Unit>? = when (state) {
        State.MODULE_MISSING -> R.string.spoof_install to { SpoofModule.install(activity) }
        State.MODULE_DISABLED, State.NOT_IN_SCOPE -> R.string.gate_fix_root to { SpoofModule.activate(activity) }
        State.NOT_LOADED -> R.string.spoof_restart to { SpoofModule.restartApp(activity) }
        else -> null
    }
}
