package de.marcely.testauto.voice

import android.content.Context
import android.content.Intent
import android.util.Log
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.apps.AppCopies
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.session.Navigation
import de.marcely.testauto.apps.Shortcuts
import de.marcely.testauto.apps.SwitcherLists
import de.marcely.testauto.projection.CarProjection

/**
 * Carries out an assistant's [VoiceCommand] on the car screens the user sees, in place of the
 * phone app that would otherwise open over them.
 *
 * Without an app named, it goes to the car screen of its kind (media or navigation) that is on
 * show. With one named, to that app's screen if it is on show; else a screen with the app
 * switcher is changed to that app. Where neither can be done, the command is left alone.
 */
object VoiceRedirect {
    private const val TAG = "VoiceRedirect"

    /** [covered]: the screen it went to is hidden, by the assistant itself as it seems. */
    class Outcome(val handled: Boolean, val covered: Boolean = false)

    private val LEFT_ALONE = Outcome(false)

    fun isMedia(app: MediaApp) = !app.android && !app.messaging && !app.isNav &&
        (app.carAppCategory == null || app.carAppCategory == MediaApp.CATEGORY_MEDIA)

    private fun fits(command: VoiceCommand, app: MediaApp) = when (command) {
        is VoiceCommand.Play -> isMedia(app)
        is VoiceCommand.Show -> app.projection
        is VoiceCommand.Navigate, is VoiceCommand.Control -> app.isNav && (app.projection || app.isCarApp)
    }

    /** Whether [app] is what a request naming [pkg] means: any installed copy of Maps is Maps. */
    private fun means(ctx: Context, pkg: String, app: MediaApp): Boolean = app.packageName == pkg ||
        pkg == MediaApp.MAPS_PACKAGE && app.projection && app.packageName in CarProjection.projectionPackages(ctx)

    /** The app [command] names; for a player, its patched copy where one is installed. */
    private fun named(command: VoiceCommand, apps: List<MediaApp>): String? = command.packageName?.let { pkg ->
        if (command !is VoiceCommand.Play) pkg
        else AppCopies.preferred(pkg, apps.filter(::isMedia).map { it.packageName })
    }

    /** Whether the switcher of a window showing [from] offers [to]. */
    fun offers(lists: List<SwitcherLists.AppList>, from: MediaApp, to: MediaApp): Boolean {
        if (lists.isEmpty()) return true
        // From an app in no list, every listed one is offered.
        val own = SwitcherLists.ofScreen(lists, from)?.let(::listOf) ?: lists
        return own.any { SwitcherLists.contains(it.ids, to) }
    }

    /**
     * [apps] are those installed ([MediaApp.discover], looked up off the main thread); [since]
     * is when the asking assistant came on screen. Main thread.
     */
    fun handle(ctx: Context, command: VoiceCommand, apps: List<MediaApp>, since: Long): Outcome {
        val screens = CarScreens.seen(since)
        if (screens.isEmpty()) return LEFT_ALONE
        val named = named(command, apps)
        val ofKind = screens.filter { fits(command, it.screen.shownApp!!) }
        val standard = if (command !is VoiceCommand.Play) CarRail.Settings.navigationApp(ctx) else null
        // The one that plays, or is the standard one; then the one used last.
        val best = compareBy<CarScreens.Entry> { it.screen.isPlayingMedia }
            .thenBy { it.screen.shownApp?.packageName == standard }
            .thenBy { it.started }
            .thenBy { it.resumedAt }

        val there = (if (named == null) ofKind else ofKind.filter { means(ctx, named, it.screen.shownApp!!) })
            .maxWithOrNull(best)
        if (there != null) return run(ctx, command, there, there.screen.shownApp!!)
        // Guidance is acted on where it is shown: no window is changed for that.
        if (named == null || command is VoiceCommand.Control) return LEFT_ALONE

        val target = apps.filter { fits(command, it) && means(ctx, named, it) }
            .maxByOrNull { it.packageName == named } ?: return LEFT_ALONE
        // A window already showing that kind gives way first, then one showing something else.
        // A map is not taken away for music, nor music for a map.
        val other = screens.filter { it !in ofKind && it.screen.shownApp!!.let { a -> !isMedia(a) && !a.isNav } }
        val lists = SwitcherLists.inUse(ctx)
        fun mayChange(entry: CarScreens.Entry) =
            entry.screen.offersSwitcher && offers(lists, entry.screen.shownApp!!, target)
        val window = ofKind.filter(::mayChange).maxWithOrNull(best)
            ?: other.filter(::mayChange).maxWithOrNull(best)
            ?: return LEFT_ALONE
        return run(ctx, command, window, target)
    }

