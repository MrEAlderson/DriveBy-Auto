package de.marcely.testauto

import de.marcely.testauto.voice.CarScreen
import android.util.TypedValue
import android.app.ActivityManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognizerIntent
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaBrowserCompat.MediaItem
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import de.marcely.testauto.carapp.CarAppActivity
import de.marcely.testauto.virtualdisplay.EmbeddedScreen
import de.marcely.testauto.virtualdisplay.LaunchTarget
import de.marcely.testauto.media.BrowseAdapter.Companion.number
import kotlin.math.max
import de.marcely.testauto.apps.AppIdentity
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.apps.Shortcuts
import de.marcely.testauto.media.BrowseAdapter
import de.marcely.testauto.media.EqualizerView
import de.marcely.testauto.media.MediaAccent
import de.marcely.testauto.media.MediaConnection
import de.marcely.testauto.media.MediaKeys
import de.marcely.testauto.media.PlaybackPanel
import de.marcely.testauto.session.CarSession
import de.marcely.testauto.setup.SetupGateActivity
import de.marcely.testauto.setup.SetupProblem
import de.marcely.testauto.ui.ArtLoader
import de.marcely.testauto.ui.BackArrow
import de.marcely.testauto.ui.CarBanner
import de.marcely.testauto.ui.CarMotion
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.ui.CarScale
import de.marcely.testauto.ui.CarSearch
import de.marcely.testauto.ui.CarTabs
import de.marcely.testauto.ui.LiveSettings
import de.marcely.testauto.ui.LoadingRows
import de.marcely.testauto.ui.SkeletonDrawable
import de.marcely.testauto.ui.StartupSplash
import de.marcely.testauto.ui.SwipeDismissLayout
import de.marcely.testauto.ui.switchForm
import de.marcely.testauto.util.startSafely
import de.marcely.testauto.util.sendFromScreen

/**
 * Android Auto media screen for one media app. Which app is decided purely by the launch intent,
 * so a single activity class serves every shortcut; each runs in its own document task.
 *
 * Mirrors Android Auto's media behaviour: opens into the playback view when the app is already
 * playing, root browsable children become toolbar tabs, picking something to play switches to the
 * playback view, custom actions fill the skip slots unless the app reserves them, and a
 * STATE_ERROR takes over the whole app area with the app's resolution action.
 */
class CarActivity : AppCompatActivity(), MediaConnection.Listener, CarScreen {

    private data class Page(val id: String, val title: CharSequence, val style: BrowseAdapter.Companion.Style)

    private enum class Mode { BROWSE, SEARCH, QUEUE }

    private lateinit var app: MediaApp
    private lateinit var conn: MediaConnection
    private lateinit var rail: CarRail
    /** Other activities (an app's settings, signing in) shown as a screen of this one. */
    private lateinit var embedded: EmbeddedScreen
    /** [embedded] is showing the app's settings, whose tab is then the selected one. */
    private var settingsOpen = false

