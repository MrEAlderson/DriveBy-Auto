package de.marcely.testauto

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.max

/**
 * Android Auto's system chrome around every mirrored app: the left rail (clock, launcher, the
 * most recent navigation and media app, Assistant mic) and the full-area app launcher, which also
 * serves as the media source switcher.
 *
 * @param root an activity layout that includes `view_car_rail` and `view_launcher`.
 * @param currentPackage the app this screen mirrors; it is highlighted in the rail.
 * @param onMic voice action, or null to hide the mic.
 */
class CarRail(
    private val activity: Activity,
    private val root: View,
    private val currentPackage: String,
    private val onMic: (() -> Unit)?,
    /** Which recent slot this screen occupies: "nav", "media" or null (not shown as recent). */
    recentSlot: String? = if (currentPackage == MediaApp.MAPS_PACKAGE) "nav" else "media",
) {
    private val launcher: View = root.findViewById(R.id.launcher)
    private val grid: RecyclerView = root.findViewById(R.id.launcher_grid)
    private val launcherTitle: TextView? = root.findViewById(R.id.launcher_title)
    private val railApps: LinearLayout = root.findViewById(R.id.rail_apps)
    private val launcherButton: ImageButton = root.findViewById(R.id.rail_launcher)
    private val rootLayout = root as? LinearLayout
    private val railView: LinearLayout = root.findViewById(R.id.rail)
    private var apps: List<MediaApp> = emptyList()
    private var shown: List<MediaApp> = emptyList()

    val isLauncherShowing: Boolean get() = launcher.isVisible

    init {
        launcherButton.setOnClickListener { if (isLauncherShowing) hideLauncher() else showLauncher(mediaOnly = false) }
        root.findViewById<View>(R.id.btn_launcher_back)?.setOnClickListener { hideLauncher() }
        root.findViewById<View>(R.id.rail_mic).apply {
            isVisible = onMic != null
            setOnClickListener { hideLauncher(); onMic?.invoke() }
        }
        grid.layoutManager = GridLayoutManager(activity, 4)
        grid.adapter = LauncherAdapter()
        grid.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) {
                val cell = (128 * v.resources.displayMetrics.density).toInt()
                (grid.layoutManager as GridLayoutManager).spanCount = max(3, (v.width - v.paddingLeft - v.paddingRight) / cell)
            }
        }
        if (recentSlot != null) Recents.mark(activity, recentSlot, currentPackage)
        // The sidebar can be switched off in the settings; the launcher stays reachable via the app icon.
        root.findViewById<View>(R.id.rail).isVisible = Settings.showRail(activity)
        launcherButton.isVisible = Settings.appSwitcher(activity)
        applyOrientation()
        refresh()
    }

    /**
     * Landscape: the rail on the left. Portrait: a bar along the bottom, as Android Auto lays out
     * its taskbar on portrait car displays. Call again from onConfigurationChanged.
     */
    fun applyOrientation() {
        val portrait = activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        val size = activity.resources.getDimensionPixelSize(R.dimen.rail_width)
        val pad = (12 * activity.resources.displayMetrics.density).toInt()
        rootLayout?.let { r ->
            r.orientation = if (portrait) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            r.removeView(railView)
            if (portrait) r.addView(railView) else r.addView(railView, 0)
            for (i in 0 until r.childCount) {
                val c = r.getChildAt(i)
                if (c === railView) continue
                c.layoutParams = LinearLayout.LayoutParams(if (portrait) -1 else 0, if (portrait) 0 else -1, 1f).apply {
                    if (c.id == R.id.media_area) setMargins(0, 0, 0, 0)
                }
            }
        }
        railView.orientation = if (portrait) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        railView.gravity = if (portrait) android.view.Gravity.CENTER_VERTICAL else android.view.Gravity.CENTER_HORIZONTAL
        railView.layoutParams = LinearLayout.LayoutParams(if (portrait) -1 else size, if (portrait) size else -1)
        railView.setPadding(if (portrait) pad else 0, if (portrait) 0 else pad, if (portrait) pad else 0, if (portrait) 0 else pad)
        val button = activity.resources.getDimensionPixelSize(R.dimen.rail_app)
        for (v in listOf<View>(launcherButton, railView.findViewById(R.id.rail_mic))) {
            v.layoutParams = v.layoutParams.apply { width = button; height = button }
        }
        railApps.orientation = if (portrait) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        railApps.gravity = if (portrait) android.view.Gravity.CENTER_VERTICAL else android.view.Gravity.CENTER_HORIZONTAL
        bindRailApps()
    }

    /** Re-reads installed apps and the recents; call from onStart. */
    fun refresh() {
        // Settings may have changed while this screen was in the background.
        railView.isVisible = Settings.showRail(activity)
        launcherButton.isVisible = Settings.appSwitcher(activity)
        apps = MediaApp.discover(activity)
        bindRailApps()
    }

    fun showLauncher(mediaOnly: Boolean) {
        if (!Settings.appSwitcher(activity)) return
        refresh()
        val allowed = Settings.switcherApps(activity)
        val visible = if (allowed == null) apps else apps.filter { it.shortcutId in allowed }
        shown = if (mediaOnly) visible.filter { !it.isNav && !it.messaging } else visible
        grid.adapter?.notifyDataSetChanged()
        launcherTitle?.setText(if (mediaOnly) R.string.switch_source else R.string.apps)
        launcher.animate().cancel()
        if (!launcher.isVisible) {
            launcher.isVisible = true
            launcher.alpha = 0f
            launcher.scaleX = 0.96f
            launcher.scaleY = 0.96f
            launcher.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220)
                .setInterpolator(android.view.animation.PathInterpolator(0.05f, 0.7f, 0.1f, 1f)).start()
        }
        launcherButton.isSelected = true
    }

    fun hideLauncher() {
        launcherButton.isSelected = false
        if (!launcher.isVisible) return
        launcher.animate().cancel()
        launcher.animate().alpha(0f).scaleX(0.98f).scaleY(0.98f).setDuration(150)
            .withEndAction { launcher.isVisible = false; launcher.alpha = 1f; launcher.scaleX = 1f; launcher.scaleY = 1f }.start()
    }

    private fun bindRailApps() {
        railApps.removeAllViews()
        val size = activity.resources.getDimensionPixelSize(R.dimen.rail_app)
        val icon = (size * 0.72f).toInt()
        for ((slot, pkg) in Recents.get(activity, currentPackage)) {
            val candidates = apps.filter { it.packageName == pkg }
            val app = (if (slot == "nav") candidates.firstOrNull { it.isNav } else candidates.firstOrNull { !it.isCarApp && !it.isNav })
                ?: candidates.firstOrNull() ?: continue
            val cell = FrameLayout(activity).apply {
                background = activity.getDrawable(R.drawable.bg_rail_app)
                isSelected = pkg == currentPackage
                contentDescription = app.label
                setOnClickListener { open(app) }
            }
            cell.addView(SquareImageView(activity).apply {
                circle = true
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                setImageBitmap(ArtLoader.appIcon(activity, app.packageName, icon))
            }, FrameLayout.LayoutParams(icon, icon, android.view.Gravity.CENTER))
            val portrait = railApps.orientation == LinearLayout.HORIZONTAL
            railApps.addView(cell, LinearLayout.LayoutParams(size, size).apply { if (portrait) marginStart = size / 7 else topMargin = size / 7 })
        }
    }

    private fun open(app: MediaApp) {
        hideLauncher()
        if (app.packageName == currentPackage) return
        try {
            activity.startActivity(Shortcuts.launchIntent(activity, app))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.shortcut_app_missing, Toast.LENGTH_SHORT).show()
        }
    }

    private inner class LauncherAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(
            activity.layoutInflater.inflate(R.layout.item_launcher_app, parent, false)
        ) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val app = shown[position]
            val v = holder.itemView
            val size = activity.resources.getDimensionPixelSize(R.dimen.launcher_icon)
            v.findViewById<SquareImageView>(R.id.launcher_icon).setImageBitmap(ArtLoader.appIcon(activity, app.packageName, size))
            v.findViewById<TextView>(R.id.launcher_label).text = app.label
            v.setOnClickListener { open(app) }
        }
    }

    /** The rail shows the last-used navigation app and the last-used media app, like Android Auto. */
    object Recents {
        private const val PREFS = "car_rail"

        fun mark(ctx: Context, slot: String, pkg: String) {
            prefs(ctx).edit().putString(slot, pkg).apply()
        }

        fun get(ctx: Context, current: String): List<Pair<String, String>> {
            val p = prefs(ctx)
            val nav = p.getString("nav", null) ?: MediaApp.MAPS_PACKAGE
            val media = p.getString("media", null)
            return listOfNotNull("nav" to nav, media?.let { "media" to it }).ifEmpty { listOf("media" to current) }
        }

        private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** User settings for the car screens. */
    object Settings {
        private const val PREFS = "car_settings"

        private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        // ---- Android Auto source ----

        /** What makes apps accept this app as their car. */
        enum class AaMode {
            /** Our module (:aahook) makes apps believe Android Auto is installed and is this app. */
            SPOOF,
            /** The real Android Auto app is installed on the phone. */
            REAL
        }

        private const val KEY_AA_MODE = "aa_mode"
        /** Until the user chooses: the real Android Auto where it is installed, else the spoof. */
        fun aaMode(ctx: Context): AaMode =
            prefs(ctx).getString(KEY_AA_MODE, null)?.let { name -> AaMode.entries.find { it.name == name } }
                ?: if (AndroidAutoInstaller.isInstalled(ctx)) AaMode.REAL else AaMode.SPOOF
        fun setAaMode(ctx: Context, mode: AaMode) = prefs(ctx).edit().putString(KEY_AA_MODE, mode.name).apply()

        // ---- General settings ----

        private const val KEY_RAIL = "show_rail"
        fun showRail(ctx: Context) = prefs(ctx).getBoolean(KEY_RAIL, true)
        fun setShowRail(ctx: Context, show: Boolean) = prefs(ctx).edit().putBoolean(KEY_RAIL, show).apply()

        private const val KEY_POPUPS = "message_popups"
        /** Incoming-message pop-ups over car screens. Off unless the user turns them on. */
        fun messagePopups(ctx: Context) = prefs(ctx).getBoolean(KEY_POPUPS, false)
        fun setMessagePopups(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_POPUPS, on).apply()

        private const val KEY_SWITCHER = "app_switcher"
        private const val KEY_SWITCHER_APPS = "app_switcher_apps"
        /** The app switcher (launcher / source switcher) inside mirrored apps. */
        fun appSwitcher(ctx: Context) = prefs(ctx).getBoolean(KEY_SWITCHER, true)
        fun setAppSwitcher(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_SWITCHER, on).apply()
        /** Shortcut ids of the apps the switcher lists; null = all apps. */
        fun switcherApps(ctx: Context): Set<String>? = prefs(ctx).getStringSet(KEY_SWITCHER_APPS, null)
        fun setSwitcherApps(ctx: Context, ids: Set<String>?) =
            prefs(ctx).edit().apply { if (ids == null) remove(KEY_SWITCHER_APPS) else putStringSet(KEY_SWITCHER_APPS, ids) }.apply()

        private const val KEY_TEMPLATED_MEDIA = "templated_media"
        /** Use a media app's own templated car screens (as newer Android Auto does) instead of its library. */
        fun templatedMedia(ctx: Context) = prefs(ctx).getBoolean(KEY_TEMPLATED_MEDIA, false)
        fun setTemplatedMedia(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_TEMPLATED_MEDIA, on).apply()

        // ---- UI / appearance settings (mirrored AA apps) ----

        private const val KEY_OLED = "oled_black"
        /** OLED option: pure black app areas instead of Android Auto's grey panel. */
        fun oled(ctx: Context) = prefs(ctx).getBoolean(KEY_OLED, false)
        fun setOled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_OLED, on).apply()

        private const val KEY_TABS_ICONS_ONLY = "tabs_icons_only"
        /** Show only icons (no text labels) in the tab bar of mirrored AA apps. */
        fun tabsIconsOnly(ctx: Context) = prefs(ctx).getBoolean(KEY_TABS_ICONS_ONLY, false)
        fun setTabsIconsOnly(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_TABS_ICONS_ONLY, on).apply()

        /** Where the tab bar of mirrored AA apps sits while the screen is upright. */
        enum class TabPosition { BOTTOM, TOP }

        private const val KEY_TAB_POSITION = "portrait_tab_position"
        fun tabPosition(ctx: Context): TabPosition =
            prefs(ctx).getString(KEY_TAB_POSITION, null)?.let { name -> TabPosition.entries.find { it.name == name } }
                ?: TabPosition.BOTTOM
        fun setTabPosition(ctx: Context, position: TabPosition) =
            prefs(ctx).edit().putString(KEY_TAB_POSITION, position.name).apply()
        /** Whether the tab bar belongs at the bottom as [ctx]'s screen is now. Landscape: never. */
        fun tabsAtBottom(ctx: Context) = tabPosition(ctx) == TabPosition.BOTTOM &&
            ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT

        private const val KEY_SETTINGS_TAB = "show_settings_tab"
        /** The way to an app's own settings that we add to its tabs (or under "More"). */
        fun showSettingsTab(ctx: Context) = prefs(ctx).getBoolean(KEY_SETTINGS_TAB, true)
        fun setShowSettingsTab(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_SETTINGS_TAB, on).apply()

        private const val KEY_SHOW_APP_TITLE = "show_app_title"
        /** Show the app name as the toolbar title when on the root page (no tabs). */
        fun showAppTitle(ctx: Context) = prefs(ctx).getBoolean(KEY_SHOW_APP_TITLE, true)
        fun setShowAppTitle(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_SHOW_APP_TITLE, on).apply()

        private const val KEY_SHOW_AZ_BUTTON = "show_az_button"
        /** Show the A–Z jump-to-letter button in the paging column and floating buttons. */
        fun showAzButton(ctx: Context) = prefs(ctx).getBoolean(KEY_SHOW_AZ_BUTTON, true)
        fun setShowAzButton(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_SHOW_AZ_BUTTON, on).apply()

        /** Search mode for the in-car search bar in mirrored AA apps. */
        enum class SearchMode {
            /** Opens a text field; a mic button is offered optionally for dictation. */
            TEXT,
            /** Search bar opens straight into voice dictation; a keyboard button lets the user switch to text. */
            VOICE,
            /** Same as VOICE but only while the car is considered "driving" (screen on, full-screen). */
            VOICE_WHILE_DRIVING;

            companion object {
                fun fromOrdinal(v: Int) = entries.getOrElse(v) { TEXT }
            }
        }

        private const val KEY_SEARCH_MODE = "search_mode"
        fun searchMode(ctx: Context) = SearchMode.fromOrdinal(prefs(ctx).getInt(KEY_SEARCH_MODE, SearchMode.TEXT.ordinal))
        fun setSearchMode(ctx: Context, mode: SearchMode) = prefs(ctx).edit().putInt(KEY_SEARCH_MODE, mode.ordinal).apply()

        // ---- Theme helpers ----

        /** The settings a car screen only reads while it is created: it starts over when they change. */
        fun creationSettings(ctx: Context): Any = oled(ctx) to appSwitcher(ctx)

        /** Call before `super.onCreate` in car screens. */
        fun applyTheme(activity: android.app.Activity) {
            if (oled(activity)) activity.setTheme(R.style.Theme_TestAuto_Car_Oled)
        }
    }
}
