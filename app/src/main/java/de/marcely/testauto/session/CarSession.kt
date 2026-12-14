package de.marcely.testauto.session

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.ui.CarRail

/**
 * What a window shows, for when it is loaded again. A virtual display (a car launcher showing an
 * installed app in a part of its screen, for one) reloads what is in it whenever it likes: it
 * opens the installed app anew, or has its screen created again. That must neither lead back
 * from the app picked in the switcher, nor show the splash screen again.
 */
object CarSession {
    /** The entry a screen was opened through: an installed app's address, or [UNIVERSAL]. */
    const val EXTRA_ENTRY = "de.marcely.testauto.ENTRY"
    /** Open the app drawer at once: the universal app has nothing remembered yet. */
    const val EXTRA_SHOW_LAUNCHER = "de.marcely.testauto.SHOW_LAUNCHER"
    /** The universal app: it always opens what was last picked in it. */
    const val UNIVERSAL = "universal"

    private const val PREFS = "car_session"
    private const val CHOICE = "choice:"
    private const val SHOWN = "shown:"
    private const val VIEW = "view:"
    /** On a virtual display, a screen seen this recently is being reloaded, not opened. */
    private const val RELOAD_WINDOW_MS = 30 * 60_000L
    /** Anywhere, one that was gone for no longer than this. */
    private const val QUICK_RELOAD_MS = 5_000L

    /** When each screen was last on show, in this process. */
    private val shown = HashMap<String, Long>()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun entryOf(intent: Intent?): String? = intent?.getStringExtra(EXTRA_ENTRY)

    /**
     * A screen that is created again gets the intent it was first started with, not the latest
     * one: the entry it was last opened through has to be carried over.
     */
    val keepEntry = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, state: Bundle?) {
            if (state == null) return
            activity.intent?.removeExtra(EXTRA_SHOW_LAUNCHER)
            if (state.containsKey(EXTRA_ENTRY)) activity.intent?.putExtra(EXTRA_ENTRY, state.getString(EXTRA_ENTRY))
        }

        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {
            state.putString(EXTRA_ENTRY, entryOf(activity.intent))
        }

        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    /**
     * For `onNewIntent` of a car screen: takes over the intent, which says through which window
     * the screen is on show now. The universal app always has the app switcher; where that
     * changes what the screen offers, it is built again.
     */
    fun takeIntent(activity: Activity, intent: Intent, rebuild: () -> Unit = activity::recreate) {
        val had = CarRail.Settings.switcherHere(activity)
        activity.intent = intent
        if (CarRail.Settings.switcherHere(activity) != had) rebuild()
    }

    /** [app] was picked in the switcher of a window that was opened through [entry]. */
    fun choose(ctx: Context, entry: String, app: MediaApp) =
        prefs(ctx).edit().putString(CHOICE + entry, app.uri.toString()).apply()

    fun forget(ctx: Context, entry: String) = prefs(ctx).edit().remove(CHOICE + entry).apply()

    /** The app last picked through [entry], if it is still there. */
    fun choice(ctx: Context, entry: String): MediaApp? {
        val uri = prefs(ctx).getString(CHOICE + entry, null) ?: return null
        return MediaApp.fromIntent(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
    }

    fun onVirtualDisplay(activity: Activity): Boolean {
        @Suppress("DEPRECATION")
        val display = if (Build.VERSION.SDK_INT >= 30) activity.display else activity.windowManager.defaultDisplay
        return display != null && display.displayId != Display.DEFAULT_DISPLAY
    }

    /** Call while [app]'s screen is on show, and as it goes. */
    fun markShown(ctx: Context, app: MediaApp) {
        val key = app.uri.toString()
        shown[key] = SystemClock.elapsedRealtime()
        prefs(ctx).edit().putLong(SHOWN + key, System.currentTimeMillis()).apply()
    }

    /** Whether [app]'s screen is being built again, rather than opened: then without a splash. */
    fun isReload(activity: Activity, app: MediaApp, savedInstanceState: Bundle?): Boolean {
        if (savedInstanceState != null) return true
        val key = app.uri.toString()
        shown[key]?.let { if (SystemClock.elapsedRealtime() - it < QUICK_RELOAD_MS) return true }
        if (!onVirtualDisplay(activity)) return false
        return System.currentTimeMillis() - prefs(activity).getLong(SHOWN + key, 0) in 0 until RELOAD_WINDOW_MS
    }

    /** Where a media library screen was: its tab, and whether the playback view was up. */
    fun saveView(ctx: Context, app: MediaApp, tab: Int, playback: Boolean) =
        prefs(ctx).edit().putString(VIEW + app.uri, "$tab,$playback").apply()

    fun savedView(ctx: Context, app: MediaApp): Pair<Int, Boolean>? {
        val parts = prefs(ctx).getString(VIEW + app.uri, null)?.split(',') ?: return null
        return (parts.getOrNull(0)?.toIntOrNull() ?: return null) to (parts.getOrNull(1) == "true")
    }
}