    // Browse state
    private var rootId: String? = null
    private var rootStyle = BrowseAdapter.Companion.Style(1, 1)
    private var tabs: List<MediaItem> = emptyList()
    /** Android Auto's own "More" tab: leftover root items plus the app's settings entry. */
    private var hasMoreTab = false
    private var overflow: List<MediaItem> = emptyList()
    private var settingsIntent: PendingIntent? = null
    private var selectedTab = 0
    private val stack = ArrayDeque<Page>()
    private var subscribedId: String? = null
    /** Last children of the root, so returning to a flat root renders without waiting. */
    private var rootChildren: List<MediaItem>? = null
    /** Pages seen before, shown at once when returned to while the app is asked again. */
    private val pages = object : LinkedHashMap<String, List<MediaItem>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MediaItem>>?) = size > KEPT_PAGES
    }
    private val scrollStates = HashMap<String, android.os.Parcelable>()
    /**
     * A list with the entries of one page. Those of browse pages are kept, hidden: returning to
     * one only has to bring it back, with its rows built and its scroll position as it was.
     */
    private class PageList(val view: RecyclerView, val adapter: BrowseAdapter, val grid: GridLayoutManager) {
        /** The browse page whose rows these are, if they are one. */
        var page: String? = null
        val animator = androidx.recyclerview.widget.DefaultItemAnimator().apply {
            addDuration = REFRESH_FADE_MS
            removeDuration = REFRESH_FADE_MS
            moveDuration = REFRESH_FADE_MS
            changeDuration = REFRESH_FADE_MS
        }
    }

    /** The list on screen (or on its way there). */
    private lateinit var list: PageList
    private val keptLists = object : LinkedHashMap<String, PageList>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PageList>): Boolean {
            if (size <= KEPT_LISTS) return false
            if (eldest.value !== list) contentHost.removeView(eldest.value.view)
            return true
        }
    }
    private val content: RecyclerView get() = list.view
    private val adapter: BrowseAdapter get() = list.adapter
    private val grid: GridLayoutManager get() = list.grid
    /** The browse page whose rows are in the list, if it is one. */
    private var shownPage: String?
        get() = list.page
        set(value) { list.page = value }
    /** One list's entries taking over from another's. */
    private lateinit var swap: CarMotion.Swap
    /** Tabs being fetched ahead of their first visit. */
    private val prefetching = HashSet<String>()
    private var mode = Mode.BROWSE
        set(value) {
            val left = field == Mode.QUEUE && value != Mode.QUEUE
            field = value
            if (left) dropQueueSheet()
            // The queue is shown on the browse page: embedded settings step aside meanwhile.
            if (settingsOpen) embedded.isHidden = value == Mode.QUEUE
        }
    /**
     * Search, its results and the jump-to-letter list are sheets over the page they came from,
     * which shows behind them as they come and go: as a picture of it, in [underlay].
     */
    private lateinit var underlay: ImageView
    private var underSearchBar: android.graphics.Bitmap? = null
    private var underResults: android.graphics.Bitmap? = null
    private var underSorted: android.graphics.Bitmap? = null
    private var sheetClosing = false
    /** The letter keys are up; false again as soon as they start to leave. */
    private var pickingLetter = false
    /** Lists change without a transition of their own: a sheet is moving over them. */
    private var instantSwitch = false
    private enum class Drag { LETTERS, SEARCH, QUEUE, SORTED, RESULTS }
    /** The queue is a sheet over the playback view: it is on its way up, or down. */
    private var queueRising = false
    private var queueClosing = false
    private var searchSupported = false
    /** The submitted query whose results are showing (Mode.SEARCH) and those results. */
    private var searchQuery: String? = null
    private var searchRows: List<BrowseAdapter.Row> = emptyList()
    /** The rows showing before opening the search bar, restored when closing it. */
    private var preSearchRows: List<BrowseAdapter.Row>? = null
    /** Jump-to-letter: the page's own rows and scroll position while its sorted view is showing. */
    private var sortedBase: List<BrowseAdapter.Row>? = null
    private var sortedScroll: android.os.Parcelable? = null
    private var sortedKey: String? = null

    // Views
    private lateinit var headerTitle: TextView
    private lateinit var searchField: EditText
    private lateinit var searchBar: View
    private lateinit var fabs: LinearLayout
    private lateinit var btnBack: ImageButton
    private lateinit var btnApp: View
    private lateinit var btnSearch: ImageButton
    private lateinit var btnNowPlaying: View
    private lateinit var nowPlayingEq: EqualizerView
    private lateinit var tabBar: LinearLayout
    private lateinit var bottomTabs: LinearLayout
    /** Tabs sit in [bottomTabs] instead of the app bar (portrait, unless set to the top). */
    private var tabsAtBottom = false
    private lateinit var mediaArea: View
    private lateinit var pageColumn: View
    private lateinit var browseSwipe: SwipeDismissLayout
    private lateinit var browsePage: View
    private lateinit var btnPageUp: View
    private lateinit var btnPageDown: View
    private lateinit var btnAlphaJump: View
    private lateinit var btnAlphaFab: View
    private lateinit var alphaOverlay: View
    private lateinit var alphaGrid: android.widget.GridLayout
    private lateinit var contentHost: FrameLayout
    private lateinit var loading: LoadingRows
    private lateinit var startup: StartupSplash
    /** The page whose entries are still awaited although the app has answered with none. */
    private var awaitedPage: String? = null
    private val giveUpAwaiting = Runnable {
        Log.w(TAG, "${app.packageName}: no entries for $awaitedPage")
        showRetry(getString(R.string.empty))
    }
    /** An app that never answers (a poor connection) must not leave the placeholder up for good. */
    private val giveUpLoading = Runnable {
        // Until connected, the connection's own time limits apply.
        val root = rootId ?: return@Runnable
        if (mode != Mode.BROWSE || searchBar.isVisible || !loading.isVisible) return@Runnable
        Log.w(TAG, "${app.packageName}: no answer for ${stack.lastOrNull()?.id ?: root}")
        showRetry(getString(R.string.load_failed))
    }
    private lateinit var messageBox: View
    private lateinit var messageText: TextView
    private lateinit var messageAction: Button
    private lateinit var messageAction2: Button
    private lateinit var messageAction3: Button
    private lateinit var errorPanel: View
    private lateinit var errorText: TextView
    private lateinit var errorAction: Button
    private val notice by lazy { CarBanner(findViewById(R.id.banner)) }

    private lateinit var playback: PlaybackPanel
    private lateinit var conversations: de.marcely.testauto.messaging.CarConversations
    private val state: PlaybackStateCompat? get() = playback.state

    /** Android Auto opens a media app into its playback view if it is already playing. */
    private var launchedAt = 0L
    private var autoOpenDone = false
    /** Set after a voice request: show the playback view as soon as the result starts playing. */
    private var openOnPlay = false

    /** Page transition to play on the next content: 1 push, -1 pop, 0 cross-fade, null none. */
    private var pendingTransition: Int? = null

    private val voice = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val query = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            ?: return@registerForActivityResult
        playFromVoice(query)
    }

    private fun playFromVoice(query: String) {
        val t = conn.controller?.transportControls
        if (t == null) {
            notice.show(getString(R.string.not_connected), TOAST_MS)
        } else {
            openOnPlay = true
            t.playFromSearch(query, null)
            playback.awaitTrack(null, null)
        }
    }

    /** The search bar and dictation, as on every car screen. */
    private val search = CarSearch(this)
    private lateinit var bar: CarSearch.Bar

    // ---------------------------------------------------------------- lifecycle

    /** Built again while the playback view was up: it comes back with the first sign of media. */
    private var reopenPlayback = false

    override fun onCreate(savedInstanceState: Bundle?) {
        CarRail.Settings.applyTheme(this)
        super.onCreate(savedInstanceState)
        if (SetupGateActivity.blocks(this)) return
        val resolved = MediaApp.fromIntent(this, intent)
        if (resolved == null) {
            Toast.makeText(this, R.string.shortcut_app_missing, Toast.LENGTH_LONG).show()
            finishAndRemoveTask()
            return
        }
        app = resolved
        val reload = CarSession.isReload(this, app, savedInstanceState)
        CarScale.setContentView(this, R.layout.activity_car)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setupWindow()
        startup = StartupSplash(findViewById(R.id.startup), MediaAccent.forApp(this, app.packageName).strong,
            show = !reload)
        // Built again: back to where it was, instead of acting as if the app was just opened.
        if (reload) CarSession.savedView(this, app)?.let { (tab, playbackUp) ->
            selectedTab = tab
            autoOpenDone = true
            reopenPlayback = playbackUp
        }
        bindViews()
        rail = CarRail(this, findViewById(R.id.root), app.packageName, ::startVoice)
        conversations = de.marcely.testauto.messaging.CarConversations(this, findViewById(R.id.media_area)) {
            notice.show(it, TOAST_MS)
        }
        embedded = EmbeddedScreen(findViewById(R.id.media_area))
        embedded.onClosed = {
            if (settingsOpen) {
                settingsOpen = false
                bindTabs()
            }
        }
        embedded.onNoRoot = { notice.show(getString(R.string.embed_needs_root), BANNER_MS) }
        applyTaskDescription()
        conn = MediaConnection(this, app, this)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        launchedAt = SystemClock.elapsedRealtime()
        showLoading()
        updateToolbar()
        LiveSettings(this, ::applySettings)
    }

    private fun applySettings(changed: Set<String>) {
        if (CarRail.Settings.KEY_TEMPLATED_MEDIA in changed && switchForm(app)) return
        if (changed.any { it in CarRail.Settings.CREATION_KEYS }) {
            recreate()
            return
        }
        rail.onSettingsChanged()
        if (CarRail.Settings.KEY_AA_MODE in changed) reconnect()
        if (CarRail.Settings.KEY_SETTINGS_TAB in changed) {
            if (settingsOpen && !CarRail.Settings.showSettingsTab(this)) embedded.close(animate = false)
            // Whether there is a "More" tab, and what is in it, depends on this.
            val root = rootId
            val children = rootChildren
            if (root != null && children != null && mode == Mode.BROWSE) {
                rootCallback.onChildrenLoaded(root, children.toMutableList())
                if (stack.lastOrNull()?.id == MORE_ID) renderMore()
            }
        }
        placeTabs()
        bindTabs()
        updatePaging()
    }

    // ---- voice commands from outside ([CarScreen])

    override val shownApp: MediaApp? get() = if (::conn.isInitialized) app else null
    override val isPlayingMedia: Boolean get() = ::playback.isInitialized && playback.isPlaying
    override val offersSwitcher: Boolean get() = CarRail.Settings.switcherHere(this)
    override fun switchTo(app: MediaApp) = rail.open(app)

    override fun awaitVoiceTrack() {
        if (::playback.isInitialized) playback.awaitTrack(null, null)
    }

    override fun showVoicePlayback() {
        openOnPlay = true
        // Playing already, the next sign of it may be long in coming.
        if (isPlaying()) updateMediaVisibility()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        CarSession.takeIntent(this, intent)
    }

    override fun onStart() {
        super.onStart()
        if (!::conn.isInitialized) return
        CarSession.markShown(this, app)
        refreshIdentity()
        rail.refresh()
        // The tabs may have been moved in the settings meanwhile.
        if (placeTabs()) bindTabs()
        conn.start()
        conversations.startWatching(exclude = null)
    }

    override fun onStop() {
        // Release the binding while invisible; playback continues inside the media app.
        if (::conn.isInitialized) {
            CarSession.markShown(this, app)
            CarSession.saveView(this, app, selectedTab, playback.isVisible)
            subscribedId = null
            rootId = null
            rootChildren = null
            prefetching.clear()
            conn.stop()
            playback.stop()
            conversations.stopWatching()
            conversations.stopSpeech()
            // Full-page pictures and built lists are large, and made again as needed. Not while
            // dictating, which returns to the search over them.
            if (!search.isDictating) {
                underSearchBar = null
                underResults = null
                underSorted = null
                underlay.setImageDrawable(null)
                dropKeptLists()
            }
        }
        super.onStop()
    }

    override fun onDestroy() {
        // Not on stop: what is embedded stays open while the screen is in the background.
        if (::embedded.isInitialized) embedded.close(animate = false)
        // Lets go of the text-to-speech engine.
        if (::conversations.isInitialized) conversations.destroy()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::playback.isInitialized) return
        rail.applyOrientation()
        playback.applyOrientation()
        // Hidden pages, and the pictures of pages, were made for the old shape.
        dropKeptLists()
        underSearchBar = null
        underResults = null
        underSorted = null
        // Rotation doesn't re-inflate: re-read the sizes that values-port changes.
        findViewById<View>(R.id.toolbar).setPaddingRelative(resources.getDimensionPixelSize(R.dimen.app_bar_start), 0,
            resources.getDimensionPixelSize(R.dimen.app_bar_end), 0)
        (tabBar.layoutParams as? LinearLayout.LayoutParams)?.takeIf { !tabsAtBottom }?.marginStart = resources.getDimensionPixelSize(R.dimen.tabs_margin)
        headerTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.np_title_text))
        applyContentPadding()
        applyButtonSizes()
        placeTabs()
        bindTabs()
        updatePaging()
        if (pickingLetter) content.post { showAlphaJump() }
        scheduleTabBuild()
    }

    /** The buttons the layout sizes, again: values-port has larger ones. */
    private fun applyButtonSizes() {
        fun size(v: View, px: Int) { v.layoutParams = v.layoutParams.apply { width = px; height = px } }
        val touch = resources.getDimensionPixelSize(R.dimen.touch)
        listOf(btnBack, findViewById<View>(R.id.btn_folder_back), btnApp, btnPageUp, btnPageDown).forEach { size(it, touch) }
        val fab = resources.getDimensionPixelSize(R.dimen.fab_size)
        listOf(btnSearch, btnNowPlaying, btnAlphaFab).forEach { size(it, fab) }
    }

    /**
     * Portrait: the tabs become a bottom bar (unless the settings keep them on top); otherwise they
     * live in the app bar after the title. Returns true if they moved.
     */
    private fun placeTabs(): Boolean {
        val bottom = CarRail.Settings.tabsAtBottom(this)
        if (bottom == tabsAtBottom && tabBar.parent != null) return false
        tabsAtBottom = bottom
        (tabBar.parent as? android.view.ViewGroup)?.removeView(tabBar)
        if (bottom) {
            bottomTabs.addView(tabBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                resources.getDimensionPixelSize(R.dimen.app_bar_height)))
            tabBar.setPaddingRelative(0, tabBar.paddingTop, 0, tabBar.paddingBottom)
        } else {
            bottomTabs.isVisible = false
            val toolbar = findViewById<LinearLayout>(R.id.toolbar)
            // Back where the layout declares it: right after the title.
            toolbar.addView(tabBar, toolbar.indexOfChild(headerTitle) + 1,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginStart = resources.getDimensionPixelSize(R.dimen.tabs_margin)
                })
        }
        return true
    }

    /** Narrow screens (portrait phones, portrait car displays): touch-first, no paging column. */
    private fun isNarrow() = CarScale.widthDp(this) < NARROW_DP

    private fun applyContentPadding() {
        val d = resources.displayMetrics.density
        // Grid cells carry 8dp padding of their own; on narrow screens every dp of width counts.
        val start = if (isNarrow()) 8 else 16
        val end = if (isNarrow()) 8 else 16
        content.setPaddingRelative((start * d).toInt(), content.paddingTop, (end * d).toInt(), content.paddingBottom)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // Steering-wheel / hardware media keys go straight to the media app's session.
        val c = if (::conn.isInitialized) conn.controller else null
        if (c != null && MediaKeys.isSessionKey(keyCode) && event != null) {
            return c.dispatchMediaButtonEvent(event)
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun setupWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // The scaled layout around the screen: the room for the bars is the display's, unscaled.
        val root = findViewById<View>(R.id.root).parent as View
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            insets
        }
        hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    @Suppress("DEPRECATION")
    private fun applyTaskDescription() {
        val icon = shownIcon
        // The Bitmap constructor is deprecated but is the only public way to show another app's icon in recents.
        setTaskDescription(ActivityManager.TaskDescription(getString(R.string.shortcut_label, app.label), icon))
    }

    /** The user may have changed the app's name or icon inside the app meanwhile. */
    private fun refreshIdentity() {
        MediaAccent.forget(app.packageName)
        val label = AppIdentity.label(this, app.packageName) ?: return
        if (label != app.label) {
            app = app.copy(label = label)
            applyTaskDescription()
            playback.bindApp(label, shownIcon)
            updateToolbar()
        }
        loadAppIcon()
    }

    private var shownIcon: android.graphics.Bitmap? = null

    /** Loaded off the main thread: the header shows a skeleton until it is there. */
    private fun loadAppIcon() {
        ArtLoader.appIcon(this, app.packageName, (resources.displayMetrics.density * 48).toInt()) { icon ->
            if (icon == null || icon === shownIcon) return@appIcon
            val first = shownIcon == null
            shownIcon = icon
            startup.setIcon(icon)
            for (id in intArrayOf(R.id.app_icon, R.id.error_icon)) {
                val view = findViewById<ImageView>(id)
                if (first) ArtLoader.fadeIn(view, android.graphics.drawable.BitmapDrawable(resources, icon), fromSkeleton = true)
                else view.setImageBitmap(icon)
            }
            applyTaskDescription()
            playback.bindApp(app.label, icon)
        }
    }

    private fun bindViews() {
        findViewById<ImageView>(R.id.app_icon).setImageDrawable(SkeletonDrawable())
        playback = PlaybackPanel(this, findViewById(R.id.now_playing), app.packageName, app.label, null,
            { conn.controller }, object : PlaybackPanel.Callbacks {
                override fun onSourceClicked() = rail.showLauncher(mediaOnly = true)
                override fun onBrowseClicked() = setNowPlayingVisible(false)
                override fun onQueueClicked() = showQueue()
                override fun canSwipeClose() = true
                override fun onSwipeClosed() = setNowPlayingVisible(false)
            })
        playback.onQueueLoaded = { redrawQueueIfChanged() }
        loadAppIcon()

        headerTitle = findViewById(R.id.header_title)
        searchBar = findViewById(R.id.search_bar)
        bar = search.bind(searchBar).apply {
            onType = ::searchLive
            onSubmit = { runSearch(it) }
            onDictated = { text, others -> runSearch(text, others) }
        }
        search.biasProvider = ::spokenNames
        searchField = bar.field
        fabs = findViewById(R.id.fabs)
        btnBack = findViewById(R.id.btn_back)
        btnApp = findViewById(R.id.btn_app)
        btnSearch = findViewById(R.id.btn_search)
        btnNowPlaying = findViewById(R.id.btn_now_playing)
        btnNowPlaying.backgroundTintList = ColorStateList.valueOf(MediaAccent.forApp(this, app.packageName).strong)
        nowPlayingEq = findViewById(R.id.now_playing_eq)
        tabBar = findViewById(R.id.tabs)
        bottomTabs = findViewById(R.id.bottom_tabs)
        placeTabs()
        mediaArea = findViewById(R.id.media_area)
        pageColumn = findViewById(R.id.page_column)
        btnPageUp = findViewById(R.id.btn_page_up)
        btnPageDown = findViewById(R.id.btn_page_down)
        btnAlphaJump = findViewById(R.id.btn_alpha_jump)
        btnAlphaFab = findViewById(R.id.btn_alpha_fab)
        alphaOverlay = findViewById(R.id.alpha_overlay)
        alphaGrid = findViewById(R.id.alpha_grid)
        contentHost = findViewById(R.id.content_host)
        swap = CarMotion.Swap(contentHost)
        loading = findViewById(R.id.loading)
        messageBox = findViewById(R.id.message_box)
        messageText = findViewById(R.id.message_text)
        messageAction = findViewById(R.id.message_action)
        messageAction2 = findViewById(R.id.message_action2)
        messageAction3 = findViewById(R.id.message_action3)
        errorPanel = findViewById(R.id.error_panel)
        errorText = findViewById(R.id.error_text)
        errorAction = findViewById(R.id.error_action)

        list = newList()
        list.view.visibility = View.VISIBLE

        browseSwipe = findViewById(R.id.browse_swipe)
        browsePage = findViewById(R.id.browse)
        underlay = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_START
            isVisible = false
        }
        (mediaArea as FrameLayout).addView(underlay, 0, FrameLayout.LayoutParams(-1, -1))
        setupSheetDrag()

        btnBack.setOnClickListener { goBack() }
        findViewById<View>(R.id.btn_folder_back).setOnClickListener { goBack() }
        CarRail.bindAppButton(btnApp as FrameLayout, resources.getDimensionPixelSize(R.dimen.app_header_icon)) {
            rail.showLauncher(mediaOnly = true)
        }
        // The error panel covers the app bar: its icon opens the drawer instead.
        CarRail.bindAppButton(findViewById(R.id.error_app), (64 * resources.displayMetrics.density).toInt()) {
            rail.showLauncher(mediaOnly = true)
        }
        btnSearch.setOnClickListener { setSearchVisible(true) }
        btnNowPlaying.setOnClickListener { setNowPlayingVisible(true) }
        btnPageUp.setOnClickListener { pageBy(-1) }
        btnPageDown.setOnClickListener { pageBy(1) }
        btnAlphaJump.setOnClickListener { showAlphaJump() }
        btnAlphaFab.setOnClickListener { showAlphaJump() }
        applyContentPadding()
        alphaOverlay.setOnClickListener { }
    }

    // ---------------------------------------------------------------- sheets

    /** What dragging down would close now. */
    private fun dragKind(): Drag? = when {
        pickingLetter -> Drag.LETTERS
        searchBar.isVisible -> Drag.SEARCH
        mode == Mode.QUEUE -> Drag.QUEUE
        sortedBase != null -> Drag.SORTED
        mode == Mode.SEARCH -> Drag.RESULTS
        else -> null
    }

    private fun setupSheetDrag() = browseSwipe.run {
        var dragged: Drag? = null
        target = { if (pickingLetter) alphaOverlay else browsePage }
        canDismiss = { dragKind() != null && !queueRising && !queueClosing && !sheetClosing }
        // The letter keys lie over the list, which doesn't scroll under them.
        scrollingBlocks = { !pickingLetter }
        // What it goes back to shows behind a sheet as it is dragged away.
        onDragStart = {
            dragged = dragKind()
            when (dragged) {
                Drag.QUEUE -> showPlaybackUnderneath()
                Drag.SEARCH -> showUnderlay(underSearchBar)
                Drag.RESULTS -> showUnderlay(underResults)
                Drag.SORTED -> showUnderlay(underSorted)
                // The page is right there under the keys.
                Drag.LETTERS, null -> {}
            }
        }
        onDragCancelled = {
            when (dragged) {
                Drag.QUEUE -> if (mode == Mode.QUEUE && !queueClosing) coverPlayback()
                Drag.SEARCH, Drag.RESULTS, Drag.SORTED -> settleSheet()
                Drag.LETTERS, null -> {}
            }
        }
        onDismiss = {
            when (val kind = dragged) {
                Drag.QUEUE -> {
                    queueClosing = true
                    flingAway(browsePage) {
                        if (mode == Mode.QUEUE) finishQueue()
                        // Left some other way (a tab tap) while on its way out: the page must show.
                        else dropQueueSheet()
                    }
                }
                Drag.LETTERS -> {
                    pickingLetter = false
                    updateToolbar()
                    flingAway(alphaOverlay) { if (!pickingLetter) hideAlphaOverlay(animate = false) }
                }
                Drag.SEARCH, Drag.RESULTS, Drag.SORTED -> {
                    sheetClosing = true
                    if (kind == Drag.SEARCH) bar.hideKeyboard()
                    flingAway(browsePage) {
                        switchInstantly {
                            when (kind) {
                                Drag.SEARCH -> restoreFromSearchBar()
                                Drag.RESULTS -> leaveResults()
                                else -> leaveSorted()
                            }
                        }
                        settleSheet()
                    }
                }
                null -> settle()
            }
        }
    }

    /** A picture of the browser as it is now. */
    private fun snapshot(): android.graphics.Bitmap? {
        if (browsePage.width <= 0 || browsePage.height <= 0) return null
        return try {
            android.graphics.Bitmap.createBitmap(browsePage.width, browsePage.height, android.graphics.Bitmap.Config.ARGB_8888)
                .also { browsePage.draw(android.graphics.Canvas(it)) }
        } catch (_: Throwable) {
            // E.g. a picture that can only be drawn by the GPU: the plain panel shows instead.
            null
        }
    }

    /** Puts [picture] behind the browse page, which turns opaque to move over it. */
    private fun showUnderlay(picture: android.graphics.Bitmap?) {
        underlay.setImageBitmap(picture)
        underlay.isVisible = true
        browsePage.setBackgroundResource(R.drawable.bg_sheet)
    }

    private fun settleSheet() {
        sheetClosing = false
        underlay.isVisible = false
        underlay.setImageDrawable(null)
        browsePage.translationY = 0f
        browsePage.alpha = 1f
        if (mode == Mode.QUEUE) browsePage.setBackgroundResource(R.drawable.bg_sheet)
        else browsePage.background = null
    }

    /** The browse page, showing something new, rises over [under]. */
    private fun enterSheet(under: android.graphics.Bitmap?) {
        if (browsePage.height <= 0) return
        showUnderlay(under)
        CarMotion.sheetIn(browsePage, CarMotion.Sheet.PAGE) { settleSheet() }
    }

    /** The browse page sinks away over [under]; then [change] brings the real one back. */
    private fun leaveSheet(under: android.graphics.Bitmap?, change: () -> Unit) {
        if (sheetClosing) return
        browsePage.animate().cancel()
        sheetClosing = true
        showUnderlay(under)
        CarMotion.sheetOut(browsePage, CarMotion.Sheet.PAGE) {
            switchInstantly(change)
            settleSheet()
        }
    }

    private inline fun switchInstantly(change: () -> Unit) {
        instantSwitch = true
        try {
            change()
        } finally {
            instantSwitch = false
        }
    }

    // ---------------------------------------------------------------- page lists

    /** A new, still hidden list. */
    private fun newList(): PageList {
        val view = layoutInflater.inflate(R.layout.view_browse_list, contentHost, false) as RecyclerView
        lateinit var made: PageList
        // Entries of a list on its way out no longer belong to the page.
        val adapter = BrowseAdapter { if (list === made) onItemClicked(it) }
        // With the right number of columns from the first layout on, where the width is known.
        val grid = GridLayoutManager(this, spans(contentHost.width - view.paddingLeft - view.paddingRight))
        grid.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = if (adapter.isFullWidth(position)) grid.spanCount else 1
        }
        made = PageList(view, adapter, grid)
        view.layoutManager = grid
        view.adapter = adapter
        view.addItemDecoration(adapter.Divider(this))
        view.setHasFixedSize(true)
        // Changed rows are simply redrawn, except when fresh content replaces cached (showContent).
        view.itemAnimator = null
        view.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) {
                val span = spans(v.width - v.paddingLeft - v.paddingRight)
                // Changing it inside this layout pass would not take effect until the next one.
                if (span != grid.spanCount) v.post { grid.spanCount = span }
            }
        }
        view.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (rv !== content) return
                // Also called from inside a layout pass (e.g. the queue opening at the playing
                // track). Views changed there can be left without a layout from then on, such as
                // the now-playing button when it comes back.
                if (rv.isInLayout) rv.post { updatePaging() } else updatePaging()
            }
        })
        // Not even laid out until shown: building its rows must not stall a fade under way.
        view.visibility = View.GONE
        contentHost.addView(view)
        return made
    }

    private fun spans(width: Int) =
        if (width <= 0) 4 else max(2, width / resources.getDimensionPixelSize(R.dimen.grid_cell_min))

    /**
     * Puts [next] on screen. With a [transition] (push 1, pop -1, tab 0) it takes over from the
     * one before in a fade, else it just takes its place.
     */
    private fun switchList(next: PageList, transition: Int?) {
        val direction = transition.takeUnless { instantSwitch }
        val old = list
        if (old === next) return
        if (sortedBase != null) {
            // A list left in its jump-to-letter order isn't the page as it was: not kept.
            old.page?.let { id ->
                keptLists.remove(id)
                sortedScroll?.let { scrollStates[id] = it }
            }
            old.page = null
            sortedBase = null
            sortedKey = null
            sortedScroll = null
            updateToolbar()
        } else {
            old.page?.let { id -> old.grid.onSaveInstanceState()?.let { scrollStates[id] = it } }
        }
        old.view.stopScroll()
        val view = next.view
        view.setPaddingRelative(old.view.paddingStart, old.view.paddingTop, old.view.paddingEnd, old.view.paddingBottom)
        view.animate().cancel()
        swap.cancel()
        list = next
        // One left again before it ever showed has nothing to fade out.
        if (old.view.visibility != View.VISIBLE) retire(old.view)
        if (direction == null) {
            view.alpha = 1f
            view.translationX = 0f
            view.visibility = View.VISIBLE
            view.bringToFront()
            otherLists().forEach(::retire)
            return
        }
        // Empty ones have nothing to show leaving.
        otherLists().filter { (it as RecyclerView).adapter?.itemCount == 0 }.forEach(::retire)
        swap.start(
            leaving = otherLists(), arriving = view,
            dim = next.page != null,
            hidden = view.visibility != View.VISIBLE,
            show = {
                view.visibility = View.VISIBLE
                view.bringToFront()
            },
            retire = ::retire, isCurrent = { list === next }, onShown = ::updatePaging,
        )
    }

    /** Whether the current list is fully there, with no transition under way. */
    private fun listSettled() = !swap.isWaiting && content.visibility == View.VISIBLE && content.alpha == 1f

    /** What can be read in [rows]. */
    private fun texts(rows: List<BrowseAdapter.Row>) = rows.map {
        when (it) {
            is BrowseAdapter.Row.Header -> it.title
            is BrowseAdapter.Row.Item -> "${it.item.description.title}\n${it.item.description.subtitle}"
        }
    }

    /** The lists still showing besides the current one. */
    private fun otherLists() = (0 until contentHost.childCount).map { contentHost.getChildAt(it) }
        .filter { it !== content && it.visibility == View.VISIBLE }

    private fun retire(view: View) {
        if (view === content) return
        view.animate().cancel()
        if (keptLists.values.none { it.view === view }) {
            contentHost.removeView(view)
            return
        }
        view.visibility = View.INVISIBLE
        view.alpha = 1f
        view.translationX = 0f
    }

    private fun dropKeptLists() {
        val views = keptLists.values.map { it.view }
        keptLists.clear()
        views.filter { it !== content }.forEach { contentHost.removeView(it) }
    }

    /** Takes the entries away, for the spinner or a message. */
    private fun clearEntries(direction: Int?) {
        if (list.page == null && adapter.itemCount == 0) return
        switchList(newList(), direction)
    }

    // ---------------------------------------------------------------- connection callbacks

    override fun onBrowseConnected(rootId: String, rootExtras: Bundle?) {
        this.rootId = rootId
        rootStyle = BrowseAdapter.Companion.Style(1, 1).overriddenBy(rootExtras)
        searchSupported = rootExtras?.getBoolean("android.media.browse.SEARCH_SUPPORTED", true) ?: true
        @Suppress("DEPRECATION")
        settingsIntent = rootExtras?.getParcelable<android.os.Parcelable>(KEY_SETTINGS_INTENT) as? PendingIntent
        updateToolbar()
        // The app's time to answer starts now.
        if (loading.isVisible) awaitAnswer()
        val restore = stack.toList()
        conn.subscribe(rootId, rootCallback)
        if (restore.isNotEmpty() && mode == Mode.BROWSE) {
            // Reconnected (e.g. app came back from background): reopen where the user was.
            openPage(restore.last(), push = false)
        }
    }

    override fun onBrowseUnavailable() {
        rootId = null
        rootChildren = null
        pages.clear()
        prefetching.clear()
        dropKeptLists()
        scrollStates.clear()
        tabs = emptyList()
        hasMoreTab = false
        overflow = emptyList()
        bindTabs()
        searchSupported = false
        updateToolbar()
        if (showSetupProblem(refused = true)) return
        val hasAccess = conn.hasSessionAccess()
        showMessage(
            getString(if (hasAccess) R.string.browse_refused_controls else R.string.browse_refused, app.label),
            getString(R.string.open_app, app.label) to { openMediaApp() },
            if (!hasAccess) getString(R.string.grant_access) to {
                startSafely(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } else null,
            getString(R.string.retry) to { reconnect() },
        )
    }

    override fun onControllerChanged(controller: MediaControllerCompat?) = playback.onControllerChanged(controller)

    override fun onExtras(extras: Bundle?) = playback.onExtrasChanged(extras)

    override fun onPlaybackState(state: PlaybackStateCompat?) {
        playback.bindState(state)
        nowPlayingEq.playing = isPlaying()
        bindError(state)
        // Apps report their state often; only redraw the queue when what it shows changes.
        redrawQueueIfChanged()
        updateMediaVisibility()
    }

    override fun onMetadata(metadata: MediaMetadataCompat?) {
        playback.bindMetadata(metadata)
        updateMediaVisibility()
    }

    private fun redrawQueueIfChanged() {
        if (mode == Mode.QUEUE && !searchBar.isVisible && queueShown != queueKey()) showQueue()
    }

    // ---------------------------------------------------------------- browsing

    private val rootCallback = object : MediaBrowserCompat.SubscriptionCallback() {
        override fun onChildrenLoaded(parentId: String, children: MutableList<MediaItem>) {
            val root = rootId ?: return
            if (parentId != root) return
            val entries = withoutSettingsFolder(children)
            // Android Auto 18 (gearhead mdw): browsable root items become tabs. Playable root items,
            // a settings screen, or more than four tabs add its own "More" tab after the first three.
            val browsable = entries.filter { !it.isPlayable }
            val playable = entries.filter { it.isPlayable }
            val extra = hasSettings() || playable.isNotEmpty()
            val newTabs: List<MediaItem>
            val more: Boolean
            when {
                browsable.size + (if (extra) 1 else 0) < 2 -> { newTabs = emptyList(); more = false }
                !extra && browsable.size <= MAX_TABS -> { newTabs = browsable; more = false }
                else -> { newTabs = browsable.take(MAX_TABS - 1); more = true }
            }
            overflow = if (more) browsable.drop(MAX_TABS - 1) + playable else emptyList()
            val tabsChanged = newTabs.map { it.mediaId } != tabs.map { it.mediaId } || more != hasMoreTab
            tabs = newTabs
            hasMoreTab = more
            bindTabs()
            rootChildren = children
            // Once the selected tab has been asked for (below), which needs no second request.
            content.post { prefetchTabs() }
            if (!tabsChanged && stack.isNotEmpty()) {
                // A flat root (no tabs, e.g. AIMP) is itself the visible page: redraw it when it's
                // showing, or Back to it would keep the spinner forever.
                if (tabs.isEmpty() && stack.last().id == root && mode == Mode.BROWSE) renderPage(stack.last(), entries)
                updateToolbar()
                return
            }
            if (tabs.isEmpty()) {
                // Flat root: render it as the first page. Also where there were tabs before (an app
                // that lost its connection may answer with none): their pages are gone with them.
                if (stack.firstOrNull()?.id != root) {
                    stack.clear()
                    stack.addLast(Page(root, app.label, rootStyle))
                } else {
                    while (stack.size > 1) stack.removeLast()
                }
                if (mode == Mode.BROWSE) renderPage(stack.last(), entries)
            } else {
                selectTab(selectedTab.coerceIn(0, tabCount() - 1), force = true)
            }
        }

        override fun onError(parentId: String) {
            Log.w(TAG, "${app.packageName}: error for the root")
            if (showSetupProblem(refused = false)) return
            showMessage(getString(R.string.load_failed), getString(R.string.retry) to { reconnect() })
        }
    }

    /** Fetches the tabs not visited yet, so that the first visit doesn't have to wait either. */
    private fun prefetchTabs() {
        for (id in tabs.mapNotNull { it.mediaId }) {
            if (id == subscribedId || id == stack.lastOrNull()?.id || pages.containsKey(id) || !prefetching.add(id)) continue
            conn.prefetch(id) { children ->
                prefetching.remove(id)
                if (children.isNotEmpty() && !pages.containsKey(id)) pages[id] = children
                scheduleTabBuild()
            }
        }
        scheduleTabBuild()
    }

    private val buildTabs = Runnable { buildNextTab() }

    private fun scheduleTabBuild() {
        contentHost.removeCallbacks(buildTabs)
        contentHost.postDelayed(buildTabs, BUILD_PAUSE_MS)
    }

    /**
     * Builds the list of one fetched tab, hidden: the first visit then only has to show it, with
     * nothing to hold up its transition. One at a time, and not while something is moving.
     */
    private fun buildNextTab() {
        if (contentHost.width <= 0 || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return
        val tab = tabs.firstOrNull { val id = it.mediaId; id != null && id != shownPage && id in pages && !keptLists.containsKey(id) } ?: return
        if (!listSettled()) {
            scheduleTabBuild()
            return
        }
        val id = tab.mediaId ?: return
        val made = newList()
        made.page = id
        made.view.setPaddingRelative(content.paddingStart, content.paddingTop, content.paddingEnd, content.paddingBottom)
        made.adapter.submit(BrowseAdapter.buildRows(pages[id].orEmpty(), rootStyle.overriddenBy(tab.description.extras)))
        // Laid out (which is what builds the rows), but not drawn.
        made.view.visibility = View.INVISIBLE
        keptLists[id] = made
        scheduleTabBuild()
    }

    private val pageCallback = object : MediaBrowserCompat.SubscriptionCallback() {
        override fun onChildrenLoaded(parentId: String, children: MutableList<MediaItem>) {
            pages[parentId] = children.toList()
            val page = stack.lastOrNull() ?: return
            if (parentId != page.id || mode != Mode.BROWSE) return
            renderPage(page, children)
        }

        override fun onError(parentId: String) {
            Log.w(TAG, "${app.packageName}: error for $parentId")
            if (parentId == stack.lastOrNull()?.id) {
                showMessage(getString(R.string.load_failed), getString(R.string.retry) to { stack.lastOrNull()?.let { openPage(it, false) } })
            }
        }
    }

    private fun selectTab(index: Int, force: Boolean = false) {
        // Their own tab, tapped again: they stay as they are.
        if (!force && settingsOpen && settingsTab() && index == tabs.size) return
        // A tab tap leads away from embedded settings, also the tap on the tab underneath them.
        if (!force) embedded.close()
        if (!force && index == selectedTab && stack.size == 1 && mode == Mode.BROWSE && sortedBase == null && !searchBar.isVisible) return
        if (settingsTab() && index == tabs.size) {
            if (!force) { openSettings(); return }
            // Was on "More", which has since become the Settings shortcut.
            selectTab(0, force = true)
            return
        }
        // A tap on the current tab leads back to its top.
        if (!force && index == selectedTab) {
            tabs.getOrNull(index)?.mediaId?.let {
                scrollStates.remove(it)
                keptLists.remove(it)
                if (shownPage == it) shownPage = null
            }
        }
        selectedTab = index
        preSearchRows = null
        // A tab tap (even on the selected tab) ends the jump-to-letter view.
        if (!force && sortedBase != null) {
            shownPage?.let { keptLists.remove(it) }
            shownPage = null
            sortedBase = null
            sortedKey = null
            sortedScroll = null
        }
        val page = if (hasMoreTab && index == tabs.size) {
            Page(MORE_ID, getString(R.string.tabs_overflow), rootStyle)
        } else {
            val tab = tabs.getOrNull(index) ?: return
            Page(tab.mediaId ?: return, tab.description.title ?: "", rootStyle.overriddenBy(tab.description.extras))
        }
        // Re-selected while it is showing (e.g. after a reconnect): only its changes fade.
        val showing = force && mode == Mode.BROWSE && content.isVisible && shownPage == page.id
        pendingTransition = if (showing) null else 0
        stack.clear()
        mode = Mode.BROWSE
        searchQuery = null
        setSearchVisible(false)
        stack.addLast(page)
        openPage(page, push = false)
        // The tab bar answers the tap at once.
        bindTabs()
    }

    private fun openPage(page: Page, push: Boolean) {
        preSearchRows = null
        val id = page.id
        subscribedId?.takeIf { it != id && it != rootId }?.let { conn.unsubscribe(it) }
        if (push) { stack.addLast(page); pendingTransition = pendingTransition ?: 1 }
        mode = Mode.BROWSE
        headerTitle.text = page.title
        updateToolbar()
        if (id == MORE_ID) { renderMore(); return }
        // Show what we already have at once; the subscription refreshes it.
        val kept = if (id == rootId && tabs.isEmpty()) rootChildren?.let(::withoutSettingsFolder) else pages[id]
        if (kept != null) renderPage(page, kept) else showLoading()
        // Apps don't answer a repeated subscription to the same id: drop it so the page reloads.
        val fetching = prefetching.remove(id)
        if ((subscribedId == id || fetching) && id != rootId) conn.unsubscribe(id)
        subscribedId = id
        if (id == rootId) conn.subscribe(id, rootCallback) else conn.subscribe(id, pageCallback)
    }

    private fun renderPage(page: Page, children: List<MediaItem>) {
        headerTitle.text = page.title
        updateToolbar()
        if (children.isEmpty()) {
            awaitEntries(page.id)
            return
        }
        // Returning to a page (or its tab) finds it where it was left.
        val returning = pendingTransition == 0 || pendingTransition == -1
        val entering = pendingTransition != null
        val refresh = !entering && shownPage == page.id
        val keptPlace = showContent(BrowseAdapter.buildRows(children, page.style),
            scrollToTop = entering || shownPage != page.id, refresh = refresh, page = page.id)
        if (returning && !keptPlace && sortedBase == null) scrollStates[page.id]?.let { grid.onRestoreInstanceState(it) }
    }

    /** Android Auto's "More" tab: the root items that got no tab of their own, then Settings. */
    private fun renderMore() {
        subscribedId?.takeIf { it != rootId }?.let { conn.unsubscribe(it) }
        subscribedId = null
        val rows = ArrayList<BrowseAdapter.Row>()
        overflow.forEach { rows += BrowseAdapter.Row.Item(it, BrowseAdapter.Kind.LIST) }
        if (hasSettings()) {
            val icon = androidx.core.content.ContextCompat.getDrawable(this, R.drawable.ic_settings)
                ?.let { d -> val px = (resources.displayMetrics.density * 40).toInt(); androidx.core.graphics.drawable.DrawableCompat.wrap(d).toBitmap(px) }
            val desc = MediaDescriptionCompat.Builder()
                .setMediaId(SETTINGS_ID)
                .setTitle(getString(R.string.settings))
                .setIconBitmap(icon)
                .build()
            rows += BrowseAdapter.Row.Item(MediaItem(desc, MediaItem.FLAG_BROWSABLE), BrowseAdapter.Kind.LIST)
        }
        if (rows.isEmpty()) showMessage(getString(R.string.empty)) else showContent(rows, page = MORE_ID)
    }

    private fun android.graphics.drawable.Drawable.toBitmap(px: Int): android.graphics.Bitmap {
        val b = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
        setBounds(0, 0, px, px)
        draw(android.graphics.Canvas(b))
        return b
    }

    private fun hasSettings() = CarRail.Settings.showSettingsTab(this) &&
        (settingsIntent != null || app.settingsService != null)

    /**
     * Some apps also list their settings as a root folder, for hosts without a settings screen.
     * Beside our own entry it would be a second "Settings", and would keep ours out of the tabs.
     */
    private fun withoutSettingsFolder(children: List<MediaItem>) =
        if (hasSettings()) children.filter { it.mediaId !in SETTINGS_FOLDER_IDS } else children

    private fun openSettings() {
        val title = getString(R.string.settings)
        val own = MediaApp.settingsOf(app)
        if (own != null) {
            val screen = Shortcuts.launchIntent(this, own)
            val inside = Intent(screen).putExtra(CarAppActivity.EXTRA_EMBEDDED, true)
            embedded.show(title, LaunchTarget.Explicit(inside), below = fabs) { startActivity(screen) }
            markSettingsOpen()
            return
        }
        // Settings leave the app bar, the tabs and the floating buttons where they are.
        openEmbedded(title, settingsIntent ?: return, below = fabs) {}
        markSettingsOpen()
    }

    private fun markSettingsOpen() {
        // Not where they went off to open on their own.
        if (!embedded.isShowing) return
        settingsOpen = true
        bindTabs()
    }


    /**
     * Opens what an app's [PendingIntent] starts inside this screen, or on its own where that
     * isn't possible. [onCanceled] runs if the app has withdrawn it.
     */
    private fun openEmbedded(title: CharSequence, intent: PendingIntent, below: View?, onCanceled: () -> Unit) {
        val send = {
            try { intent.sendFromScreen() } catch (_: PendingIntent.CanceledException) { onCanceled() }
        }
        // Only activities have something to show.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !intent.isActivity) send()
        else embedded.show(title, LaunchTarget.Pending(intent), below, send)
    }

    private fun onItemClicked(item: MediaItem) {
        if (queueClosing || sheetClosing) return
        when {
            item.mediaId == SETTINGS_ID -> openSettings()
            mode == Mode.QUEUE -> {
                item.mediaId?.removePrefix(QUEUE_ID_PREFIX)?.toLongOrNull()?.let {
                    conn.controller?.transportControls?.skipToQueueItem(it)
                    playback.awaitTrack(null, item.description.title)
                    setNowPlayingVisible(true)
                }
            }
            item.isBrowsable -> {
                val parentStyle = stack.lastOrNull()?.style ?: rootStyle
                openPage(Page(item.mediaId ?: return, item.description.title ?: "", parentStyle.overriddenBy(item.description.extras)), push = true)
            }
            item.isPlayable -> {
                val t = conn.controller?.transportControls
                if (t == null) {
                    notice.show(getString(R.string.not_connected), TOAST_MS)
                } else {
                    // Android Auto switches to the playback view as soon as something is picked.
                    t.playFromMediaId(item.mediaId, null)
                    playback.awaitTrack(item.mediaId, item.description.title)
                    setNowPlayingVisible(true)
                }
            }
        }
    }

    private fun goBack() {
        // A sheet on its way out: what Back would act on is about to change.
        if (sheetClosing) return
        when {
            pickingLetter -> hideAlphaJump()
            rail.isLauncherShowing -> rail.hideLauncher()
            // Settings may lie under the playback view or the queue, which then come first.
            (!settingsOpen || (!playback.isVisible && mode != Mode.QUEUE)) && embedded.handleBack() -> {}
            conversations.handleBack() -> {}
            searchBar.isVisible -> closeSearchBar()
            // Before the playback view: it shows under the queue while that moves.
            mode == Mode.QUEUE -> closeQueue()
            playback.isVisible && playback.closeOverflow() -> {}
            playback.isVisible -> setNowPlayingVisible(false)
            sortedBase != null -> leaveSheet(underSorted) { leaveSorted() }
            mode == Mode.SEARCH -> leaveSheet(underResults) { leaveResults() }
            mode != Mode.BROWSE -> leaveResults()
            stack.size > 1 -> {
                stack.removeLast()
                pendingTransition = -1
                openPage(stack.last(), push = false)
            }
            else -> moveTaskToBack(true)
        }
    }

    /** From the search results back to the page that was searched from. */
    private fun leaveResults() {
        setSearchVisible(false)
        pendingTransition = -1
        mode = Mode.BROWSE
        searchQuery = null
        preSearchRows = null
        reopenPage()
        bindTabs()
    }

    /** Root: app icon + tabs (or app name). Deeper / search / queue: back arrow + title. */
    private fun updateToolbar() {
        val searching = searchBar.isVisible
        val picking = pickingLetter
        // The letter-sorted list gets the back arrow too, to get out of it.
        val deep = mode != Mode.BROWSE || searching || picking || sortedBase != null
        // A folder leaves the app bar, with its icon and tabs, as it is: its way back and name go
        // in a row of their own.
        val inFolder = !deep && stack.size > 1
        findViewById<View>(R.id.folder_bar).isVisible = inFolder
        if (inFolder) findViewById<TextView>(R.id.folder_title).text = stack.last().title
        btnBack.isVisible = deep
        // Every one of those can be dragged down to leave (dragKind).
        BackArrow.shape(btnBack, dragsDown = deep, padding = (11 * resources.displayMetrics.density).toInt())
        btnApp.isVisible = !deep
        if (tabsAtBottom) {
            // A bottom bar stays put on deeper pages (a tap returns to that tab's root), like
            // phone navigation; it steps aside for the keyboard and the letter keys.
            tabBar.isVisible = tabCount() > 0
            bottomTabs.isVisible = tabCount() > 0 && !searching && !picking
        } else {
            tabBar.isVisible = !deep && tabCount() > 0
        }
        headerTitle.isVisible = !searching && (tabsAtBottom || !tabBar.isVisible)
        // The bar is a little taller with tabs than with a title.
        val toolbar = findViewById<View>(R.id.toolbar)
        val height = resources.getDimensionPixelSize(if (headerTitle.isVisible || searching) R.dimen.np_bar_height else R.dimen.app_bar_height)
        if (toolbar.layoutParams.height != height) toolbar.layoutParams = toolbar.layoutParams.apply { this.height = height }
        val showTitle = CarRail.Settings.showAppTitle(this)
        headerTitle.text = when {
            picking -> getString(R.string.alpha_jump)
            mode == Mode.SEARCH -> getString(R.string.search_results_title, searchQuery.orEmpty())
            mode == Mode.QUEUE -> playback.queueTitle ?: getString(R.string.queue)
            !deep && (tabCount() == 0 || tabsAtBottom) -> if (showTitle) app.label else ""
            else -> stack.lastOrNull()?.title ?: if (showTitle) app.label else ""
        }
        // The app's name opens the switcher, like its icon.
        if (!deep && showTitle && headerTitle.isVisible && CarRail.Settings.switcherHere(this)) {
            headerTitle.setOnClickListener { rail.showLauncher(mediaOnly = true) }
        } else {
            headerTitle.setOnClickListener(null)
            headerTitle.isClickable = false
        }
        // Android Auto hides its floating buttons while the search bar or the letter keys are up.
        fabs.isVisible = !searching && !picking
        btnSearch.isVisible = searchSupported && !searching
        updateFabs()
    }

    /**
     * Android Auto 18.1: the now-playing square shows whenever there is media, except on the
     * queue page. Search is a grey circle beside it, or the blue rounded square when alone.
     */
    private fun updateFabs() {
        val showNowPlaying = hasMedia() && mode != Mode.QUEUE
        btnNowPlaying.isVisible = showNowPlaying
        updateAlphaFab()

        btnSearch.setBackgroundResource(R.drawable.bg_fab_secondary)
        btnSearch.imageTintList = ColorStateList.valueOf(getColor(R.color.car_fab_icon))
    }

    private fun tabCount() = tabs.size + if (hasMoreTab) 1 else 0

    /** With nothing else to put in "More", Android Auto's last tab is Settings itself. */
    private fun settingsTab() = hasMoreTab && overflow.isEmpty() && hasSettings()

    /** Tabs share the app bar evenly: icon above label, a pill marks the selected one. */
    private fun bindTabs() {
        tabBar.removeAllViews()
        // Opened from a "Settings" tab, that one is selected; from within "More", "More" stays.
        val current = if (settingsOpen && settingsTab()) tabs.size else selectedTab
        val size = resources.getDimensionPixelSize(R.dimen.app_bar_tab_icon)
        // Like Android Auto, icons are shown only if every tab has one.
        val hasIcons = tabs.all { it.description.iconBitmap != null || it.description.iconUri != null }
        // Setting: force icons-only (hide text labels) when the user opts in.
        val iconsOnly = CarRail.Settings.tabsIconsOnly(this)
        val icons = hasIcons || iconsOnly
        for (i in 0 until tabCount()) {
            val tab = tabs.getOrNull(i)
            val label = tab?.description?.title ?: getString(if (settingsTab()) R.string.settings else R.string.tabs_overflow)
            CarTabs.add(tabBar, label, selected = i == current && mode == Mode.BROWSE, showIcon = icons, showLabel = !iconsOnly,
                bindIcon = {
                    if (tab == null) it.setImageResource(if (settingsTab()) R.drawable.ic_settings else R.drawable.ic_more)
                    else ArtLoader.load(it, tab.description, size, R.drawable.ic_library)
                }) { selectTab(i) }
        }
        updateToolbar()
    }

    // ---------------------------------------------------------------- paging column

    private fun pageBy(dir: Int) {
        val step = (content.height - content.paddingBottom).coerceAtLeast(content.height / 2)
        content.smoothScrollBy(0, dir * (step * 0.9f).toInt())
    }

    /** Whether the page is one long enough for the paging column or the floating A-Z button. */
    private fun isLongPage() = mode == Mode.BROWSE && !searchBar.isVisible &&
        adapter.rows.count { it is BrowseAdapter.Row.Item } >= PAGING_MIN_ITEMS

    /** Respects the "show A-Z button" setting. */
    private fun canJump(long: Boolean) = CarRail.Settings.showAzButton(this) && long && sections().size >= 2

    /**
     * Set together with the page it belongs to, not with the rest of [updatePaging] after the
     * layout: coming a frame late, it blinked when the search closed.
     */
    private fun updateAlphaFab(jump: Boolean = canJump(isLongPage())) {
        btnAlphaFab.isVisible = !settingsOpen && isNarrow() && jump
    }

    private fun updatePaging() {
        val up = content.canScrollVertically(-1)
        val down = content.canScrollVertically(1)
        // Android Auto: long browse pages get the paging column with the A-Z button; short pages
        // and search results only a thin scrollbar.
        val long = isLongPage()
        // Narrow screens scroll by touch; the column would cost a fifth of the width. The A-Z jump
        // moves to the floating buttons there.
        val column = long && !isNarrow()
        pageColumn.isVisible = column
        content.isVerticalScrollBarEnabled = !column
        val jump = canJump(long)
        updateAlphaFab(jump)
        // Room to scroll the last row clear of the floating buttons (a third one when A-Z is there).
        val d = resources.displayMetrics.density
        val bottom = (52 * d).toInt() + 2 * resources.getDimensionPixelSize(R.dimen.fab_size) + if (btnAlphaFab.isVisible) resources.getDimensionPixelSize(R.dimen.fab_size) + (17 * d).toInt() else 0
        val start = ((if (isNarrow()) 8 else if (column) 21 else 16) * d).toInt()
        if (content.paddingBottom != bottom || content.paddingStart != start) content.setPaddingRelative(start, content.paddingTop, content.paddingEnd, bottom)
        btnPageUp.isEnabled = up
        btnPageUp.alpha = if (up) 1f else 0.38f
        btnPageDown.isEnabled = down
        btnPageDown.alpha = if (down) 1f else 0.38f
        btnAlphaJump.isVisible = jump
    }

    /** Sections present on the page (jump-to-letter keys that have items). */
    private fun sections(): Set<String> = (sortedBase ?: adapter.rows)
        .filterIsInstance<BrowseAdapter.Row.Item>()
        .mapTo(HashSet()) { BrowseAdapter.alphaSection(it.item.description.title) }

    /** Android Auto's "Jump to letter" page: a key per section, dimmed when nothing starts with it. */
    private fun showAlphaJump() {
        // The page as it was, for the way back from the sorted list. (Not taken again when the
        // keys are only laid out anew, or opened from that list.)
        if (!pickingLetter && sortedBase == null) underSorted = snapshot()
        val present = sections()
        alphaGrid.removeAllViews()
        val d = resources.displayMetrics.density
        // The keys start where the page's content starts (at the screen edge margin when narrow).
        val start = if (isNarrow()) (16 * d).toInt() else (contentHost.left + content.paddingLeft + 12 * d).toInt()
        val gap = resources.getDimensionPixelSize(R.dimen.alpha_key_gap)
        // Seven keys per row must fit the width: shrink them on narrow screens.
        val edge = (16 * d).toInt()
        val avail = (alphaOverlay.width.takeIf { it > 0 } ?: content.width) - if (isNarrow()) 2 * edge else start + edge
        val w = minOf(resources.getDimensionPixelSize(R.dimen.alpha_key_width), (avail - 6 * gap) / 7)
        val h = minOf(resources.getDimensionPixelSize(R.dimen.alpha_key_height), maxOf(w, (48 * d).toInt()))
        BrowseAdapter.ALPHA_SECTIONS.forEachIndexed { i, section ->
            alphaGrid.addView(TextView(this).apply {
                text = if (section == BrowseAdapter.DIGITS) getString(R.string.alpha_jump_digits) else section
                gravity = Gravity.CENTER
                textSize = if (isNarrow()) 20f else 24f
                val available = section in present
                typeface = android.graphics.Typeface.create(if (available) "sans-serif" else "sans-serif-light",
                    if (available) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setTextColor(getColorStateList(R.color.alpha_key_text))
                background = getDrawable(R.drawable.bg_alpha_key)
                isEnabled = section in present
                setOnClickListener { jumpTo(section) }
            }, android.widget.GridLayout.LayoutParams().apply {
                width = w
                height = h
                if (i % 7 != 6) rightMargin = gap
                bottomMargin = gap
            })
        }
        (alphaGrid.layoutParams as FrameLayout.LayoutParams).apply {
            // Narrow screens: centred on the page, within easy reach. Otherwise aligned with the content.
            gravity = if (isNarrow()) Gravity.CENTER else Gravity.TOP or Gravity.START
            marginStart = if (isNarrow()) 0 else start
            topMargin = if (isNarrow()) 0 else (12 * d).toInt()
            // Already resolved to left/right at first layout; a new start margin needs re-resolving.
            resolveLayoutDirection(alphaGrid.layoutDirection)
        }
        alphaGrid.requestLayout()
        showAlphaOverlay()
        updateToolbar()
    }

    private fun showAlphaOverlay() {
        if (pickingLetter) return
        pickingLetter = true
        alphaOverlay.animate().cancel()
        if (!alphaOverlay.isVisible) {
            alphaOverlay.alpha = 0f
            alphaOverlay.translationY = 48 * resources.displayMetrics.density
            alphaOverlay.isVisible = true
        }
        alphaOverlay.animate().alpha(1f).translationY(0f).setStartDelay(0).setDuration(CarMotion.Sheet.PAGE.inMs)
            .setInterpolator(CarMotion.EMPHASIZED).withLayer().start()
    }

    /** The keys sink away, uncovering the list. */
    private fun hideAlphaOverlay(animate: Boolean) {
        pickingLetter = false
        alphaOverlay.animate().cancel()
        val gone = {
            alphaOverlay.isVisible = false
            alphaOverlay.alpha = 1f
            alphaOverlay.translationY = 0f
        }
        if (!animate || !alphaOverlay.isVisible) {
            gone()
            return
        }
        CarMotion.sheetOut(alphaOverlay, CarMotion.Sheet.PAGE) { gone() }
    }

    private fun hideAlphaJump() {
        hideAlphaOverlay(animate = true)
        updateToolbar()
    }

    /**
     * Picking a letter turns the page into an alphabetical list with a header per section, scrolled
     * to the picked one; Back returns to the page as it was.
     */
    private fun jumpTo(section: String) {
        if (!pickingLetter) return
        hideAlphaOverlay(animate = true)
        if (sortedBase == null) {
            sortedBase = adapter.rows
            sortedScroll = grid.onSaveInstanceState()
            sortedKey = pageKey()
            content.itemAnimator = null
            adapter.submit(BrowseAdapter.alphabetical(adapter.rows))
        }
        val pos = adapter.rows.indexOfFirst { it is BrowseAdapter.Row.Header && it.title == section }
        grid.scrollToPositionWithOffset(max(0, pos), 0)
        updateToolbar()
        content.post { updatePaging() }
    }

    private fun leaveSorted() {
        val base = sortedBase ?: return
        sortedBase = null
        sortedKey = null
        content.itemAnimator = null
        adapter.submit(base)
        sortedScroll?.let { grid.onRestoreInstanceState(it) }
        sortedScroll = null
        updateToolbar()
        content.post { updatePaging() }
    }

    /** Identifies what the content area shows, so a refresh of the same page keeps it sorted. */
    private fun pageKey() = "$mode/${stack.lastOrNull()?.id}/${searchBar.isVisible}/$searchQuery"

    private fun reconnect() {
        conn.stop()
        subscribedId = null
        rootId = null
        rootChildren = null
        showLoading()
        conn.start()
    }

    // ---------------------------------------------------------------- search, queue, voice

    /**
     * Android Auto's search: the app bar turns into a search bar (opened empty), results update
     * while typing as a plain list, and submitting shows "Search results for ..." with the app's
     * groups. Back closes the bar and returns to what was showing.
     *
     * Search mode setting:
     *  - TEXT: open keyboard immediately (mic button offered for dictation).
     *  - VOICE / VOICE_WHILE_DRIVING: start dictation immediately; a keyboard button lets the user
     *    switch to text input instead.
     */
    private fun setSearchVisible(visible: Boolean) {
        bar.cancelTyping()
        if (visible) {
            if (searchBar.isVisible) return
            // Closed first: the picture taken below is of the page that search leads back to.
            if (settingsOpen && mode != Mode.QUEUE) embedded.close(animate = false)
            setNowPlayingVisible(false)
            hideAlphaOverlay(animate = false)
            val under = snapshot()
            underSearchBar = under
            // Opened over earlier results, those still lead back to where they were searched from.
            if (mode != Mode.SEARCH) underResults = under
            if (mode == Mode.BROWSE && adapter.rows.isNotEmpty()) {
                preSearchRows = sortedBase ?: adapter.rows
            }
            // Its button is right from the first frame on.
            bar.prepare()
            searchBar.isVisible = true
            searchField.text = null
            pendingTransition = null
            switchInstantly { showContent(emptyList()) }
            updateToolbar()
            enterSheet(under)
            bar.open()
            return
        } else if (searchBar.isVisible) {
            searchBar.isVisible = false
            bar.hideKeyboard()
        }
        updateToolbar()
    }

    /** Back from the search bar: it sinks away from what was showing before it opened. */
    private fun closeSearchBar() {
        bar.cancelTyping()
        bar.hideKeyboard()
        leaveSheet(underSearchBar) { restoreFromSearchBar() }
    }

    private fun restoreFromSearchBar() {
        setSearchVisible(false)
        pendingTransition = -1
        when {
            mode == Mode.SEARCH -> showContent(searchRows)
            mode == Mode.QUEUE -> showQueue()
            preSearchRows != null -> {
                showContent(preSearchRows!!, page = stack.lastOrNull()?.id?.takeIf { mode == Mode.BROWSE })
                preSearchRows = null
            }
            else -> reopenPage()
        }
    }

    /**
     * Shows the current browse page again. A tab's top page is re-selected from the latest root
     * children: after a reconnect (e.g. while the dictation screen was up) its id may have changed.
     */
    private fun reopenPage() {
        if (stack.size == 1 && tabs.isNotEmpty() && stack.first().id != MORE_ID) {
            selectTab(selectedTab.coerceIn(0, tabCount() - 1), force = true)
            return
        }
        // Without a page, the library hasn't arrived yet.
        stack.lastOrNull()?.let { openPage(it, push = false) } ?: showLoading()
    }

    private fun searchLive(query: String) {
        if (!searchBar.isVisible) return
        if (query.isBlank()) { showContent(emptyList()); return }
        // With nothing to look at yet, the placeholder of a loading page stands in until the
        // answer. Results already there simply stay until the new ones take their place.
        if (adapter.itemCount == 0 && !loading.isVisible) showLoading()
        val started = conn.search(query, object : MediaBrowserCompat.SearchCallback() {
            override fun onSearchResult(q: String, extras: Bundle?, items: MutableList<MediaItem>) {
                if (!searchBar.isVisible || searchField.text.toString() != q) return
                showContent(BrowseAdapter.buildRows(items, searchStyle(extras), forceParent = true, groups = false), animate = false)
            }
            override fun onError(q: String, extras: Bundle?) {
                if (searchBar.isVisible && searchField.text.toString() == q) hideLoading()
            }
        })
        if (!started) hideLoading()
    }

    /** Search results follow only the hints the app gives for the whole result set (list by default). */
    private fun searchStyle(extras: Bundle?) = BrowseAdapter.Companion.Style(1, 1).overriddenBy(extras)

    /**
     * [others]: what else the dictation may have been, tried in turn if the media app finds
     * nothing for what was understood.
     */
    private fun runSearch(query: String, others: List<String> = emptyList()) {
        if (query.isBlank()) return
        setSearchVisible(false)
        mode = Mode.SEARCH
        searchQuery = query
        searchRows = emptyList()
        preSearchRows = null
        pendingTransition = 1
        updateToolbar()
        bindTabs()
        // The results' bar and buttons take over from the search bar softly, not in one frame.
        easeIn(btnBack, headerTitle, fabs, bottomTabs)
        showLoading()
        val started = conn.search(query, object : MediaBrowserCompat.SearchCallback() {
            override fun onSearchResult(q: String, extras: Bundle?, items: MutableList<MediaItem>) {
                if (mode != Mode.SEARCH || q != searchQuery) return
                searchRows = BrowseAdapter.buildRows(items, searchStyle(extras), forceParent = true)
                if (items.isEmpty()) {
                    val next = others.firstOrNull { it.isNotBlank() && !it.equals(q, ignoreCase = true) }
                    if (next != null) {
                        runSearch(next, others.filter { it != next })
                        return
                    }
                }
                if (searchBar.isVisible) return
                if (items.isEmpty()) showMessage(getString(R.string.no_results)) else showContent(searchRows)
            }
            override fun onError(q: String, extras: Bundle?) {
                if (mode != Mode.SEARCH) return
                // Fall back to voice-style search, which many apps support even without browse search.
                openOnPlay = true
                conn.controller?.transportControls?.playFromSearch(q, null)
                playback.awaitTrack(null, null)
                showMessage(getString(R.string.search_played))
            }
        })
        if (!started) {
            openOnPlay = true
            conn.controller?.transportControls?.playFromSearch(query, null)
            playback.awaitTrack(null, null)
            showMessage(getString(R.string.search_played))
        }
    }

    private fun easeIn(vararg views: View) = views.filter { it.isVisible }.forEach {
        it.animate().cancel()
        it.alpha = 0f
        it.animate().alpha(1f).setStartDelay(0).setDuration(SEARCH_FADE_MS).start()
    }

    /** What the queue page was last drawn from. */
    private var queueShown: Any? = null

    private fun queueKey(): Any = listOf(state?.activeQueueItemId, isPlaying(), playback.queueTitle?.toString(),
        playback.queue.map { it.queueId to it.description.title?.toString() })

    private fun showQueue() {
        // The panel's copy: asking the media app for it here would hold up the main thread.
        val queue = playback.queue
        queueShown = queueKey()
        val opening = mode != Mode.QUEUE
        val rise = opening && playback.isVisible
        if (opening) {
            // The sheet brings its entries with it: a list of its own, without a transition.
            pendingTransition = null
            switchList(newList(), null)
        }
        mode = Mode.QUEUE
        setSearchVisible(false)
        if (opening) {
            openQueueSheet(rise)
            // In case it changed without saying so; redraws if it did.
            playback.refreshQueue()
        }
        headerTitle.text = playback.queueTitle ?: getString(R.string.queue)
        updateToolbar()
        bindTabs()
        if (queue.isEmpty()) {
            showMessage(getString(R.string.empty))
            return
        }
        val active = state?.activeQueueItemId ?: NO_QUEUE_ID
        adapter.playing = isPlaying()
        val firstLoad = adapter.rows.none { it is BrowseAdapter.Row.Item && it.item.mediaId?.startsWith(QUEUE_ID_PREFIX) == true }
        // Queue descriptions often lack a media id, which MediaItem requires; key them by queue id instead.
        showContent(queue.map { q ->
            val d = q.description
            val desc = MediaDescriptionCompat.Builder()
                .setMediaId(QUEUE_ID_PREFIX + q.queueId)
                .setTitle(d.title)
                .setSubtitle(d.subtitle)
                .setDescription(d.description)
                .setIconBitmap(d.iconBitmap)
                .setIconUri(d.iconUri)
                .setExtras(d.extras)
                .build()
            BrowseAdapter.Row.Item(MediaItem(desc, MediaItem.FLAG_PLAYABLE), BrowseAdapter.Kind.LIST, q.queueId == active)
        }, scrollToTop = false)
        // Like Android Auto, open the queue scrolled to the item that is playing.
        if (firstLoad) {
            val pos = queue.indexOfFirst { it.queueId == active }
            content.scrollToPosition(max(0, pos))
        }
    }

    /** What is on the screen and playing, for the recognizer to expect: the voice search is for these. */
    private fun spokenNames(): List<String> {
        val names = LinkedHashSet<String>()
        fun add(text: CharSequence?) {
            val s = text?.toString()?.trim()
            if (!s.isNullOrEmpty() && s.length <= MAX_NAME_LENGTH) names += s
        }
        playback.queue.forEach { add(it.description.title); add(it.description.subtitle) }
        for (row in adapter.rows) {
            when (row) {
                is BrowseAdapter.Row.Header -> add(row.title)
                is BrowseAdapter.Row.Item -> {
                    add(row.item.description.title)
                    add(row.item.description.subtitle)
                }
            }
            if (names.size >= MAX_NAMES) break
        }
        return names.toList()
    }

    private fun startVoice() {
        search.voiceInput.biasing = spokenNames()
        // Android Auto's style first; the recognizer's own screen where there is no recognizer.
        if (search.voiceInput.start(
                onResult = ::playFromVoice,
                onEnd = { failed -> if (failed && searchSupported) setSearchVisible(true) },
            )
        ) return
        if (CarSearch.intentAvailable(this)) {
            try {
                voice.launch(CarSearch.speechIntent().putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_prompt)))
                return
            } catch (_: ActivityNotFoundException) {
                CarSearch.voiceFailed()
            } catch (_: SecurityException) {
                CarSearch.voiceFailed()
            }
        }
        // Typing instead, where there is something to search.
        if (searchSupported) setSearchVisible(true)
        else notice.show(getString(R.string.voice_unavailable), TOAST_MS)
    }

    // ---------------------------------------------------------------- playback view

    private fun setNowPlayingVisible(visible: Boolean) {
        if (visible) {
            rail.hideLauncher()
            startup.dismiss()
        }
        if (mode == Mode.QUEUE) {
            // The playback view is under the queue: showing it means taking the queue away.
            if (visible) closeQueue()
            return
        }
        playback.setVisible(visible)
    }

    // ---------------------------------------------------------------- queue sheet

    /** Raises the browse page, which shows the queue, over the playback view. */
    private fun openQueueSheet(rise: Boolean) {
        browseSwipe.translationZ = QUEUE_Z
        browsePage.setBackgroundResource(R.drawable.bg_sheet)
        playback.closeOverflow()
        if (!rise || browsePage.height == 0) {
            coverPlayback()
            return
        }
        showPlaybackUnderneath()
        queueRising = true
        CarMotion.sheetIn(browsePage, CarMotion.Sheet.QUEUE) {
            queueRising = false
            coverPlayback()
        }
    }

    /** Slides the queue down, back to the playback view it was opened from. */
    private fun closeQueue() {
        if (queueClosing) return
        if (!hasMedia() || browsePage.height == 0) {
            finishQueue()
            return
        }
        // The way up, if still under way, ends here.
        browsePage.animate().cancel()
        queueRising = false
        queueClosing = true
        showPlaybackUnderneath()
        CarMotion.sheetOut(browsePage, CarMotion.Sheet.QUEUE) { finishQueue() }
    }

    /** The queue is out of sight: the browser goes back to its page, under the playback view. */
    private fun finishQueue() {
        val toPlayback = hasMedia()
        setSearchVisible(false)
        // The page comes back where it was left.
        pendingTransition = -1
        mode = Mode.BROWSE
        searchQuery = null
        preSearchRows = null
        if (toPlayback) showPlaybackUnderneath()
        reopenPage()
        bindTabs()
        if (!toPlayback) {
            browsePage.alpha = 0f
            browsePage.animate().alpha(1f).setStartDelay(0).setDuration(CarMotion.IN_MS).start()
        }
    }

    /** Puts the browse page back in its place, below the playback view. */
    private fun dropQueueSheet() {
        browsePage.animate().cancel()
        queueRising = false
        queueClosing = false
        browsePage.translationY = 0f
        browsePage.alpha = 1f
        browsePage.background = null
        browseSwipe.translationZ = 0f
        underlay.isVisible = false
        sheetClosing = false
        coverPlayback()
    }

    /** Brings the playback view up in place, without motion of its own. */
    private fun showPlaybackUnderneath() {
        if (!hasMedia()) return
        playback.root.animate().cancel()
        playback.root.alpha = 1f
        playback.root.translationY = 0f
        playback.root.visibility = View.VISIBLE
    }

    /** Hidden while the queue covers it, but kept laid out for the way back. */
    private fun coverPlayback() {
        if (!playback.isVisible) return
        playback.root.animate().cancel()
        playback.root.alpha = 1f
        playback.root.translationY = 0f
        playback.root.visibility = View.INVISIBLE
    }

    private fun isPlaying() = playback.isPlaying

    private fun hasMedia() = playback.hasMedia

    private fun updateMediaVisibility() {
        val has = hasMedia()
        // The now-playing square keeps the app's colour (Android Auto 18).
        updateFabs()
        if (has && reopenPlayback) {
            reopenPlayback = false
            setNowPlayingVisible(true)
        }
        if (has && isPlaying()) {
            val early = SystemClock.elapsedRealtime() - launchedAt < AUTO_OPEN_WINDOW_MS
            if ((!autoOpenDone && early) || openOnPlay) {
                setNowPlayingVisible(true)
                openOnPlay = false
            }
            autoOpenDone = true
        }
    }

    private fun bindError(state: PlaybackStateCompat?) {
        val msg = state?.errorMessage
        val fatal = state?.state == PlaybackStateCompat.STATE_ERROR && !msg.isNullOrBlank()
        errorPanel.isVisible = fatal
        if (fatal) {
            startup.dismiss()
            errorText.text = msg
            val extras = state.extras
            val label = extras?.getString("android.media.extras.ERROR_RESOLUTION_ACTION_LABEL")
            @Suppress("DEPRECATION")
            val pi = extras?.getParcelable<PendingIntent>("android.media.extras.ERROR_RESOLUTION_ACTION_INTENT")
            if (label != null && pi != null) {
                errorAction.text = label
                errorAction.setOnClickListener { openEmbedded(label, pi, below = null) { openMediaApp() } }
            } else {
                errorAction.text = getString(R.string.open_app, app.label)
                errorAction.setOnClickListener { openMediaApp() }
            }
            return
        }
        // Non-fatal errors only flash a short message, once per distinct message. Apps keep one in
        // their state long after it happened: no state (we let go of the app, as on leaving the
        // screen) isn't the end of it, only a state without it is.
        if (state == null) return
        if (msg.isNullOrBlank()) {
            shownBanners.remove(app.packageName)
        } else if (shownBanners.put(app.packageName, msg.toString()) != msg.toString()) {
            notice.show(msg, BANNER_MS)
        }
    }

    // ---------------------------------------------------------------- view state helpers

    /**
     * Apps may answer with no entries while still loading, and send them a moment later: until
     * then it keeps looking like loading, and only after a while like an empty page.
     */
    private fun awaitEntries(page: String) {
        // Another empty answer must not start the wait over.
        if (awaitedPage == page) return
        showLoading()
        awaitedPage = page
        contentHost.postDelayed(giveUpAwaiting, EMPTY_GRACE_MS)
    }

    private fun stopAwaiting() {
        awaitedPage = null
        contentHost.removeCallbacks(giveUpAwaiting)
        contentHost.removeCallbacks(giveUpLoading)
    }

    private fun awaitAnswer() {
        contentHost.removeCallbacks(giveUpLoading)
        contentHost.postDelayed(giveUpLoading, LOADING_PATIENCE_MS)
    }

    /** A message with a way to ask the app again: only a new connection makes it answer anew. */
    private fun showRetry(text: String) = showMessage(text, getString(R.string.retry) to { reconnect() })

    private fun showLoading() {
        stopAwaiting()
        messageBox.isVisible = false
        clearEntries(if (pendingTransition != null) 0 else null)
        loading.animate().cancel()
        loading.alpha = 1f
        loading.isVisible = true
        awaitAnswer()
    }

    /** In a search the placeholder fades out while the results fade in; elsewhere it just goes. */
    private fun hideLoading(fade: Boolean = mode == Mode.SEARCH || searchBar.isVisible) {
        loading.animate().cancel()
        val gone = Runnable {
            loading.isVisible = false
            loading.alpha = 1f
        }
        if (fade && loading.isVisible) loading.animate().alpha(0f).setDuration(CarMotion.IN_MS).withEndAction(gone).start()
        else gone.run()
    }

    /**
     * @param refresh the same page with newer content: the entries that differ cross-fade.
     * @param page the browse page [rows] are, whose list is then kept for the next visit.
     * @return true if that page's list was still there, scrolled as it was left.
     */
    private fun showContent(
        rows: List<BrowseAdapter.Row>,
        scrollToTop: Boolean = true,
        animate: Boolean = true,
        refresh: Boolean = false,
        page: String? = null,
    ): Boolean {
        stopAwaiting()
        startup.dismiss()
        hideLoading()
        messageBox.isVisible = false
        if (!animate) pendingTransition = null
        if (sortedBase != null && sortedKey == pageKey()) {
            // The app refreshed the page while its jump-to-letter view is showing: stay sorted.
            sortedBase = rows
            content.itemAnimator = null
            adapter.submit(BrowseAdapter.alphabetical(rows))
            content.post { updatePaging() }
            pendingTransition = null
            return true
        }
        val direction = pendingTransition
        var keptPlace = false
        // Another page gets its own list; rows that are no page must not go into a page's list.
        val another = if (page != null) shownPage != page else direction != null || shownPage != null
        if (another) {
            val kept = page?.let { keptLists[it] }
            keptPlace = kept != null && kept.page == page
            val next = if (keptPlace) kept!! else newList()
            next.page = page
            if (page != null) keptLists[page] = next
            switchList(next, direction)
        } else {
            if (sortedBase != null) { sortedBase = null; sortedKey = null; sortedScroll = null; updateToolbar() }
            if (page != null) keptLists[page] = list
        }
        // Cross-fading entries that read the same (apps hand out new ids or art addresses on every
        // load), or ones still on their way in, would look like the transition playing again.
        content.itemAnimator = if (refresh && listSettled() && texts(adapter.rows) != texts(rows)) list.animator else null
        val changed = adapter.submit(rows)
        // The paging column too, not only after the layout: see updateAlphaFab.
        updatePaging()
        // A list that comes back stays put, unless the page is entered anew (a push).
        if (scrollToTop && !(keptPlace && direction != 1) && (changed || direction != null)) content.scrollToPosition(0)
        content.post { updatePaging() }
        pendingTransition = null
        return keptPlace
    }

    private fun showMessage(
        text: String,
        action: Pair<String, () -> Unit>? = null,
        action2: Pair<String, () -> Unit>? = null,
        action3: Pair<String, () -> Unit>? = null,
    ) {
        stopAwaiting()
        startup.dismiss()
        clearEntries(0)
        hideLoading(fade = false)
        messageBox.isVisible = true
        messageText.text = text
        for ((btn, a) in listOf(messageAction to action, messageAction2 to action2, messageAction3 to action3)) {
            btn.isVisible = a != null
            if (a != null) {
                btn.text = a.first
                btn.setOnClickListener { a.second() }
            }
        }
    }

    /** Explains a failure that comes from this app's Android Auto setup. False if it doesn't. */
    private fun showSetupProblem(refused: Boolean): Boolean {
        val problem = SetupProblem.diagnose(this, app.label, refused) ?: return false
        showMessage(problem.message, problem.fixes.first(),
            problem.fixes.getOrNull(1) ?: (getString(R.string.open_app, app.label) to { openMediaApp() }))
        return true
    }

    private fun openMediaApp() {
        packageManager.getLaunchIntentForPackage(app.packageName)?.let {
            startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private companion object {
        /** What the recognizer is told of the screen: no more names than this, none longer. */
        const val MAX_NAMES = 100
        const val MAX_NAME_LENGTH = 60
        const val QUEUE_ID_PREFIX = "queue:"
        const val MAX_TABS = 4
        const val MORE_ID = "testauto:more"
        const val SETTINGS_ID = "testauto:settings"
        /** Media ids of apps' own settings folders: Morphe's patched YT Music. */
        val SETTINGS_FOLDER_IDS = setOf("morphe:aa:settings")
        const val KEY_SETTINGS_INTENT = "androidx.media.BrowserRoot.Extras.APPLICATION_PREFERENCES_USING_CAR_APP_LIBRARY_INTENT"
        const val AUTO_OPEN_WINDOW_MS = 5000L
        const val BANNER_MS = 5000L
        const val TOAST_MS = 2000L

        /** Each app's error already flashed, kept while its screen is left or built again. */
        private val shownBanners = HashMap<String, String>()
        /** How long a page without entries counts as still loading. */
        const val EMPTY_GRACE_MS = 4000L
        /** How long an app may leave a page unanswered before a retry is offered. */
        const val LOADING_PATIENCE_MS = 20_000L
        const val TAG = "TestAutoMedia"
        const val KEPT_PAGES = 24
        /** Between building one hidden tab and the next, so that input gets its turn. */
        const val BUILD_PAUSE_MS = 120L
        const val PUSH_MS = 220L
        /** Pages whose lists stay built: the tabs and a few levels below. */
        const val KEPT_LISTS = 7
        const val REFRESH_FADE_MS = 220L
        const val SEARCH_FADE_MS = 240L
        /** Over the playback view, under the launcher, the error panel and the banner. */
        const val QUEUE_Z = 0.5f
        const val NO_QUEUE_ID = -1L
        /** Below this many items Android Auto shows a scrollbar instead of the paging/A-Z column. */
        const val PAGING_MIN_ITEMS = 10
        /** Below this width the browse page drops its paging column. */
        const val NARROW_DP = 560
    }
}
