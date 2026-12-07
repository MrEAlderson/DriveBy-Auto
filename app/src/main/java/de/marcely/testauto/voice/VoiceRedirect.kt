package de.marcely.testauto.voice

import android.content.Context
import android.util.Log
import de.marcely.testauto.CarRail
import de.marcely.testauto.MediaApp
import de.marcely.testauto.Navigation
import de.marcely.testauto.SwitcherLists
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

    private fun isMedia(app: MediaApp) = !app.android && !app.messaging && !app.isNav &&
        (app.carAppCategory == null || app.carAppCategory == MediaApp.CATEGORY_MEDIA)

    private fun fits(command: VoiceCommand, app: MediaApp) = when (command) {
        is VoiceCommand.Play -> isMedia(app)
        is VoiceCommand.Navigate -> app.isNav && (app.projection || app.isCarApp)
    }

    /** Whether [app] is what a request naming [pkg] means: any installed copy of Maps is Maps. */
    private fun means(ctx: Context, pkg: String, app: MediaApp): Boolean = app.packageName == pkg ||
        pkg == MediaApp.MAPS_PACKAGE && app.projection && app.packageName in CarProjection.projectionPackages(ctx)

    /** Whether the switcher of a window showing [from] offers [to]. */
    private fun offers(lists: List<SwitcherLists.AppList>, from: MediaApp, to: MediaApp): Boolean {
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
        val named = command.packageName
        val ofKind = screens.filter { fits(command, it.screen.shownApp!!) }
        val standard = if (command is VoiceCommand.Navigate) CarRail.Settings.navigationApp(ctx) else null
        // The one that plays, or is the standard one; then the one used last.
        val best = compareBy<CarScreens.Entry> { it.screen.isPlayingMedia }
            .thenBy { it.screen.shownApp?.packageName == standard }
            .thenBy { it.started }
            .thenBy { it.resumedAt }

        val there = (if (named == null) ofKind else ofKind.filter { means(ctx, named, it.screen.shownApp!!) })
            .maxWithOrNull(best)
        if (there != null) return run(ctx, command, there, there.screen.shownApp!!)
        if (named == null) return LEFT_ALONE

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
        if (command is VoiceCommand.Navigate) {
            Navigation.send(target.packageName, command.destination)
        } else {
            VoicePlayer.play(ctx, player!!, command as VoiceCommand.Play)
        }
        if (switching) {
            val entry = de.marcely.testauto.CarSession.entryOf(window.activity.intent)
            // Said at once: a window that is loaded again meanwhile opens the new app by itself.
            entry?.let { de.marcely.testauto.CarSession.choose(ctx, it, target) }
            CarScreens.whenShown { shown ->
                val app = shown.screen.shownApp
                val same = shown.activity === window.activity ||
                    entry != null && de.marcely.testauto.CarSession.entryOf(shown.activity.intent) == entry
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
            if (command is VoiceCommand.Navigate) shown.screen.takeVoiceDestination()
            else shown.screen.showVoicePlayback()
            true
        }
        return Outcome(true, covered)
    }
}
