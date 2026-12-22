package de.marcely.testauto.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import androidx.appcompat.app.AppCompatDelegate
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.max
import de.marcely.testauto.R
import de.marcely.testauto.apps.AppDensity
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.apps.Shortcuts
import de.marcely.testauto.apps.SwitcherLists
import de.marcely.testauto.install.AndroidAutoInstaller
import de.marcely.testauto.session.CarSession
import de.marcely.testauto.session.CarSwitch
import de.marcely.testauto.session.Navigation
import de.marcely.testauto.setup.AppPatches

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
    recentSlot: String? = "media",
    /** The screen is shown inside another one, which has the rail already. */
    private val hidden: Boolean = false,
    /** [currentPackage] is shown as an Android app, not through its car screen. */
    private val currentIsAndroidApp: Boolean = false,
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

    private val scrim: View = root.findViewById(R.id.launcher_scrim)
    private val sheet: SwipeDismissLayout = root.findViewById(R.id.launcher_sheet)

    /** False again as soon as the drawer starts to leave. */
    var isLauncherShowing = false
        private set

    init {
        launcherButton.setOnClickListener { if (isLauncherShowing) hideLauncher() else showLauncher(mediaOnly = false) }
        scrim.setOnClickListener { hideLauncher() }
        sheet.canDismiss = { isLauncherShowing }
        sheet.onDismiss = {
            isLauncherShowing = false
            launcherButton.isSelected = false
            scrim.animate().alpha(0f).setDuration(SHEET_OUT_MS).start()
            sheet.flingAway(sheet) { if (!isLauncherShowing) resetLauncher() }
        }
        root.findViewById<View>(R.id.rail_mic).apply {
            isVisible = onMic != null
            setOnClickListener { hideLauncher(); onMic?.invoke() }
        }
        grid.layoutManager = GridLayoutManager(activity, 4)
        grid.adapter = LauncherAdapter()
        grid.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) {
                val cell = (128 * v.resources.displayMetrics.density).toInt()
                val span = max(3, (v.width - v.paddingLeft - v.paddingRight) / cell)
                // Changing it inside this layout pass would not take effect until the next one.
                v.post { (grid.layoutManager as GridLayoutManager).spanCount = span }
            }
        }
        if (recentSlot != null) Recents.mark(activity, recentSlot, currentPackage)
        if (activity.intent?.getBooleanExtra(CarSession.EXTRA_SHOW_LAUNCHER, false) == true) {
            activity.intent.removeExtra(CarSession.EXTRA_SHOW_LAUNCHER)
            root.post { showLauncher(mediaOnly = false, everyList = true) }
        }
        // The sidebar can be switched off in the settings; the launcher stays reachable via the app icon.
        root.findViewById<View>(R.id.rail).isVisible = !hidden && Settings.showRail(activity)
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
        frameAppArea()
    }

    /**
     * How the app's area meets the screen, the same on every car screen. Beside the sidebar its
     * corners are rounded off in the sidebar's black, as Android Auto sets its panel off from
     * its rail. Without the sidebar there is no black at all. Along the sides there never is:
     * whatever the area doesn't reach (room kept for system bars or a camera cutout) has the
     * panel's own colour.
     */
    private fun frameAppArea() {
        val screen = rootLayout ?: return
        val panel = android.util.TypedValue()
        activity.theme.resolveAttribute(R.attr.carPanelColor, panel, true)
        screen.setBackgroundColor(panel.data)
        (screen.parent as? ScaledLayout)?.setBackgroundColor(panel.data)
        val area = (0 until screen.childCount).map(screen::getChildAt).firstOrNull { it !== railView } ?: return
        // The corners are the mask's alone: nothing else rounds the area, in any state.
        area.clipToOutline = false
        area.foreground = if (!railView.isVisible) null
        else CornerMask(activity.resources.getDimension(R.dimen.panel_radius), activity.getColor(R.color.car_rail))
    }

    /** Re-reads installed apps and the recents; call from onStart. */
    fun refresh() {
        // Settings may have changed while this screen was in the background.
        railView.isVisible = !hidden && Settings.showRail(activity)
        frameAppArea()
        launcherButton.isVisible = Settings.appSwitcher(activity)
        // What was found last shows at once. Looking again goes through every installed app,
        // which holds up a screen for long: not on the main thread.
        if (apps.isEmpty() && found.isNotEmpty()) apps = found
        bindRailApps()
        val context = activity.applicationContext
        ArtLoader.background {
            // The Android apps last: where an app is both, the rail means its car screen.
            // A game can be both listed for the car and added by hand: once is enough.
            val now = (MediaApp.discover(context) + MediaApp.androidApps(context)).distinctBy { it.shortcutId }
            activity.runOnUiThread {
                found = now
                if (activity.isDestroyed || now == apps) return@runOnUiThread
                apps = now
                bindRailApps()
                if (isLauncherShowing) listApps()
            }
        }
    }

    /** Takes over the settings that concern the rail and the launcher; see [LiveSettings]. */
    fun onSettingsChanged() {
        refresh()
        if (isLauncherShowing) {
            if (picking != null || Settings.appSwitcher(activity)) listApps() else hideLauncher()
        }
    }

    private var showingMediaOnly = false
    /** The drawer is not switching from this screen's app: it offers the apps of every list. */
    private var showingEveryList = false
    private var drawerTitle = 0

    /** The drawer asking for one of [apps] rather than switching to one. */
    private class Pick(val apps: List<MediaApp>, val onPick: (MediaApp) -> Unit)

    private var picking: Pick? = null

    private fun listApps() {
        picking?.let {
            shown = it.apps
            grid.adapter?.notifyDataSetChanged()
            return
        }
        val lists = SwitcherLists.inUse(activity)
        if (lists.isEmpty()) {
            val added = Settings.androidApps(activity)
            // All apps are together, so asking for a source still offers navigation and the added
            // Android apps: without the rail, a media screen has no other way to them. Messengers
            // and games nobody added stay out of it.
            shown = if (!showingMediaOnly) apps
            else apps.filter { if (it.android) it.packageName in added else !it.messaging }
        } else {
            // The user said what belongs together: all of this app's list, whatever its kind.
            // From an app that is in none, and as nothing was picked yet, every listed app.
            val address = activity.intent?.data?.takeIf { it.scheme == "testauto" }
            val own = if (showingEveryList || address == null) null else SwitcherLists.ofScreen(lists, address)
            // Several lists come one after the other, each in its own order.
            shown = (own?.let(::listOf) ?: lists).flatMap { SwitcherLists.arrange(it, apps) }.distinctBy { it.shortcutId }
            // With more than one list, the drawer says which one this is, if the user named it.
            if (own != null && lists.size > 1 && !SwitcherLists.hasDefaultName(activity, own)) {
                launcherTitle?.text = own.name
            } else {
                launcherTitle?.setText(drawerTitle)
            }
        }
        // The app on screen is no place to switch to. With nothing picked yet, none counts as open.
        if (!showingEveryList) shown = shown.filterNot(::isOpen)
        grid.adapter?.notifyDataSetChanged()
    }

    fun showLauncher(mediaOnly: Boolean, everyList: Boolean = false) {
        if (!Settings.appSwitcher(activity)) return
        picking = null
        refresh()
        showingMediaOnly = mediaOnly
        showingEveryList = everyList
        launcherButton.isSelected = true
        raise(if (everyList) R.string.apps else R.string.other_apps)
    }

    /**
     * The drawer with just [choices], under [title]: [onPick] gets the one tapped. Closing it
     * chooses nothing. Also there with the app switcher switched off.
     */
    fun pickApp(title: Int, choices: List<MediaApp>, onPick: (MediaApp) -> Unit) {
        picking = Pick(choices, onPick)
        launcherButton.isSelected = false
        raise(title)
    }

    private fun raise(title: Int) {
        drawerTitle = title
        launcherTitle?.setText(title)
        listApps()
        if (isLauncherShowing) return
        isLauncherShowing = true
        grid.scrollToPosition(0)
        scrim.animate().cancel()
        sheet.animate().cancel()
        if (launcher.isVisible) {
            // Caught on its way out: back up from where it is.
            slideIn()
            return
        }
        launcher.isVisible = true
        scrim.alpha = 0f
        sheet.alpha = 1f
        // Its height is only known once it is laid out.
        sheet.doOnPreDraw {
            if (!isLauncherShowing) return@doOnPreDraw
            sheet.translationY = sheet.height.toFloat()
            slideIn()
        }
    }

    private fun slideIn() {
        scrim.animate().alpha(1f).setDuration(SHEET_IN_MS).withEndAction(null).start()
        sheet.animate().translationY(0f).alpha(1f).setDuration(SHEET_IN_MS)
            .setInterpolator(android.view.animation.PathInterpolator(0.05f, 0.7f, 0.1f, 1f))
            .withEndAction(null).start()
    }

    fun hideLauncher() {
        launcherButton.isSelected = false
        if (!isLauncherShowing) return
        isLauncherShowing = false
        scrim.animate().cancel()
        sheet.animate().cancel()
        scrim.animate().alpha(0f).setDuration(SHEET_OUT_MS).start()
        sheet.animate().translationY(sheet.height.toFloat()).setDuration(SHEET_OUT_MS)
            .setInterpolator(android.view.animation.AccelerateInterpolator())
            .withEndAction { resetLauncher() }.start()
    }

    private fun resetLauncher() {
        launcher.isVisible = false
        sheet.translationY = 0f
        sheet.alpha = 1f
    }

    private fun bindRailApps() {
        railApps.removeAllViews()
        val size = activity.resources.getDimensionPixelSize(R.dimen.rail_app)
        val icon = (size * 0.72f).toInt()
        val firstMaps = apps.firstOrNull { it.projection }?.packageName ?: MediaApp.MAPS_PACKAGE
        for ((slot, pkg) in Recents.get(activity, currentPackage, firstMaps)) {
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
                ArtLoader.appIcon(this, app.packageName, icon)
            }, FrameLayout.LayoutParams(icon, icon, android.view.Gravity.CENTER))
            val portrait = railApps.orientation == LinearLayout.HORIZONTAL
            railApps.addView(cell, LinearLayout.LayoutParams(size, size).apply { if (portrait) marginStart = size / 7 else topMargin = size / 7 })
        }
    }

    private fun isOpen(app: MediaApp) = app.packageName == currentPackage && app.android == currentIsAndroidApp

    /** Switches to [app]'s car screen. */
    fun open(app: MediaApp) {
        hideLauncher()
        // What the window this screen was opened in shows from now on.
        val entry = CarSession.entryOf(activity.intent)
        entry?.let { CarSession.choose(activity, it, app) }
        if (isOpen(app)) return
        try {
            val intent = Shortcuts.launchIntent(activity, app)
            entry?.let { intent.putExtra(CarSession.EXTRA_ENTRY, it) }
            CarSwitch.go(activity, intent)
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
            ArtLoader.appIcon(v.findViewById<SquareImageView>(R.id.launcher_icon), app.packageName, size)
            v.findViewById<TextView>(R.id.launcher_label).text = app.label
            v.setOnClickListener {
                val pick = picking
                if (pick == null) open(app)
                // Not on its way out, where a second tap would choose again.
                else if (isLauncherShowing) {
                    hideLauncher()
                    pick.onPick(app)
                }
            }
        }
    }

    companion object {
        /** The apps as last found, for the next screen to start with. */
        private var found: List<MediaApp> = emptyList()
        private const val ARROW_TAG = "switcher_arrow"
        private const val SHEET_IN_MS = 280L
        private const val SHEET_OUT_MS = 200L

        /**
         * The app's icon in a screen's top bar: [button] holds a round icon [iconSize] pixels
         * wide. With the app switcher on, a tap on it runs [open] and an arrow says so.
         */
        fun bindAppButton(button: FrameLayout, iconSize: Int, open: () -> Unit) {
            // Called again when the setting changes: the arrow of before goes first.
            button.findViewWithTag<View>(ARROW_TAG)?.let(button::removeView)
            if (!Settings.switcherHere(button.context)) {
                button.setOnClickListener(null)
                button.isClickable = false
                button.background = null
                return
            }
            if (button.background == null) button.background = button.context.getDrawable(R.drawable.bg_round_button)
            button.contentDescription = button.context.getString(R.string.switch_source)
            button.setOnClickListener { open() }
            addSwitcherArrow(button, iconSize)
        }

        /**
         * Marks an app icon that opens the switcher with a small arrow sitting on the rim of the
         * round icon, which is [iconSize] pixels wide and centred in [button].
         */
        private fun addSwitcherArrow(button: FrameLayout, iconSize: Int) {
            val size = (14 * button.resources.displayMetrics.density).toInt()
            button.addView(android.widget.ImageView(button.context).apply {
                tag = ARROW_TAG
                setImageResource(R.drawable.ic_arrow_drop_down)
                imageTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.car_text2))
                setBackgroundResource(R.drawable.bg_switcher_badge)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                // The rim at 45 degrees, down and to the right.
                translationX = iconSize / 2f * 0.72f
                translationY = iconSize / 2f * 0.72f
            }, FrameLayout.LayoutParams(size, size, android.view.Gravity.CENTER))
        }
    }

    /** The rail shows the last-used navigation app and the last-used media app, like Android Auto. */
    object Recents {
        private const val PREFS = "car_rail"

        fun mark(ctx: Context, slot: String, pkg: String) {
            prefs(ctx).edit().putString(slot, pkg).apply()
        }

        /** [defaultNav] stands in the navigation slot until one has been used. */
        fun get(ctx: Context, current: String, defaultNav: String): List<Pair<String, String>> {
            val p = prefs(ctx)
            val nav = p.getString("nav", null) ?: defaultNav
            val media = p.getString("media", null)
            return listOfNotNull("nav" to nav, media?.let { "media" to it }).ifEmpty { listOf("media" to current) }
        }

        private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** User settings for the car screens. */
    object Settings {
        private const val PREFS = "car_settings"

        private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        /** Where the settings are kept, for watching them ([LiveSettings]). */
        fun preferences(ctx: Context): android.content.SharedPreferences = prefs(ctx)

        // ---- Android Auto source ----

        /** What makes apps accept this app as their car. */
        enum class AaMode {
            /** Our module (:aahook) makes apps believe Android Auto is installed and is this app. */
            SPOOF,
            /** The real Android Auto app is installed on the phone. */
            REAL
        }

        const val KEY_AA_MODE = "aa_mode"
        /** Until the user chooses: the real Android Auto where it is installed, else the spoof. */
        fun aaMode(ctx: Context): AaMode =
            prefs(ctx).getString(KEY_AA_MODE, null)?.let { name -> AaMode.entries.find { it.name == name } }
                ?: if (AndroidAutoInstaller.isInstalled(ctx)) AaMode.REAL else AaMode.SPOOF
        fun setAaMode(ctx: Context, mode: AaMode) = prefs(ctx).edit().putString(KEY_AA_MODE, mode.name).apply()

        // ---- General settings ----

        const val KEY_RAIL = "show_rail"
        fun showRail(ctx: Context) = prefs(ctx).getBoolean(KEY_RAIL, false)
        fun setShowRail(ctx: Context, show: Boolean) = prefs(ctx).edit().putBoolean(KEY_RAIL, show).apply()


        const val KEY_SWITCHER = "app_switcher"
        /**
         * The app switcher (launcher / source switcher) inside mirrored apps. The universal app
         * is nothing without it, so its screens always have it.
         */
        fun appSwitcher(ctx: Context) = prefs(ctx).getBoolean(KEY_SWITCHER, true) ||
            ctx is Activity && CarSession.entryOf(ctx.intent) == CarSession.UNIVERSAL
        fun setAppSwitcher(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_SWITCHER, on).apply()

        /**
         * Whether the car screen [ctx] belongs to offers the switcher on its app's icon and name:
         * once there are [SwitcherLists], only the screens of apps in one do. Without the rail
         * that is the universal app's one way to another app, which its screens therefore keep.
         */
        fun switcherHere(ctx: Context): Boolean {
            if (!appSwitcher(ctx)) return false
            val activity = generateSequence(ctx) { (it as? ContextWrapper)?.baseContext }
                .filterIsInstance<Activity>().firstOrNull() ?: return true
            if (CarSession.entryOf(activity.intent) == CarSession.UNIVERSAL && !showRail(activity)) return true
            // The screen's own address says which app it shows.
            val address = activity.intent?.data?.takeIf { it.scheme == "testauto" } ?: return true
            val lists = SwitcherLists.inUse(activity)
            return lists.isEmpty() || SwitcherLists.ofScreen(lists, address) != null
        }

        private const val KEY_UPDATE_CHECK = "update_check_on_open"
        /** Ask GitHub for a newer release when the user opens the app. */
        fun updateCheckOnOpen(ctx: Context) = prefs(ctx).getBoolean(KEY_UPDATE_CHECK, true)
        fun setUpdateCheckOnOpen(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_UPDATE_CHECK, on).apply()

        private const val KEY_FOLLOW_PLAYBACK = "follow_playback"
        /** The universal app changes to the media app that starts playing ([PlaybackFollower]). */
        fun followPlayback(ctx: Context) = prefs(ctx).getBoolean(KEY_FOLLOW_PLAYBACK, true)
        fun setFollowPlayback(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_FOLLOW_PLAYBACK, on).apply()

        const val KEY_ANDROID_APPS_ENABLED = "android_apps_enabled"
        const val KEY_ANDROID_APPS = "android_apps"
        /** The packages of the ordinary Android apps the user added to the app switcher. */
        fun androidApps(ctx: Context): Set<String> =
            // Switched off by the setting there once was for it, the choice made then doesn't count.
            if (!prefs(ctx).getBoolean(KEY_ANDROID_APPS_ENABLED, false)) emptySet()
            else prefs(ctx).getStringSet(KEY_ANDROID_APPS, null).orEmpty()
        fun setAndroidApps(ctx: Context, packages: Set<String>) = prefs(ctx).edit()
            .putBoolean(KEY_ANDROID_APPS_ENABLED, true).putStringSet(KEY_ANDROID_APPS, packages).apply()

        private const val KEY_ANDROID_APP_DENSITY = "android_app_density:"
        /** The setting holding [pkg]'s density, as [LiveSettings] reports it. */
        fun androidAppDensityKey(pkg: String) = KEY_ANDROID_APP_DENSITY + pkg
        fun androidAppDensity(ctx: Context, pkg: String): AppDensity =
            AppDensity.decode(prefs(ctx).getString(androidAppDensityKey(pkg), null))
        fun setAndroidAppDensity(ctx: Context, pkg: String, density: AppDensity) =
            prefs(ctx).edit().apply {
                if (density == AppDensity.DEFAULT) remove(androidAppDensityKey(pkg))
                else putString(androidAppDensityKey(pkg), density.encode())
            }.apply()

        private const val KEY_NAVIGATION_APP = "navigation_app"
        /** The package of the standard navigation app ([Navigation]); null to ask when needed. */
        fun navigationApp(ctx: Context): String? = prefs(ctx).getString(KEY_NAVIGATION_APP, null)
        fun setNavigationApp(ctx: Context, pkg: String?) = prefs(ctx).edit().apply {
            if (pkg == null) remove(KEY_NAVIGATION_APP) else putString(KEY_NAVIGATION_APP, pkg)
        }.apply()

        private const val KEY_VOICE_COMMANDS = "voice_commands_to_car"
        /** What a voice assistant asks of an app is done by that app's car screen on show. */
        fun voiceCommandsToCar(ctx: Context) = prefs(ctx).getBoolean(KEY_VOICE_COMMANDS, true)
        fun setVoiceCommandsToCar(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_VOICE_COMMANDS, on).apply()

        private const val KEY_VOICE_ASSISTANTS = "voice_assistants"
        /** Apps the user counts as voice assistants besides those that say so themselves. */
        fun addedAssistants(ctx: Context): Set<String> = prefs(ctx).getStringSet(KEY_VOICE_ASSISTANTS, null).orEmpty()
        fun setAddedAssistants(ctx: Context, packages: Set<String>) =
            prefs(ctx).edit().putStringSet(KEY_VOICE_ASSISTANTS, packages).apply()

        const val KEY_TEMPLATED_MEDIA = "templated_media"
        /** Use a media app's own templated car screens (as newer Android Auto does) instead of its library. */
        fun templatedMedia(ctx: Context) = prefs(ctx).getBoolean(KEY_TEMPLATED_MEDIA, true)
        fun setTemplatedMedia(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_TEMPLATED_MEDIA, on).apply()

        const val KEY_CAR_ICON = "car_icon_badge"
        /** The small car in the corner of the car apps' icons (launcher shortcuts and the app list). */
        fun carIconBadge(ctx: Context) = prefs(ctx).getBoolean(KEY_CAR_ICON, true)
        fun setCarIconBadge(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_CAR_ICON, on).apply()

        // ---- App patches ----

        /**
         * Changes made to other apps (or to how they are shown) that could break them. On unless
         * the user turns them off. [inModule] ones are made by the Xposed module inside those apps,
         * which learns of the choice through [AppPatches]. The module asks the Maps car screen
         * itself about the ones for its buttons, so those don't count as [inModule].
         */
        enum class Patch(val key: String, val inModule: Boolean, val byDefault: Boolean = true) {
            MAPS_FPS("maps_high_fps", true),
            MAPS_SWITCHER("maps_app_switcher", false),
            MAPS_MOVE_BUTTONS("maps_move_buttons", false, byDefault = false),
            MORPHE_BUTTONS("morphe_maps_buttons", true),
            FYT_ADAPTIVE_RATIO("fyt_adaptive_ratio", false),
            FYT_BIGGER_UI("fyt_bigger_ui", true),
            FYT_BT_DEVICES("fyt_bt_device_setting", true),
            FYT_PHONE_LAYOUT("fyt_phone_layout", true),
        }

        private fun patchKey(patch: Patch) = "patch_" + patch.key
        /** The settings holding the patches, as [LiveSettings] reports them. */
        val PATCH_KEYS: Set<String> by lazy { Patch.entries.mapTo(HashSet()) { patchKey(it) } }
        fun patchEnabled(ctx: Context, patch: Patch) = prefs(ctx).getBoolean(patchKey(patch), patch.byDefault)
        fun setPatchEnabled(ctx: Context, patch: Patch, on: Boolean) {
            prefs(ctx).edit().putBoolean(patchKey(patch), on).apply()
            AppPatches.publish(ctx)
        }

        /**
         * The buttons of Maps' car screen the user can put in order. [Patch.MAPS_MOVE_BUTTONS]
         * takes the [removable] ones off, each until unticked; the switcher has a patch of its own.
         */
        enum class MapsButton(val key: String, val label: Int, val removable: Boolean = true) {
            VOLUME("volume", R.string.maps_button_volume),
            COMPASS("compass", R.string.maps_button_compass),
            REPORT("report", R.string.maps_button_report),
            SWITCHER("switcher", R.string.maps_button_switcher, removable = false),
        }

        private fun mapsButtonKey(button: MapsButton) = "maps_remove_" + button.key
        fun mapsButtonRemoved(ctx: Context, button: MapsButton) = prefs(ctx).getBoolean(mapsButtonKey(button), true)
        fun setMapsButtonRemoved(ctx: Context, button: MapsButton, removed: Boolean) =
            prefs(ctx).edit().putBoolean(mapsButtonKey(button), removed).apply()

        private const val KEY_MAPS_BUTTON_ORDER = "maps_button_order"
        /** All of [MapsButton], from the top. Not chosen: as Maps has them, and ours below. */
        fun mapsButtonOrder(ctx: Context): List<MapsButton> {
            val saved = prefs(ctx).getString(KEY_MAPS_BUTTON_ORDER, "").orEmpty().split(',')
                .mapNotNull { key -> MapsButton.entries.find { it.key == key } }
            return (saved + MapsButton.entries).distinct()
        }
        fun setMapsButtonOrder(ctx: Context, order: List<MapsButton>) =
            prefs(ctx).edit().putString(KEY_MAPS_BUTTON_ORDER, order.joinToString(",") { it.key }).apply()

        // ---- UI / appearance settings (mirrored AA apps) ----

        const val KEY_VOICE_STYLE = "voice_android_auto_style"
        /** Listening shown and heard as in Android Auto; off, the recognizer's own screen. */
        fun voiceStyle(ctx: Context) = prefs(ctx).getBoolean(KEY_VOICE_STYLE, true)
        fun setVoiceStyle(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_VOICE_STYLE, on).apply()

        private const val KEY_REGISTER_ASSISTANT = "register_assistant"
        /** This app is the phone's digital assistant, and answers in Android Auto's style. */
        fun registerAssistant(ctx: Context) = prefs(ctx).getBoolean(KEY_REGISTER_ASSISTANT, true)
        fun setRegisterAssistant(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_REGISTER_ASSISTANT, on).apply()

        private const val KEY_GOOGLE_APP = "assistant_google_app"
        /** The Google app the assistant runs in (a patched copy, say); null: chosen by itself. */
        fun googleApp(ctx: Context): String? = prefs(ctx).getString(KEY_GOOGLE_APP, null)
        fun setGoogleApp(ctx: Context, pkg: String?) = prefs(ctx).edit().putString(KEY_GOOGLE_APP, pkg).apply()

        private const val KEY_HOTWORD = "assistant_hotword"
        /** "Hey Google" opens this app's car style assistant instead of the Google app's own. */
        fun hotwordCarStyle(ctx: Context) = prefs(ctx).getBoolean(KEY_HOTWORD, false)
        fun setHotwordCarStyle(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_HOTWORD, on).apply()

        private const val KEY_HEAD_UNIT = "assistant_head_unit"
        /** What the assistant does goes through the head unit's own parts (its Bluetooth phone). */
        fun headUnitSupport(ctx: Context) = registerAssistant(ctx) && prefs(ctx).getBoolean(KEY_HEAD_UNIT, true)
        fun headUnitSupportChosen(ctx: Context) = prefs(ctx).getBoolean(KEY_HEAD_UNIT, true)
        fun setHeadUnitSupport(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_HEAD_UNIT, on).apply()

        private const val KEY_PHONE_ACTIONS = "assistant_phone_actions"
        /** The assistant may set alarms and timers and send text messages ([PhoneActions]). */
        fun phoneActions(ctx: Context) = prefs(ctx).getBoolean(KEY_PHONE_ACTIONS, true)
        fun setPhoneActions(ctx: Context, on: Boolean) {
            prefs(ctx).edit().putBoolean(KEY_PHONE_ACTIONS, on).apply()
            updateClock(ctx)
        }
        private fun updateClock(ctx: Context) =
            Thread { de.marcely.testauto.assistant.actions.ClockActivity.update(ctx.applicationContext) }.start()

        private const val KEY_PHONE_ACTIONS_NOTICE = "assistant_phone_actions_notice"
        /** A toast when the phone has carried one out; failures always show. */
        fun phoneActionsNotice(ctx: Context) = prefs(ctx).getBoolean(KEY_PHONE_ACTIONS_NOTICE, true)
        fun setPhoneActionsNotice(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_PHONE_ACTIONS_NOTICE, on).apply()

        private const val KEY_PHONE_ACTIONS_TARGET = "assistant_phone_actions_target"
        /**
         * Where they are carried out. Not chosen: on a head unit, the phone (it has neither the
         * SIM nor the alarms), anywhere else this device.
         */
        fun phoneActionsTarget(ctx: Context): de.marcely.testauto.assistant.actions.PhoneActions.Target {
            val saved = prefs(ctx).getString(KEY_PHONE_ACTIONS_TARGET, null)
            de.marcely.testauto.assistant.actions.PhoneActions.Target.entries.firstOrNull { it.name == saved }?.let { return it }
            return if (de.marcely.testauto.headunit.HeadUnits.current(ctx) != null) de.marcely.testauto.assistant.actions.PhoneActions.Target.PHONE
            else de.marcely.testauto.assistant.actions.PhoneActions.Target.THIS_DEVICE
        }
        fun setPhoneActionsTarget(ctx: Context, target: de.marcely.testauto.assistant.actions.PhoneActions.Target) {
            prefs(ctx).edit().putString(KEY_PHONE_ACTIONS_TARGET, target.name).apply()
            updateClock(ctx)
        }

        private const val KEY_VOICE_LANGUAGES = "voice_languages"
        /**
         * The languages listening understands, as tags (the first is the expected one). Empty:
         * not chosen, so the phone's own languages, and English.
         */
        fun voiceLanguages(ctx: Context): List<String> =
            prefs(ctx).getString(KEY_VOICE_LANGUAGES, "").orEmpty().split(',').filter { it.isNotBlank() }
        fun setVoiceLanguages(ctx: Context, tags: List<String>) =
            prefs(ctx).edit().putString(KEY_VOICE_LANGUAGES, tags.joinToString(",")).apply()

        const val KEY_OLED = "oled_black"
        /** OLED option: pure black app areas instead of Android Auto's grey panel. */
        fun oled(ctx: Context) = prefs(ctx).getBoolean(KEY_OLED, false)
        fun setOled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_OLED, on).apply()

        const val KEY_TABS_ICONS_ONLY = "tabs_icons_only"
        /** Show only icons (no text labels) in the tab bar of mirrored AA apps. */
        fun tabsIconsOnly(ctx: Context) = prefs(ctx).getBoolean(KEY_TABS_ICONS_ONLY, false)
        fun setTabsIconsOnly(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_TABS_ICONS_ONLY, on).apply()

        /** Where the tab bar of mirrored AA apps sits while the screen is upright. */
        enum class TabPosition { BOTTOM, TOP }

        const val KEY_TAB_POSITION = "portrait_tab_position"
        fun tabPosition(ctx: Context): TabPosition =
            prefs(ctx).getString(KEY_TAB_POSITION, null)?.let { name -> TabPosition.entries.find { it.name == name } }
                ?: TabPosition.BOTTOM
        fun setTabPosition(ctx: Context, position: TabPosition) =
            prefs(ctx).edit().putString(KEY_TAB_POSITION, position.name).apply()
        /** Whether the tab bar belongs at the bottom as [ctx]'s screen is now. Landscape: never. */
        fun tabsAtBottom(ctx: Context) = tabPosition(ctx) == TabPosition.BOTTOM &&
            ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT

        const val KEY_SETTINGS_TAB = "show_settings_tab"
        /** The way to an app's own settings that we add to its tabs (or under "More"). */
        fun showSettingsTab(ctx: Context) = prefs(ctx).getBoolean(KEY_SETTINGS_TAB, true)
        fun setShowSettingsTab(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_SETTINGS_TAB, on).apply()

        const val KEY_SHOW_APP_TITLE = "show_app_title"
        /** Show the app name as the toolbar title when on the root page (no tabs). */
        fun showAppTitle(ctx: Context) = prefs(ctx).getBoolean(KEY_SHOW_APP_TITLE, true)
        fun setShowAppTitle(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_SHOW_APP_TITLE, on).apply()

        const val KEY_SHOW_AZ_BUTTON = "show_az_button"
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
        fun searchMode(ctx: Context) = SearchMode.fromOrdinal(prefs(ctx).getInt(KEY_SEARCH_MODE, SearchMode.VOICE.ordinal))
        fun setSearchMode(ctx: Context, mode: SearchMode) = prefs(ctx).edit().putInt(KEY_SEARCH_MODE, mode.ordinal).apply()

        /** Light or dark for the phone screens and Maps; the other car screens are always dark. */
        enum class AppTheme(val nightMode: Int) {
            SYSTEM(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM),
            LIGHT(AppCompatDelegate.MODE_NIGHT_NO),
            DARK(AppCompatDelegate.MODE_NIGHT_YES),
        }

        private const val KEY_APP_THEME = "app_theme"
        fun appTheme(ctx: Context): AppTheme =
            prefs(ctx).getString(KEY_APP_THEME, null)?.let { name -> AppTheme.entries.find { it.name == name } }
                ?: AppTheme.SYSTEM
        fun setAppTheme(ctx: Context, theme: AppTheme) {
            prefs(ctx).edit().putString(KEY_APP_THEME, theme.name).apply()
            AppCompatDelegate.setDefaultNightMode(theme.nightMode)
        }

        /** Whether the theme setting currently means dark. */
        fun isNight(ctx: Context): Boolean = when (appTheme(ctx)) {
            AppTheme.LIGHT -> false
            AppTheme.DARK -> true
            // The application's configuration is the phone's own: the setting overrides activities'.
            AppTheme.SYSTEM -> ctx.applicationContext.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        }

        // ---- Theme helpers ----

        /** The settings a car screen only reads while it is created: it starts over when they change. */
        val CREATION_KEYS = setOf(KEY_OLED, KEY_SWITCHER, SwitcherLists.KEY, KEY_ANDROID_APPS, KEY_ANDROID_APPS_ENABLED)

        /** Call before `super.onCreate` in car screens. */
        fun applyTheme(activity: android.app.Activity) {
            if (oled(activity)) activity.setTheme(R.style.Theme_TestAuto_Car_Oled)
        }
    }
}
