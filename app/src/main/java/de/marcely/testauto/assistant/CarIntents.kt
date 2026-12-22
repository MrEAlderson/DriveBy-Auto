package de.marcely.testauto.assistant

import android.Manifest
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.assistant.actions.PhoneActions
import de.marcely.testauto.util.RootShell
import de.marcely.testauto.headunit.HeadUnits
import de.marcely.testauto.voice.VoiceCommand
import de.marcely.testauto.voice.VoiceRedirect
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Carries out what the assistant has a car screen start: Maps with a destination, a player, ...
 * Destinations go where InsaneNotifSync sends shared ones: a car screen of ours on show, else (with
 * root) the display a maps app already runs on, such as a launcher's virtual display, else (with
 * car commands on) a new car screen of ours, else the phone's maps app.
 */
object CarIntents {
    private const val TAG = "CarIntents"
    private const val MAPS_HOST = "maps.google.com"
    private const val ROOT_TIMEOUT_S = 10L
    private const val REDIRECT_WAIT_S = 5L
    private val DISPLAY = Regex("""Display #(\d+)|Display\{#(\d+)|mDisplayId=(\d+)""")

    /** What [intent] asks for, as a command a car screen of ours can carry out; null if none. */
    fun command(intent: Intent): VoiceCommand? {
        val named = intent.component?.packageName ?: intent.`package`
        // Gemini also says where to go as a Maps link: https://maps.google.com/?q=Somewhere&...
        val data = intent.data
        val place = data?.takeIf { it.scheme == "https" && it.host == MAPS_HOST }?.let(::mapsQuery)
        if (place != null) {
            val places = VoiceCommand.placesIn(intent.dataString.orEmpty())
            Log.i(TAG, "a link to $places places, saying ${data.queryParameterNames}")
            // The assistant is still asking which one it should be.
            if (places > 1) return VoiceCommand.Show(intent.dataString!!, named)
        }
        // Said by the assistant's "navigate to": guidance starts, as with its google.navigation links.
        if (place != null) return VoiceCommand.Navigate("google.navigation:q=" + Uri.encode(place), named)
        val command = VoiceCommand.of(intent.action, intent.dataString, named) { key -> intent.getStringExtra(key) }
        return if (command is VoiceCommand.Control) command.copy(link = VoiceCommand.quietly(command.link)) else command
    }

    private fun mapsQuery(link: Uri): String? =
        (link.getQueryParameter("q") ?: link.getQueryParameter("daddr"))?.takeIf { it.isNotBlank() }

    /** Carries out [intent]; [since] is when the assistant came up over the car screens. Not on the main thread. */
    fun carryOut(context: Context, intent: Intent, since: Long) {
        // An alarm or timer may belong on the connected phone.
        if (PhoneActions.carryOut(context, intent)) return
        // On a head unit, a call goes through its Bluetooth phone, not the head unit's own SIM.
        if (HeadUnits.call(context, intent)) return
        if (HeadUnits.number(intent) != null) return call(context, intent)
        val command = command(intent)
        if (command != null && onCarScreen(context, command, since)) return
        val start = startFor(context, intent, command)
        // Anything else (a web page, an app) starts as the assistant said.
        if (command == null || command is VoiceCommand.Play) {
            if (command != null && onNewCarScreen(context, command)) return
            runCatching { start(context, start) }.onFailure { Log.w(TAG, "can't start $start", it) }
            return
        }
        val handlers = handlers(context, start)
        if (handlers.isEmpty()) {
            Log.i(TAG, "nothing to start for $intent")
            return
        }
        // The named app may be missing (a renamed or patched Maps instead): the best one there is.
        if (start.`package` !in handlers || start.component != null) {
            start.component = null
            start.`package` = handlers.first()
        }
        if (onItsDisplay(start, handlers)) return
        if (command != null && onNewCarScreen(context, command)) return
        runCatching { start(context, start) }.onFailure { Log.w(TAG, "can't start $start", it) }
    }

    /**
     * On the main screen: Android would choose the display used last, which may be a launcher's or a
     * pane of ours, and the app would take the place of what is shown there.
     */
    private fun start(context: Context, intent: Intent) = context.startActivity(intent,
        ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle())

    /** Places the call [intent] asks for; where this app may not, the dialer opens with the number. */
    private fun call(context: Context, intent: Intent) {
        val start = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (context.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
            // CALL_PRIVILEGED is for system apps alone.
            start.action = Intent.ACTION_CALL
        } else {
            start.action = Intent.ACTION_DIAL
            start.component = null
            start.`package` = null
        }
        runCatching { start(context, start) }.onFailure { Log.w(TAG, "can't call with $start", it) }
    }