    /**
     * The app whose car screen is opened for [command] where none is on show to take it: the named
     * one, else for a destination the standard navigation app (or Maps).
     */
    private fun toOpen(ctx: Context, command: VoiceCommand, apps: List<MediaApp>): MediaApp? {
        val named = named(command, apps)
        return when (command) {
            is VoiceCommand.Navigate, is VoiceCommand.Show -> {
                val maps = Navigation.among(apps).filter { fits(command, it) }
                named?.let { pkg -> maps.filter { means(ctx, pkg, it) }.maxByOrNull { it.packageName == pkg } }
                    ?: Navigation.standard(ctx, maps)
                    ?: maps.firstOrNull { means(ctx, MediaApp.MAPS_PACKAGE, it) }
                    ?: maps.singleOrNull()
            }
            is VoiceCommand.Play -> named?.let { pkg -> apps.firstOrNull { it.packageName == pkg && isMedia(it) } }
            // Nothing to stop or mute in a screen that was not there.
            is VoiceCommand.Control -> null
        }
    }

    /**
     * For an assistant that opens the car screen in our place, as it may from where we may not:
     * what to start for the destination in [command], which is kept for that screen. Null if this
     * is no destination, or is meant for an app without a car screen. Main thread.
     */
    fun screenToOpen(ctx: Context, command: VoiceCommand, apps: List<MediaApp>): Intent? {
        val destination = when (command) {
            is VoiceCommand.Navigate -> command.destination
            is VoiceCommand.Show -> command.link
            is VoiceCommand.Play, is VoiceCommand.Control -> return null
        }
        val target = toOpen(ctx, command, apps) ?: return null
        // Asked for by name, another navigation app is not swapped for the standard one.
        command.packageName?.let { if (!means(ctx, it, target)) return null }
        Log.i(TAG, "${command.javaClass.simpleName} is to open ${target.packageName}'s car screen")
        CarScreens.dropWaiting()
        Navigation.send(target.packageName, destination)
        return Shortcuts.launchIntent(ctx, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Opens a car screen of ours for [command] where none is on show to take it. Main thread. */
    fun open(ctx: Context, command: VoiceCommand, apps: List<MediaApp>): Boolean {
        val target = toOpen(ctx, command, apps) ?: return false
        val player = if (command is VoiceCommand.Play) {
            MediaApp.classicMedia(ctx, target.packageName) ?: return false
        } else null
        Log.i(TAG, "${command.javaClass.simpleName} opens ${target.packageName}'s car screen")
        CarScreens.dropWaiting()
        when (command) {
            is VoiceCommand.Navigate -> Navigation.send(target.packageName, command.destination)
            is VoiceCommand.Show -> Navigation.send(target.packageName, command.link)
            is VoiceCommand.Play -> VoicePlayer.play(ctx, player!!, command)
            is VoiceCommand.Control -> Unit
        }
        try {
            ctx.startActivity(Shortcuts.launchIntent(ctx, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w(TAG, "can't open ${target.packageName}'s car screen", e)
            return false
        }
        // A destination is taken by the screen as it starts; playback is shown once it is there.
        if (command is VoiceCommand.Play) CarScreens.whenShown { shown ->
            if (shown.screen.shownApp?.packageName != target.packageName) return@whenShown false
            shown.screen.showVoicePlayback()
            true
        }
        return true
    }

    /** Has [target] do [command], in the window of [window], which shows it or is changed to it. */
    private fun run(ctx: Context, command: VoiceCommand, window: CarScreens.Entry, target: MediaApp): Outcome {
        val before = window.screen.shownApp!!
        val switching = before.packageName != target.packageName
        val player = if (command is VoiceCommand.Play) {
            MediaApp.classicMedia(ctx, target.packageName) ?: return LEFT_ALONE
        } else null
        Log.i(TAG, "${command.javaClass.simpleName} goes to ${target.packageName}" +
            if (switching) " in the window of ${before.packageName}" else "")
        val covered = !window.started
        CarScreens.dropWaiting()
        when (command) {
            is VoiceCommand.Navigate -> Navigation.send(target.packageName, command.destination)
            is VoiceCommand.Control -> Navigation.send(target.packageName, command.link)
            is VoiceCommand.Show -> Navigation.send(target.packageName, command.link)
            is VoiceCommand.Play -> VoicePlayer.play(ctx, player!!, command)
        }
        if (switching) {
            val entry = de.marcely.testauto.session.CarSession.entryOf(window.activity.intent)
            // Said at once: a window that is loaded again meanwhile opens the new app by itself.
            entry?.let { de.marcely.testauto.session.CarSession.choose(ctx, it, target) }
            CarScreens.whenShown { shown ->
                val app = shown.screen.shownApp
                val same = shown.activity === window.activity ||
                    entry != null && de.marcely.testauto.session.CarSession.entryOf(shown.activity.intent) == entry
                when {
                    !same -> false
                    app?.packageName == target.packageName -> true
                    else -> {
                        shown.screen.switchTo(target)
                        true
                    }
                }
            }
        }
        CarScreens.whenShown { shown ->
            if (shown.screen.shownApp?.packageName != target.packageName) return@whenShown false
            if (command is VoiceCommand.Play) shown.screen.showVoicePlayback()
            else shown.screen.takeVoiceDestination()
            true
        }
        return Outcome(true, covered)
    }
}
