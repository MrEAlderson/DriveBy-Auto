package de.marcely.testauto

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
import android.widget.ProgressBar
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
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import de.marcely.testauto.BrowseAdapter.Companion.number
import kotlin.math.max

/**
 * Android Auto media screen for one media app. Which app is decided purely by the launch intent,
 * so a single activity class serves every shortcut; each runs in its own document task.
 *
 * Mirrors Android Auto's media behaviour: opens into the playback view when the app is already
 * playing, root browsable children become toolbar tabs, picking something to play switches to the
 * playback view, custom actions fill the skip slots unless the app reserves them, and a
 * STATE_ERROR takes over the whole app area with the app's resolution action.
 */
class CarActivity : AppCompatActivity(), MediaConnection.Listener {

    private data class Page(val id: String, val title: CharSequence, val style: BrowseAdapter.Companion.Style)

    private enum class Mode { BROWSE, SEARCH, QUEUE }

    private lateinit var app: MediaApp
    private lateinit var conn: MediaConnection
    private lateinit var rail: CarRail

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
    /** The browse page whose rows are in the list, if it is one. */
    private var shownPage: String? = null
    private var mode = Mode.BROWSE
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
    private lateinit var btnPageUp: View
    private lateinit var btnPageDown: View
    private lateinit var btnAlphaJump: View
    private lateinit var btnAlphaFab: View
    private lateinit var alphaOverlay: View
    private lateinit var alphaGrid: android.widget.GridLayout
    private lateinit var content: RecyclerView
    private lateinit var loading: ProgressBar
    private lateinit var messageBox: View
    private lateinit var messageText: TextView
    private lateinit var messageAction: Button
    private lateinit var messageAction2: Button
    private lateinit var errorPanel: View
    private lateinit var errorText: TextView
    private lateinit var errorAction: Button
    private lateinit var banner: TextView
    private val adapter = BrowseAdapter(::onItemClicked)
    private lateinit var grid: GridLayoutManager

    private lateinit var playback: PlaybackPanel
    private lateinit var conversations: de.marcely.testauto.messaging.CarConversations
    private val state: PlaybackStateCompat? get() = playback.state
    private var lastBanner: CharSequence? = null

    /** Android Auto opens a media app into its playback view if it is already playing. */
    private var launchedAt = 0L
    private var autoOpenDone = false
    /** Set after a voice request: show the playback view as soon as the result starts playing. */
    private var openOnPlay = false

    private val hideBanner = Runnable {
        banner.animate().alpha(0f).translationY(16 * resources.displayMetrics.density).setDuration(200)
            .withEndAction { banner.isVisible = false }.start()
    }

    /** Android Auto's motion curve (emphasized decelerate). */
    private val emphasized = android.view.animation.PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    /** Page transition to play on the next content: 1 push, -1 pop, 0 cross-fade, null none. */
    private var pendingTransition: Int? = null