    /**
     * What to start on the phone for [intent]: a destination as an address that starts guidance
     * in whichever navigation app can take one, else as a place to show.
     */
    private fun startFor(context: Context, intent: Intent, command: VoiceCommand?): Intent {
        val original = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (command is VoiceCommand.Control) return original.setData(Uri.parse(command.link))
        if (command !is VoiceCommand.Navigate) return original
        val pm = context.packageManager
        val query = Uri.parse(command.destination).encodedSchemeSpecificPart.substringAfter("q=").substringBefore('&')
        val addresses = listOf(command.destination, "geo:0,0?q=$query")
        for (address in addresses) {
            val start = Intent(Intent.ACTION_VIEW, Uri.parse(address)).setPackage(original.`package`)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (start.`package` != null && opens(pm, start, start.`package`!!)) return start
            if (handlers(context, start.setPackage(null)).isNotEmpty()) return start
        }
        return original
    }

    /**
     * Whether a car screen of ours took [command]: first whichever navigation screen is on show,
     * then by the app named, which lets a free window switch to it.
     */
    private fun onCarScreen(context: Context, command: VoiceCommand, since: Long): Boolean {
        val apps = MediaApp.discover(context)
        val tries = when (command) {
            is VoiceCommand.Navigate ->
                listOf(command.copy(packageName = null), command.copy(packageName = command.packageName ?: MediaApp.MAPS_PACKAGE))
            is VoiceCommand.Show ->
                listOf(command.copy(packageName = null), command.copy(packageName = command.packageName ?: MediaApp.MAPS_PACKAGE))
            is VoiceCommand.Control -> listOf(command.copy(packageName = null))
            is VoiceCommand.Play -> listOf(command)
        }
        return tries.any { attempt -> onMain { VoiceRedirect.handle(context, attempt, apps, since).handled } }
    }

    /** Whether a car screen of ours was opened for [command], with car commands on. */
    private fun onNewCarScreen(context: Context, command: VoiceCommand): Boolean {
        if (!CarRail.Settings.voiceCommandsToCar(context)) return false
        val apps = MediaApp.discover(context)
        return onMain { VoiceRedirect.open(context, command, apps) }
    }

    private fun onMain(action: () -> Boolean): Boolean {
        val result = AtomicBoolean()
        val done = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                result.set(action())
            } catch (e: Exception) {
                Log.w(TAG, "can't carry it out", e)
            } finally {
                done.countDown()
            }
        }
        return done.await(REDIRECT_WAIT_S, TimeUnit.SECONDS) && result.get()
    }

    /**
     * The apps that can open [intent], most map-like first: the standard `geo:` app, other `geo:`
     * apps, then whatever else opens it, none of them a browser or app manager that opens any link.
     */
    private fun handlers(context: Context, intent: Intent): List<String> {
        val pm = context.packageManager
        val result = LinkedHashSet<String>()
        intent.`package`?.takeIf { opens(pm, intent, it) }?.let(result::add)
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=destination"))
        pm.resolveActivity(geo, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName?.let(result::add)
        for (query in listOf(geo, Intent(intent).setPackage(null).setComponent(null))) {
            pm.queryIntentActivities(query, PackageManager.MATCH_DEFAULT_ONLY)
                .map { it.activityInfo.packageName }
                .sortedBy { if (it == MediaApp.MAPS_PACKAGE) 0 else if ("maps" in it) 1 else 2 }
                .forEach(result::add)
        }
        result.remove("android")
        result.remove(context.packageName)
        return result.filter { opens(pm, intent, it) && !opens(pm, Intent(Intent.ACTION_VIEW, Uri.parse("https://any.invalid/")), it) }
    }

    private fun opens(pm: PackageManager, intent: Intent, pkg: String): Boolean =
        pm.resolveActivity(Intent(intent).setComponent(null).setPackage(pkg), 0) != null

    /** With root: starts [start] on the display other than the phone's where one of [handlers] already runs. */
    private fun onItsDisplay(start: Intent, handlers: List<String>): Boolean = try {
        val dump = RootShell.run("dumpsys activity activities", ROOT_TIMEOUT_S)
        val found = if (dump.code != 0) null else handlers.firstNotNullOfOrNull { pkg ->
            displaysOf(dump.output, pkg).firstOrNull { it != 0 }?.let { pkg to it }
        }
        if (found == null) false else {
            val (pkg, display) = found
            val uri = Intent(start).setPackage(pkg).setFlags(0).toUri(Intent.URI_INTENT_SCHEME)
            val result = RootShell.run("am start --display $display --user current ${quote(uri)}", ROOT_TIMEOUT_S)
            Log.i(TAG, "started $pkg on display $display: ${result.output.lineSequence().firstOrNull()}")
            result.code == 0 && "Error" !in result.output && "Exception" !in result.output
        }
    } catch (e: Exception) {
        Log.i(TAG, "no root to find the display", e)
        false
    }

    /** The displays [packageName] has an activity on in `dumpsys activity activities`, in that order. */
    fun displaysOf(dump: String, packageName: String): Set<Int> {
        val found = LinkedHashSet<Int>()
        var display = 0
        for (line in dump.lineSequence()) {
            DISPLAY.find(line)?.let { m -> display = m.groupValues.drop(1).first { it.isNotEmpty() }.toInt() }
            // Only the task lists say where an activity is: summary lines follow the last display's.
            if ("Hist " in line && " $packageName/" in line) found.add(display)
        }
        return found
    }

    private fun quote(text: String) = "'" + text.replace("'", "'\\''") + "'"
}