    private val voice = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val query = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            ?: return@registerForActivityResult
        val t = conn.controller?.transportControls
        if (t == null) {
            Toast.makeText(this, R.string.not_connected, Toast.LENGTH_SHORT).show()
        } else {
            openOnPlay = true
            t.playFromSearch(query, null)
        }
    }

    /** The search bar's mic: dictation fills the query and submits it, as in Android Auto. */
    private val dictation = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val query = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            ?: return@registerForActivityResult
        searchField.setText(query)
        runSearch(query)
    }

    /** Live results while typing, debounced. */
    private val liveSearch = Runnable { searchLive(searchField.text.toString()) }

    // ---------------------------------------------------------------- lifecycle

    private var createdWith: Any? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        CarRail.Settings.applyTheme(this)
        createdWith = CarRail.Settings.creationSettings(this)
        super.onCreate(savedInstanceState)
        val resolved = MediaApp.fromIntent(this, intent)
        if (resolved == null) {
            Toast.makeText(this, R.string.shortcut_app_missing, Toast.LENGTH_LONG).show()
            finishAndRemoveTask()
            return
        }
        app = resolved
        setContentView(R.layout.activity_car)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setupWindow()
        bindViews()
        rail = CarRail(this, findViewById(R.id.root), app.packageName, ::startVoice)
        conversations = de.marcely.testauto.messaging.CarConversations(this, findViewById(R.id.media_area)) {
            Toast.makeText(this, it, Toast.LENGTH_SHORT).show()
        }
        applyTaskDescription()
        conn = MediaConnection(this, app, this)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        launchedAt = SystemClock.elapsedRealtime()
        showLoading()
        updateToolbar()
    }

    override fun onStart() {
        super.onStart()
        if (!::conn.isInitialized) return
        if (createdWith != CarRail.Settings.creationSettings(this)) {
            recreate()
            return
        }
        refreshIdentity()
        rail.refresh()
        // The tabs may have been moved in the settings meanwhile.
        if (placeTabs()) bindTabs()
        updateMediaArea(playback.isVisible)
        conn.start()
        conversations.startWatching(exclude = null)
    }

    override fun onStop() {
        // Release the binding while invisible; playback continues inside the media app.
        if (::conn.isInitialized) {
            subscribedId = null
            rootId = null
            rootChildren = null
            conn.stop()
            playback.stop()
            conversations.stopWatching()
            conversations.stopSpeech()
        }
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::playback.isInitialized) return
        rail.applyOrientation()
        playback.applyOrientation()
        updateMediaArea(playback.isVisible)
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
        if (alphaOverlay.isVisible) content.post { showAlphaJump() }
    }

    /** The buttons the layout sizes, again: values-port has larger ones. */
    private fun applyButtonSizes() {
        fun size(v: View, px: Int) { v.layoutParams = v.layoutParams.apply { width = px; height = px } }
        val touch = resources.getDimensionPixelSize(R.dimen.touch)
        listOf(btnBack, btnApp, btnPageUp, btnPageDown).forEach { size(it, touch) }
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
    private fun isNarrow() = resources.configuration.screenWidthDp < NARROW_DP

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
        @Suppress("NewApi")
        if (c != null && KeyEvent.isMediaSessionKey(keyCode) && event != null) {
            return c.dispatchMediaButtonEvent(event)
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun setupWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val root = findViewById<View>(R.id.root)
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
        val icon = appIcon()
        // The Bitmap constructor is deprecated but is the only public way to show another app's icon in recents.
        setTaskDescription(ActivityManager.TaskDescription(getString(R.string.shortcut_label, app.label), icon))
    }

    /** The user may have changed the app's name or icon inside the app meanwhile. */
    private fun refreshIdentity() {
        val label = AppIdentity.label(this, app.packageName) ?: return
        val icon = appIcon()
        if (label == app.label && icon === shownIcon) return
        app = app.copy(label = label)
        applyTaskDescription()
        bindAppIcon(icon)
        playback.bindApp(label, icon)
        updateToolbar()
    }

    private fun appIcon() = ArtLoader.appIcon(this, app.packageName, (resources.displayMetrics.density * 48).toInt())

    private var shownIcon: android.graphics.Bitmap? = null

    private fun bindAppIcon(icon: android.graphics.Bitmap?) {
        shownIcon = icon
        findViewById<ImageView>(R.id.app_icon).setImageBitmap(icon)
        findViewById<ImageView>(R.id.error_icon).setImageBitmap(icon)
    }

    private fun bindViews() {
        val appIcon = appIcon()
        bindAppIcon(appIcon)
        playback = PlaybackPanel(this, findViewById(R.id.now_playing), app.packageName, app.label, appIcon,
            { conn.controller }, object : PlaybackPanel.Callbacks {
                override fun onSourceClicked() = rail.showLauncher(mediaOnly = true)
                override fun onBrowseClicked() = setNowPlayingVisible(false)
                override fun onQueueClicked() = showQueue()
                override fun canSwipeClose() = true
                override fun onSwipeClosed() = setNowPlayingVisible(false)
            })

        headerTitle = findViewById(R.id.header_title)
        searchField = findViewById(R.id.search_field)
        searchBar = findViewById(R.id.search_bar)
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
        mediaArea.clipToOutline = true
        pageColumn = findViewById(R.id.page_column)
        btnPageUp = findViewById(R.id.btn_page_up)
        btnPageDown = findViewById(R.id.btn_page_down)
        btnAlphaJump = findViewById(R.id.btn_alpha_jump)
        btnAlphaFab = findViewById(R.id.btn_alpha_fab)
        alphaOverlay = findViewById(R.id.alpha_overlay)
        alphaGrid = findViewById(R.id.alpha_grid)
        content = findViewById(R.id.content)
        loading = findViewById(R.id.loading)
        messageBox = findViewById(R.id.message_box)
        messageText = findViewById(R.id.message_text)
        messageAction = findViewById(R.id.message_action)
        messageAction2 = findViewById(R.id.message_action2)
        errorPanel = findViewById(R.id.error_panel)
        errorText = findViewById(R.id.error_text)
        errorAction = findViewById(R.id.error_action)
        banner = findViewById(R.id.banner)

        grid = GridLayoutManager(this, 4).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (adapter.isFullWidth(position)) spanCount else 1
            }
        }
        content.layoutManager = grid
        content.adapter = adapter
        content.addItemDecoration(adapter.Divider(this))
        content.setHasFixedSize(true)
        // Changed rows are simply redrawn; the stock animator would cross-fade (flicker) them.
        content.itemAnimator = null
        content.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) {
                val min = resources.getDimensionPixelSize(R.dimen.grid_cell_min)
                val span = max(2, (v.width - v.paddingLeft - v.paddingRight) / min)
                // Changing it inside this layout pass would not take effect until the next one.
                if (span != grid.spanCount) v.post { grid.spanCount = span }
            }
        }

        findViewById<SwipeDismissLayout>(R.id.browse_swipe).apply {
            val page = findViewById<View>(R.id.browse)
            target = { page }
            canDismiss = { mode == Mode.QUEUE && !searchBar.isVisible && !alphaOverlay.isVisible && sortedBase == null }
            onDismiss = {
                flingAway(page) {
                    goBack()
                    page.translationY = 0f
                    // What comes next may be the playback view rising over it, or the page itself.
                    page.alpha = 0f
                    page.animate().alpha(1f).setStartDelay(0).setDuration(FADE_IN_MS).start()
                }
            }
        }

        btnBack.setOnClickListener { goBack() }
        btnApp.setOnClickListener { rail.showLauncher(mediaOnly = true) }
        if (!CarRail.Settings.appSwitcher(this)) { btnApp.isClickable = false; btnApp.background = null }
        btnSearch.setOnClickListener { setSearchVisible(true) }
        findViewById<View>(R.id.btn_search_mic).setOnClickListener { startDictation() }
        btnNowPlaying.setOnClickListener { setNowPlayingVisible(true) }
        btnPageUp.setOnClickListener { pageBy(-1) }
        btnPageDown.setOnClickListener { pageBy(1) }
        btnAlphaJump.setOnClickListener { showAlphaJump() }
        btnAlphaFab.setOnClickListener { showAlphaJump() }
        applyContentPadding()
        alphaOverlay.setOnClickListener { }
        content.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) = updatePaging()
        })
        searchField.setOnEditorActionListener { _, actionId, event ->
            val enter = actionId == EditorInfo.IME_NULL && event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || enter) { runSearch(searchField.text.toString()); true } else false
        }
        searchField.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (!searchBar.isVisible) return
                searchField.removeCallbacks(liveSearch)
                searchField.postDelayed(liveSearch, LIVE_SEARCH_DELAY_MS)
            }
        })
    }

    // ---------------------------------------------------------------- connection callbacks

    override fun onBrowseConnected(rootId: String, rootExtras: Bundle?) {
        this.rootId = rootId
        rootStyle = BrowseAdapter.Companion.Style(1, 1).overriddenBy(rootExtras)
        searchSupported = rootExtras?.getBoolean("android.media.browse.SEARCH_SUPPORTED", true) ?: true
        @Suppress("DEPRECATION")
        settingsIntent = rootExtras?.getParcelable<android.os.Parcelable>(KEY_SETTINGS_INTENT) as? PendingIntent
        updateToolbar()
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
        scrollStates.clear()
        tabs = emptyList()
        hasMoreTab = false
        overflow = emptyList()
        bindTabs()
        searchSupported = false
        updateToolbar()
        val hasAccess = conn.hasSessionAccess()
        showMessage(
            getString(if (hasAccess) R.string.browse_refused_controls else R.string.browse_refused, app.label),
            getString(R.string.open_app, app.label) to { openMediaApp() },
            if (!hasAccess) getString(R.string.grant_access) to {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } else null,
        )
    }

    override fun onControllerChanged(controller: MediaControllerCompat?) = playback.onControllerChanged(controller)

    override fun onPlaybackState(state: PlaybackStateCompat?) {
        playback.bindState(state)
        nowPlayingEq.playing = isPlaying()
        bindError(state)
        // Apps report their state often; only redraw the queue when what it shows changes.
        if (mode == Mode.QUEUE && !searchBar.isVisible && queueShown != queueKey()) showQueue()
        updateMediaVisibility()
    }

    override fun onMetadata(metadata: MediaMetadataCompat?) {
        playback.bindMetadata(metadata)
        updateMediaVisibility()
    }

    // ---------------------------------------------------------------- browsing

    private val rootCallback = object : MediaBrowserCompat.SubscriptionCallback() {
        override fun onChildrenLoaded(parentId: String, children: MutableList<MediaItem>) {
            val root = rootId ?: return
            if (parentId != root) return
            // Android Auto 18 (gearhead mdw): browsable root items become tabs. Playable root items,
            // a settings screen, or more than four tabs add its own "More" tab after the first three.
            val browsable = children.filter { !it.isPlayable }
            val playable = children.filter { it.isPlayable }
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
            if (!tabsChanged && stack.isNotEmpty()) {
                // A flat root (no tabs, e.g. AIMP) is itself the visible page: redraw it when it's
                // showing, or Back to it would keep the spinner forever.
                if (tabs.isEmpty() && stack.last().id == root && mode == Mode.BROWSE) renderPage(stack.last(), children)
                updateToolbar()
                return
            }
            if (tabs.isEmpty()) {
                // Flat root: render it as the first page.
                if (stack.isEmpty() || stack.first().id == root) {
                    stack.clear()
                    stack.addLast(Page(root, app.label, rootStyle))
                    renderPage(stack.last(), children)
                }
            } else {
                selectTab(selectedTab.coerceIn(0, tabCount() - 1), force = true)
            }
        }

        override fun onError(parentId: String) {
            showMessage(getString(R.string.load_failed), getString(R.string.retry) to { reconnect() })
        }
    }

    private val pageCallback = object : MediaBrowserCompat.SubscriptionCallback() {
        override fun onChildrenLoaded(parentId: String, children: MutableList<MediaItem>) {
            val page = stack.lastOrNull() ?: return
            if (parentId != page.id || mode != Mode.BROWSE) return
            pages[parentId] = children.toList()
            renderPage(page, children)
        }

        override fun onError(parentId: String) {
            if (parentId == stack.lastOrNull()?.id) {
                showMessage(getString(R.string.load_failed), getString(R.string.retry) to { stack.lastOrNull()?.let { openPage(it, false) } })
            }
        }
    }

    private fun selectTab(index: Int, force: Boolean = false) {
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
                if (shownPage == it) shownPage = null
            }
        }
        selectedTab = index
        preSearchRows = null
        // A tab tap (even on the selected tab) ends the jump-to-letter view.
        if (!force) { sortedBase = null; sortedKey = null; sortedScroll = null }
        val page = if (hasMoreTab && index == tabs.size) {
            Page(MORE_ID, getString(R.string.tabs_overflow), rootStyle)
        } else {
            val tab = tabs.getOrNull(index) ?: return
            Page(tab.mediaId ?: return, tab.description.title ?: "", rootStyle.overriddenBy(tab.description.extras))
        }
        pendingTransition = 0
        stack.clear()
        mode = Mode.BROWSE
        searchQuery = null
        setSearchVisible(false)
        // The tab bar answers the tap at once.
        bindTabs()
        content.animate().cancel()
        if (force || !content.isVisible) {
            openPage(page, push = true)
            return
        }
        // A tab change: the old entries fade out before the new ones come.
        content.animate().alpha(0f).translationX(0f).setStartDelay(0).setDuration(FADE_OUT_MS).withLayer().withEndAction {
            // Unless something else was opened in the meantime.
            if (stack.isEmpty() && mode == Mode.BROWSE) openPage(page, push = true)
        }.start()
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
        val kept = if (id == rootId && tabs.isEmpty()) rootChildren else pages[id]
        if (kept != null) renderPage(page, kept) else showLoading()
        // Apps don't answer a repeated subscription to the same id: drop it so the page reloads.
        if (subscribedId == id && id != rootId) conn.unsubscribe(id)
        subscribedId = id
        if (id == rootId) conn.subscribe(id, rootCallback) else conn.subscribe(id, pageCallback)
    }

    private fun renderPage(page: Page, children: List<MediaItem>) {
        headerTitle.text = page.title
        updateToolbar()
        if (children.isEmpty()) {
            showMessage(getString(R.string.empty))
            return
        }
        // Returning to a page (or its tab) finds it where it was left.
        val returning = pendingTransition == 0 || pendingTransition == -1
        val entering = pendingTransition != null
        showContent(BrowseAdapter.buildRows(children, page.style), scrollToTop = entering || shownPage != page.id)
        if (returning && sortedBase == null) scrollStates[page.id]?.let { grid.onRestoreInstanceState(it) }
        shownPage = page.id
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
        if (rows.isEmpty()) showMessage(getString(R.string.empty)) else showContent(rows)
    }

    private fun android.graphics.drawable.Drawable.toBitmap(px: Int): android.graphics.Bitmap {
        val b = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
        setBounds(0, 0, px, px)
        draw(android.graphics.Canvas(b))
        return b
    }

    private fun hasSettings() = CarRail.Settings.showSettingsTab(this) &&
        (settingsIntent != null || app.settingsService != null)

    private fun openSettings() {
        val own = MediaApp.settingsOf(app)
        if (own != null) {
            startActivity(Shortcuts.launchIntent(this, own))
            return
        }
        try { settingsIntent?.send() } catch (_: PendingIntent.CanceledException) {}
    }

    private fun onItemClicked(item: MediaItem) {
        when {
            item.mediaId == SETTINGS_ID -> openSettings()
            mode == Mode.QUEUE -> {
                item.mediaId?.removePrefix(QUEUE_ID_PREFIX)?.toLongOrNull()?.let {
                    conn.controller?.transportControls?.skipToQueueItem(it)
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
                    Toast.makeText(this, R.string.not_connected, Toast.LENGTH_SHORT).show()
                } else {
                    // Android Auto switches to the playback view as soon as something is picked.
                    t.playFromMediaId(item.mediaId, null)
                    setNowPlayingVisible(true)
                }
            }
        }
    }

    private fun goBack() {
        when {
            alphaOverlay.isVisible -> hideAlphaJump()
            rail.isLauncherShowing -> rail.hideLauncher()
            conversations.handleBack() -> {}
            searchBar.isVisible -> closeSearchBar()
            playback.isVisible && playback.closeOverflow() -> {}
            playback.isVisible -> setNowPlayingVisible(false)
            sortedBase != null -> leaveSorted()
            // The queue belongs to the playback view it was opened from.
            mode == Mode.QUEUE && hasMedia() -> setNowPlayingVisible(true)
            mode != Mode.BROWSE -> {
                setSearchVisible(false)
                pendingTransition = -1
                mode = Mode.BROWSE
                searchQuery = null
                preSearchRows = null
                reopenPage()
                bindTabs()
            }
            stack.size > 1 -> {
                stack.removeLast()
                pendingTransition = -1
                openPage(stack.last(), push = false)
            }
            else -> moveTaskToBack(true)
        }
    }

    /** Root: app icon + tabs (or app name). Deeper / search / queue: back arrow + title. */
    private fun updateToolbar() {
        val searching = searchBar.isVisible
        val picking = alphaOverlay.isVisible
        // Android Auto keeps the app icon and tabs over a tab page's letter-sorted view; a tab tap leaves it.
        val deep = mode != Mode.BROWSE || stack.size > 1 || searching || picking
        btnBack.isVisible = deep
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
            mode == Mode.QUEUE -> conn.controller?.queueTitle ?: getString(R.string.queue)
            !deep && (tabCount() == 0 || tabsAtBottom) -> if (showTitle) app.label else ""
            else -> stack.lastOrNull()?.title ?: if (showTitle) app.label else ""
        }
        // The app's name opens the switcher, like its icon.
        if (!deep && showTitle && headerTitle.isVisible && CarRail.Settings.appSwitcher(this)) {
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
        val d = resources.displayMetrics.density
        btnSearch.translationY = if (showNowPlaying) 0f else 73f * d

        btnSearch.setBackgroundResource(R.drawable.bg_fab_secondary)
        btnSearch.imageTintList = ColorStateList.valueOf(getColor(R.color.car_fab_icon))
    }

    private fun tabCount() = tabs.size + if (hasMoreTab) 1 else 0

    /** With nothing else to put in "More", Android Auto's last tab is Settings itself. */
    private fun settingsTab() = hasMoreTab && overflow.isEmpty() && hasSettings()

    /** Tabs share the app bar evenly: icon above label, a pill marks the selected one. */
    private fun bindTabs() {
        tabBar.removeAllViews()
        val size = resources.getDimensionPixelSize(R.dimen.app_bar_tab_icon)
        // Like Android Auto, icons are shown only if every tab has one.
        val hasIcons = tabs.all { it.description.iconBitmap != null || it.description.iconUri != null }
        // Setting: force icons-only (hide text labels) when the user opts in.
        val iconsOnly = CarRail.Settings.tabsIconsOnly(this)
        val icons = hasIcons || iconsOnly
        for (i in 0 until tabCount()) {
            val tab = tabs.getOrNull(i)
            val label = tab?.description?.title ?: getString(if (settingsTab()) R.string.settings else R.string.tabs_overflow)
            CarTabs.add(tabBar, label, selected = i == selectedTab && mode == Mode.BROWSE, showIcon = icons, showLabel = !iconsOnly,
                bindIcon = {
                    if (tab == null) it.setImageResource(if (settingsTab()) R.drawable.ic_settings else R.drawable.ic_more)
                    else ArtLoader.load(it, tab.description, size, R.drawable.ic_library, skeleton = false)
                }) { selectTab(i) }
        }
        updateToolbar()
    }

    // ---------------------------------------------------------------- paging column

    private fun pageBy(dir: Int) {
        val step = (content.height - content.paddingBottom).coerceAtLeast(content.height / 2)
        content.smoothScrollBy(0, dir * (step * 0.9f).toInt())
    }

    private fun updatePaging() {
        val up = content.canScrollVertically(-1)
        val down = content.canScrollVertically(1)
        // Android Auto: long browse pages get the paging column with the A-Z button; short pages
        // and search results only a thin scrollbar.
        val items = adapter.rows.count { it is BrowseAdapter.Row.Item }
        val long = mode == Mode.BROWSE && !searchBar.isVisible && items >= PAGING_MIN_ITEMS
        // Narrow screens scroll by touch; the column would cost a fifth of the width. The A-Z jump
        // moves to the floating buttons there.
        val column = long && !isNarrow()
        pageColumn.isVisible = column
        content.isVerticalScrollBarEnabled = !column
        // Respect the "show A-Z button" setting.
        val azEnabled = CarRail.Settings.showAzButton(this)
        val jump = azEnabled && sections().size >= 2
        btnAlphaFab.isVisible = long && isNarrow() && jump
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
        val present = sections()
        alphaGrid.removeAllViews()
        val d = resources.displayMetrics.density
        // The keys start where the page's content starts (at the screen edge margin when narrow).
        val start = if (isNarrow()) (16 * d).toInt() else (content.left + content.paddingLeft + 12 * d).toInt()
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
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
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
        alphaOverlay.isVisible = true
        updateToolbar()
    }

    private fun hideAlphaJump() {
        alphaOverlay.isVisible = false
        updateToolbar()
    }

    /**
     * Picking a letter turns the page into an alphabetical list with a header per section, scrolled
     * to the picked one; Back returns to the page as it was.
     */
    private fun jumpTo(section: String) {
        alphaOverlay.isVisible = false
        if (sortedBase == null) {
            sortedBase = adapter.rows
            sortedScroll = grid.onSaveInstanceState()
            sortedKey = pageKey()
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
        val imm = getSystemService(InputMethodManager::class.java)
        searchField.removeCallbacks(liveSearch)
        if (visible) {
            if (searchBar.isVisible) return
            setNowPlayingVisible(false)
            if (mode == Mode.BROWSE && adapter.rows.isNotEmpty()) {
                preSearchRows = adapter.rows
            }
            alphaOverlay.isVisible = false
            searchBar.isVisible = true
            searchField.text = null
            pendingTransition = 0
            showContent(emptyList())
            applySearchMode(imm)
        } else {
            searchBar.isVisible = false
            imm.hideSoftInputFromWindow(searchField.windowToken, 0)
        }
        updateToolbar()
    }

    /**
     * Configures the search bar's keyboard / mic button according to the current [CarRail.Settings.SearchMode]
     * and launches dictation when the mode calls for it.
     */
    private fun applySearchMode(imm: InputMethodManager) {
        val mode = CarRail.Settings.searchMode(this)
        val micBtn = findViewById<android.widget.ImageButton>(R.id.btn_search_mic)
        when (mode) {
            CarRail.Settings.SearchMode.TEXT -> {
                // Classic behaviour: show keyboard, mic button for optional dictation.
                micBtn.setImageResource(R.drawable.ic_mic)
                micBtn.setOnClickListener { startDictation() }
                searchField.requestFocus()
                imm.showSoftInput(searchField, 0)
            }
            CarRail.Settings.SearchMode.VOICE,
            CarRail.Settings.SearchMode.VOICE_WHILE_DRIVING -> {
                // Swap: show keyboard icon so the user can switch to text; start dictation now.
                micBtn.setImageResource(R.drawable.ic_keyboard)
                micBtn.setOnClickListener {
                    // Keyboard button: switch to text input.
                    micBtn.setImageResource(R.drawable.ic_mic)
                    micBtn.setOnClickListener { startDictation() }
                    searchField.requestFocus()
                    imm.showSoftInput(searchField, 0)
                }
                // For VOICE_WHILE_DRIVING we still jump straight into dictation.
                startDictation()
            }
        }
    }

    /** Back from the search bar: what was showing before it opened. */
    private fun closeSearchBar() {
        setSearchVisible(false)
        pendingTransition = -1
        when {
            mode == Mode.SEARCH -> showContent(searchRows)
            mode == Mode.QUEUE -> showQueue()
            preSearchRows != null -> {
                showContent(preSearchRows!!)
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
        stack.lastOrNull()?.let { openPage(it, push = false) } ?: showMessage(getString(R.string.empty))
    }

    private fun searchLive(query: String) {
        if (!searchBar.isVisible) return
        if (query.isBlank()) { showContent(emptyList()); return }
        conn.search(query, object : MediaBrowserCompat.SearchCallback() {
            override fun onSearchResult(q: String, extras: Bundle?, items: MutableList<MediaItem>) {
                if (!searchBar.isVisible || searchField.text.toString() != q) return
                showContent(BrowseAdapter.buildRows(items, searchStyle(extras), forceParent = true, groups = false), animate = false)
            }
        })
    }

    /** Search results follow only the hints the app gives for the whole result set (list by default). */
    private fun searchStyle(extras: Bundle?) = BrowseAdapter.Companion.Style(1, 1).overriddenBy(extras)

    private fun runSearch(query: String) {
        if (query.isBlank()) return
        setSearchVisible(false)
        mode = Mode.SEARCH
        searchQuery = query
        searchRows = emptyList()
        preSearchRows = null
        pendingTransition = 1
        updateToolbar()
        bindTabs()
        showLoading()
        val started = conn.search(query, object : MediaBrowserCompat.SearchCallback() {
            override fun onSearchResult(q: String, extras: Bundle?, items: MutableList<MediaItem>) {
                if (mode != Mode.SEARCH || q != searchQuery) return
                searchRows = BrowseAdapter.buildRows(items, searchStyle(extras), forceParent = true)
                if (searchBar.isVisible) return
                if (items.isEmpty()) showMessage(getString(R.string.no_results)) else showContent(searchRows)
            }
            override fun onError(q: String, extras: Bundle?) {
                if (mode != Mode.SEARCH) return
                // Fall back to voice-style search, which many apps support even without browse search.
                openOnPlay = true
                conn.controller?.transportControls?.playFromSearch(q, null)
                showMessage(getString(R.string.search_played))
            }
        })
        if (!started) {
            openOnPlay = true
            conn.controller?.transportControls?.playFromSearch(query, null)
            showMessage(getString(R.string.search_played))
        }
    }

    private fun startDictation() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        try {
            dictation.launch(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.voice_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    /** What the queue page was last drawn from. */
    private var queueShown: Any? = null

    private fun queueKey(queue: List<android.support.v4.media.session.MediaSessionCompat.QueueItem> = conn.controller?.queue.orEmpty()): Any =
        Triple(state?.activeQueueItemId, isPlaying(), queue.map { it.queueId to it.description.title?.toString() })

    private fun showQueue() {
        // Fetched from the media app each time it is asked for: once is enough.
        val queue = conn.controller?.queue.orEmpty()
        queueShown = queueKey(queue)
        setNowPlayingVisible(false)
        if (mode != Mode.QUEUE) pendingTransition = 1
        mode = Mode.QUEUE
        setSearchVisible(false)
        headerTitle.text = conn.controller?.queueTitle ?: getString(R.string.queue)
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

    private fun startVoice() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_prompt))
        try {
            voice.launch(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.voice_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    // ---------------------------------------------------------------- playback view

    private fun setNowPlayingVisible(visible: Boolean) {
        if (visible) {
            rail.hideLauncher()
            if (mode == Mode.QUEUE) {
                // The browser goes back to its page underneath.
                mode = Mode.BROWSE
                reopenPage()
                bindTabs()
            }
        }
        playback.setVisible(visible)
        updateMediaArea(visible)
    }

    private fun updateMediaArea(nowPlayingVisible: Boolean) {
        if (!::mediaArea.isInitialized) return
        mediaArea.clipToOutline = !nowPlayingVisible
        val lp = mediaArea.layoutParams as? android.view.ViewGroup.MarginLayoutParams ?: return
        lp.setMargins(0, 0, 0, 0)
        mediaArea.layoutParams = lp
    }

    private fun isPlaying() = playback.isPlaying

    private fun hasMedia() = playback.hasMedia

    private fun updateMediaVisibility() {
        val has = hasMedia()
        // The now-playing square keeps the app's colour (Android Auto 18).
        updateFabs()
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
            errorText.text = msg
            val extras = state.extras
            val label = extras?.getString("android.media.extras.ERROR_RESOLUTION_ACTION_LABEL")
            @Suppress("DEPRECATION")
            val pi = extras?.getParcelable<PendingIntent>("android.media.extras.ERROR_RESOLUTION_ACTION_INTENT")
            if (label != null && pi != null) {
                errorAction.text = label
                errorAction.setOnClickListener {
                    try { pi.send() } catch (_: PendingIntent.CanceledException) { openMediaApp() }
                }
            } else {
                errorAction.text = getString(R.string.open_app, app.label)
                errorAction.setOnClickListener { openMediaApp() }
            }
            return
        }
        // Non-fatal errors only flash a short message, once per distinct message.
        if (!msg.isNullOrBlank() && msg != lastBanner) {
            banner.text = msg
            banner.isVisible = true
            banner.alpha = 0f
            banner.translationY = 16 * resources.displayMetrics.density
            banner.animate().alpha(1f).translationY(0f).setDuration(220).setInterpolator(emphasized).start()
            banner.removeCallbacks(hideBanner)
            banner.postDelayed(hideBanner, BANNER_MS)
        }
        lastBanner = msg
    }

    // ---------------------------------------------------------------- view state helpers

    private fun showLoading() {
        loading.isVisible = true
        messageBox.isVisible = false
        content.isVisible = false
    }

    private fun showContent(rows: List<BrowseAdapter.Row>, scrollToTop: Boolean = true, animate: Boolean = true) {
        loading.isVisible = false
        messageBox.isVisible = false
        content.isVisible = true
        // A faded-out page that gets no entrance of its own must not stay invisible.
        if (pendingTransition == null && content.alpha == 0f) content.alpha = 1f
        if (sortedBase != null && sortedKey == pageKey()) {
            // The app refreshed the page while its jump-to-letter view is showing: stay sorted.
            sortedBase = rows
            adapter.submit(BrowseAdapter.alphabetical(rows))
            content.post { updatePaging() }
            pendingTransition = null
            return
        }
        if (sortedBase != null) { sortedBase = null; sortedKey = null; sortedScroll = null; updateToolbar() }
        else shownPage?.let { id -> grid.onSaveInstanceState()?.let { scrollStates[id] = it } }
        shownPage = null
        val changed = adapter.submit(rows)
        if (scrollToTop && (changed || pendingTransition != null)) content.scrollToPosition(0)
        content.post { updatePaging() }
        if (!animate) pendingTransition = null
        pendingTransition?.let { dir ->
            // Push slides in from the end, pop from the start, tab switches fade.
            content.animate().cancel()
            content.alpha = 0f
            content.translationX = dir * 48 * resources.displayMetrics.density
            content.animate().alpha(1f).translationX(0f).setStartDelay(0).setDuration(if (dir == 0) FADE_IN_MS else PUSH_MS)
                .setInterpolator(emphasized).withLayer().start()
        }
        pendingTransition = null
    }

    private fun showMessage(
        text: String,
        action: Pair<String, () -> Unit>? = null,
        action2: Pair<String, () -> Unit>? = null,
    ) {
        loading.isVisible = false
        content.isVisible = false
        messageBox.isVisible = true
        messageText.text = text
        for ((btn, a) in listOf(messageAction to action, messageAction2 to action2)) {
            btn.isVisible = a != null
            if (a != null) {
                btn.text = a.first
                btn.setOnClickListener { a.second() }
            }
        }
    }

    private fun openMediaApp() {
        packageManager.getLaunchIntentForPackage(app.packageName)?.let {
            startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private companion object {
        const val QUEUE_ID_PREFIX = "queue:"
        const val MAX_TABS = 4
        const val MORE_ID = "testauto:more"
        const val SETTINGS_ID = "testauto:settings"
        const val KEY_SETTINGS_INTENT = "androidx.media.BrowserRoot.Extras.APPLICATION_PREFERENCES_USING_CAR_APP_LIBRARY_INTENT"
        const val AUTO_OPEN_WINDOW_MS = 5000L
        const val BANNER_MS = 5000L
        const val KEPT_PAGES = 24
        const val FADE_OUT_MS = 70L
        const val FADE_IN_MS = 150L
        const val PUSH_MS = 220L
        const val NO_QUEUE_ID = -1L
        /** Below this many items Android Auto shows a scrollbar instead of the paging/A-Z column. */
        const val PAGING_MIN_ITEMS = 10
        /** Below this width the browse page drops its paging column. */
        const val NARROW_DP = 560
        const val LIVE_SEARCH_DELAY_MS = 300L
    }
}
