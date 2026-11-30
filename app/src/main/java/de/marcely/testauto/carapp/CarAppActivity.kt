@file:SuppressLint("RestrictedApi")

package de.marcely.testauto.carapp

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.car.app.IOnDoneCallback
import androidx.car.app.ISurfaceCallback
import androidx.car.app.OnDoneCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.Alert
import androidx.car.app.model.AlertCallback
import androidx.car.app.media.model.MediaPlaybackTemplate
import androidx.car.app.model.TabTemplate
import androidx.car.app.model.Template
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.SectionedItemTemplate
import androidx.car.app.model.TemplateWrapper
import androidx.car.app.serialization.Bundleable
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import de.marcely.testauto.ArtLoader
import de.marcely.testauto.CarRail
import de.marcely.testauto.EqualizerView
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import de.marcely.testauto.MediaApp
import de.marcely.testauto.AppIdentity
import de.marcely.testauto.PlaybackPanel
import de.marcely.testauto.R
import de.marcely.testauto.SpoofBridge
import de.marcely.testauto.SwipeDismissLayout
import de.marcely.testauto.SquareImageView
import de.marcely.testauto.messaging.CarConversations
import java.text.DateFormat
import java.util.Date

/**
 * Android Auto screen for one Car App Library app (WhatsApp, navigation, POI, charging, IoT…).
 * Hosts the app via [CarAppHost], renders its templates with [TemplateRenderer], gives map apps
 * a surface, and handles messaging the way Android Auto does: reading conversations aloud and
 * replying by voice.
 */
class CarAppActivity : AppCompatActivity(), CarAppHost.Listener, TemplateRenderer.Callbacks {

    private lateinit var app: MediaApp
    private lateinit var host: CarAppHost
    private lateinit var renderer: TemplateRenderer
    private lateinit var rail: CarRail
    private var appIcon: Bitmap? = null

    private lateinit var area: FrameLayout
    private lateinit var surface: SurfaceView
    private lateinit var templateHost: SwipeDismissLayout
    private lateinit var overlayHost: FrameLayout
    private lateinit var statusBox: View
    private lateinit var statusText: TextView
    private lateinit var statusActions: LinearLayout
    private lateinit var banner: TextView

    private var current: TemplateWrapper? = null
    /** The view showing [current]; others in the host are on their way out. */
    private var topView: View? = null
    /** The screens left behind, by stack depth, to go back to without waiting for the app. */
    private val behind = HashMap<Int, Pair<TemplateWrapper, View>>()
    /** The tabs seen so far, by content id: switching back to one is immediate. */
    private val tabScreens = HashMap<String, Pair<TemplateWrapper, View>>()
    /** What [topView] was drawn for, besides its template; null to have it drawn anew. */
    private var drawnFor: Any? = null
    /** Until then (uptime) the app's updates wait, so that they don't disturb an animation. */
    private var quietUntil = 0L
    /** An update from the app that is waiting. */
    private var waiting: TemplateWrapper? = null
    private val showWaiting = Runnable { waiting?.let { waiting = null; show(it) } }
    private var currentDepth = 0
    /** Where [current] was drawn with its tabs. */
    private var renderedTabsAtBottom = false
    private var surfaceCallback: ISurfaceCallback? = null
    private var surfaceReady = false
    private var alertView: View? = null
    private lateinit var conversations: CarConversations

    // Templated media apps: Android Auto's playback view, fed by the session the app registers.
    private lateinit var playback: PlaybackPanel
    private var mediaController: MediaControllerCompat? = null
    private val mediaCallback = object : MediaControllerCompat.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackStateCompat?) {
            playback.bindState(state)
            updateEqualizers(templateHost)
        }
        override fun onMetadataChanged(metadata: MediaMetadataCompat?) = playback.bindMetadata(metadata)
        override fun onQueueChanged(queue: MutableList<MediaSessionCompat.QueueItem>?) = playback.onControllerChanged(mediaController)
        override fun onSessionDestroyed() = bindMediaController(null)
    }

    private val emphasized = PathInterpolator(0.2f, 0f, 0f, 1f)
    private val hideBanner = Runnable { banner.animate().alpha(0f).setDuration(200).withEndAction { banner.isVisible = false } }

    // ---------------------------------------------------------------- lifecycle

    private var createdWith: Any? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        de.marcely.testauto.CarRail.Settings.applyTheme(this)
        createdWith = CarRail.Settings.creationSettings(this)
        super.onCreate(savedInstanceState)
        val resolved = MediaApp.fromIntent(this, intent)
        if (resolved == null || !resolved.isCarApp) {
            Toast.makeText(this, R.string.shortcut_app_missing, Toast.LENGTH_LONG).show()
            finishAndRemoveTask()
            return
        }
        app = resolved
        // This app version's own media car screen failed before: go straight to the classic one.
        if (CalFallback.isBroken(this, app) && openClassicMedia()) return
        setContentView(R.layout.activity_car_app)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setupWindow()
        appIcon = loadAppIcon()
        applyTaskDescription()

        area = findViewById(R.id.app_area)
        surface = findViewById(R.id.surface)
        templateHost = findViewById(R.id.template_host)
        overlayHost = findViewById(R.id.overlay_host)
        statusBox = findViewById(R.id.status_box)
        statusText = findViewById(R.id.status_text)
        statusActions = findViewById(R.id.status_actions)
        banner = findViewById(R.id.banner)
        findViewById<ImageView>(R.id.status_icon).setImageBitmap(appIcon)

        rail = CarRail(this, findViewById(R.id.root), app.packageName, onMic = null,
            recentSlot = if (app.isNav) "nav" else null)
        renderer = TemplateRenderer(this, appIcon, this)
        conversations = CarConversations(this, overlayHost) { onToast(it, Toast.LENGTH_SHORT) }
        val panelView = layoutInflater.inflate(R.layout.view_now_playing, overlayHost, false)
        playback = PlaybackPanel(this, panelView, app.packageName, app.label, appIcon, { mediaController },
            object : PlaybackPanel.Callbacks {
                override fun onSourceClicked() = rail.showLauncher(mediaOnly = true)
                override fun onBrowseClicked() = goBack()
                override fun onQueueClicked() = hidePlaybackOverlay()
                // As one of the app's screens it is swiped away like any other (setupSwipeBack).
                override fun canSwipeClose() = playbackOverlaid()
                override fun onSwipeClosed() = hidePlaybackOverlay()
            }, templated = true)
        host = CarAppHost(this, app.component, this)
        setupSurface()
        setupSwipeBack()
        showConnectingDelayed()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        area.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) host.configuration = carConfiguration()
        }
    }

    override fun onStart() {
        super.onStart()
        if (!::host.isInitialized) return
        if (createdWith != CarRail.Settings.creationSettings(this)) {
            recreate()
            return
        }
        refreshIdentity()
        rail.refresh()
        host.configuration = carConfiguration()
        host.start()
        // The tabs may have been moved in the settings meanwhile.
        if (renderedTabsAtBottom != CarRail.Settings.tabsAtBottom(this)) current?.let { onTemplate(it) }
        conversations.startWatching(exclude = app.packageName)
    }

    private fun loadAppIcon() = ArtLoader.appIcon(this, app.packageName, (resources.displayMetrics.density * 72).toInt())

    @Suppress("DEPRECATION")
    private fun applyTaskDescription() =
        setTaskDescription(ActivityManager.TaskDescription(getString(R.string.shortcut_label, app.label), appIcon))

    /** The user may have changed the app's name or icon inside the app meanwhile. */
    private fun refreshIdentity() {
        val label = AppIdentity.label(this, app.packageName) ?: return
        val icon = loadAppIcon()
        if (label == app.label && icon === appIcon) return
        app = app.copy(label = label)
        appIcon = icon
        renderer.appIcon = icon
        forgetScreens()
        applyTaskDescription()
        findViewById<ImageView>(R.id.status_icon).setImageBitmap(icon)
        playback.bindApp(label, icon)
        current?.let { onTemplate(it) }
    }

    override fun onResume() {
        super.onResume()
        if (::host.isInitialized) host.resume()
    }

    override fun onPause() {
        if (::host.isInitialized) host.pause()
        super.onPause()
    }

    override fun onStop() {
        if (::host.isInitialized) {
            host.stop()
            // The next connection brings new screens; what is shown can't be kept for them.
            forgetScreens()
            drawnFor = null
        }
        if (::playback.isInitialized) { bindMediaController(null); playback.stop() }
        if (::conversations.isInitialized) { conversations.stopWatching(); conversations.stopSpeech() }
        super.onStop()
    }

    override fun onDestroy() {
        if (::statusBox.isInitialized) statusBox.removeCallbacks(showConnecting)
        if (::conversations.isInitialized) conversations.destroy()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (::host.isInitialized) host.newIntent(Intent(intent).setComponent(app.component))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::playback.isInitialized) return
        rail.applyOrientation()
        playback.applyOrientation()
        forgetScreens() // drawn for the old shape
        // Lay the current screen out again for the new shape (same template: no animation).
        current?.let { onTemplate(it) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun setupWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(i.left, i.top, i.right, maxOf(i.bottom, ime.bottom))
            insets
        }
        hideSystemBars()
    }

    private fun hideSystemBars() = WindowInsetsControllerCompat(window, window.decorView).run {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
    }

    /** The car display the app is told it runs on: this area, night mode, car UI mode. */
    private fun carConfiguration(): Configuration = Configuration(resources.configuration).apply {
        val d = resources.displayMetrics.density
        if (area.width > 0) {
            screenWidthDp = (area.width / d).toInt()
            screenHeightDp = (area.height / d).toInt()
            smallestScreenWidthDp = minOf(screenWidthDp, screenHeightDp)
        }
        uiMode = Configuration.UI_MODE_TYPE_CAR or Configuration.UI_MODE_NIGHT_YES
        orientation = Configuration.ORIENTATION_LANDSCAPE
    }

    private fun goBack() {
        when {
            rail.isLauncherShowing -> rail.hideLauncher()
            conversations.handleBack() -> {}
            playbackOverlaid() && playback.isVisible -> if (!playback.closeOverflow()) hidePlaybackOverlay()
            alertView != null -> dismissAlert(alertView!!.tag as Alert, AlertCallback.REASON_USER_ACTION)
            currentDepth > 1 -> back()
            else -> moveTaskToBack(true)
        }
    }

    /**
     * One screen back. The app answers in its own time, so when leaving the playback view the
     * screen that was there before comes back right away; the app's answer then updates it.
     */
    private fun back() {
        val leaving = topView
        if (leaving != null && current?.template is MediaPlaybackTemplate) {
            revealPrevious()?.let { previous ->
                // From underneath: the playback view slides away from over it.
                showPrevious(previous)
                leaving.animate().alpha(0f).translationY(leaving.height * 0.1f).setStartDelay(0).setDuration(PUSH_MS)
                    .setInterpolator(emphasized).withLayer().withEndAction { templateHost.removeView(leaving) }.start()
            }
        }
        host.back()
    }

    /** The screen one step back, put under the current one. Null if it isn't at hand. */
    private fun revealPrevious(): Pair<TemplateWrapper, View>? {
        val (wrapper, old) = behind[currentDepth - 1] ?: return null
        // The playback view is one view that moves between screens: that screen is built anew.
        val view = if (wrapper.template is MediaPlaybackTemplate) renderer.render(wrapper.template) else old
        restore(view)
        templateHost.addView(view, 0, FrameLayout.LayoutParams(-1, -1))
        return wrapper to view
    }

    /** Readies a kept screen to be shown again, undoing how it left. */
    private fun restore(view: View) {
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        for (v in listOfNotNull(view, renderer.body(view))) {
            v.animate().cancel()
            v.alpha = 1f
            v.translationX = 0f
            v.translationY = 0f
        }
        view.background = null
        renderer.headerOf(view)?.visibility = View.VISIBLE
        updateEqualizers(view)
    }

    private fun forgetScreens() {
        behind.clear()
        tabScreens.clear()
        dropWaiting()
    }

    private fun dropWaiting() {
        templateHost.removeCallbacks(showWaiting)
        waiting = null
    }

    private fun holdBackUpdates() {
        dropWaiting()
        quietUntil = SystemClock.uptimeMillis() + PUSH_MS
    }

    /** What a screen looks like depends on, apart from its template. */
    private fun drawingKey(): Any = listOf(resources.configuration.orientation, CarRail.Settings.tabsAtBottom(this),
        CarRail.Settings.tabsIconsOnly(this), System.identityHashCode(appIcon), playback.hasMedia)

    private fun isLoading(t: Template): Boolean = when (t) {
        is TabTemplate -> t.isLoading || isLoading(t.tabContents.template)
        is ListTemplate -> t.isLoading
        is GridTemplate -> t.isLoading
        is PaneTemplate -> t.pane.isLoading
        is MessageTemplate -> t.isLoading
        is SectionedItemTemplate -> t.isLoading
        else -> false
    }

    /** The screen's kind and its bar's buttons, to tell what an app sends from what is drawn. */
    @androidx.annotation.OptIn(androidx.car.app.annotations.ExperimentalCarApi::class)
    private fun describe(t: Template): String {
        fun name(a: androidx.car.app.model.Action) = CarModel.text(this, a.title)?.toString() ?: "type ${a.type}"
        return t.javaClass.simpleName + when (t) {
            is TabTemplate -> " endAction=${t.endAction?.let(::name)}"
            is MediaPlaybackTemplate -> " actions=${t.header?.endHeaderActions?.map(::name)} banner=${t.banner}"
            is ListTemplate -> " actions=${(t.header?.endHeaderActions ?: t.actionStrip?.actions)?.map(::name)}"
            else -> ""
        }
    }

    private fun tabOf(t: Template?) = (t as? TabTemplate)?.activeTabContentId

    /** A tab seen before comes back as it was, without waiting for the app. */
    override fun selectTab(contentId: String, tellApp: () -> Unit) {
        val old = topView
        val screen = tabScreens[contentId]
        if (old != null && screen != null) {
            keepTab()
            val (wrapper, view) = screen
            restore(view)
            templateHost.addView(view, FrameLayout.LayoutParams(-1, -1))
            fadeTabs(old, view)
            topView = view
            current = wrapper
            drawnFor = drawingKey()
            holdBackUpdates()
        }
        tellApp()
    }

    /** Remembers the tab that is showing, unless it is still loading. */
    private fun keepTab() {
        val wrapper = current ?: return
        val view = topView ?: return
        val id = tabOf(wrapper.template) ?: return
        if (!isLoading(wrapper.template)) tabScreens[id] = wrapper to view
    }

    /** Makes the screen [revealPrevious] brought up the current one. */
    private fun showPrevious(previous: Pair<TemplateWrapper, View>) {
        behind.remove(currentDepth - 1)
        area.setBackgroundResource(R.drawable.bg_media_panel)
        area.clipToOutline = true
        current = previous.first
        topView = previous.second
        currentDepth--
        drawnFor = drawingKey()
        holdBackUpdates()
    }

    // ---------------------------------------------------------------- swiping back

    private var underneath: Pair<TemplateWrapper, View>? = null
    /** The app's latest screen, if it sent one while a finger was holding the current one. */
    private var deferred: TemplateWrapper? = null

    private fun setupSwipeBack() {
        templateHost.target = { topView }
        templateHost.canDismiss = {
            val template = current?.template
            currentDepth > 1 && alertView == null && template != null && !renderer.isMapTemplate(template)
        }
        templateHost.onDragStart = {
            // Screens have no background of their own: while one lies over another, it needs one.
            topView?.background = getDrawable(R.drawable.bg_media_panel)
            underneath = revealPrevious()
        }
        templateHost.onDragCancelled = {
            underneath?.let { templateHost.removeView(it.second) }
            underneath = null
            topView?.background = null
            // The playback view may have been borrowed for the screen underneath.
            val playing = current?.takeIf { it.template is MediaPlaybackTemplate }
            if (playing != null) drawnFor = null
            val latest = deferred ?: playing
            deferred = null
            latest?.let { onTemplate(it) }
        }
        templateHost.onDismiss = onDismiss@{
            val leaving = topView ?: return@onDismiss
            val previous = underneath
            underneath = null
            // Whatever arrived meanwhile was for the screen being closed.
            deferred = null
            if (previous != null) showPrevious(previous) else topView = null
            templateHost.flingAway(leaving) { templateHost.removeView(leaving) }
            if (previous == null) { current = null; currentDepth--; drawnFor = null; dropWaiting() }
            host.back()
        }
    }

    // ---------------------------------------------------------------- host callbacks

    override fun onTemplate(wrapper: TemplateWrapper) {
        statusBox.removeCallbacks(showConnecting)
        statusBox.isVisible = false
        // Not while a finger holds the screen: it would be replaced under it.
        if (templateHost.isBusy) { deferred = wrapper; return }
        dropWaiting()
        val quiet = quietUntil - SystemClock.uptimeMillis()
        val shown = current
        // A spinner for a screen whose content is there already: give the content time to come.
        val hold = shown != null && drawnFor == drawingKey() && wrapper.id == shown.id &&
            tabOf(wrapper.template) == tabOf(shown.template) && isLoading(wrapper.template) && !isLoading(shown.template)
        if (quiet > 0 || hold) {
            waiting = wrapper
            templateHost.postDelayed(showWaiting, maxOf(quiet, if (hold) HOLD_SPINNER_MS else 0L))
            return
        }
        show(wrapper)
    }

    private fun show(wrapper: TemplateWrapper) {
        if (templateHost.isBusy) { deferred = wrapper; return }
        val template = wrapper.template
        val depth = wrapper.templateInfosForScreenStack.size.coerceAtLeast(1)
        val refresh = wrapper.id == current?.id
        val old = topView
        val key = drawingKey()
        // The same content again (apps resend it often): the screen stays as it is.
        if (refresh && old != null && drawnFor == key && template == current?.template) {
            current = wrapper
            currentDepth = depth
            return
        }
        android.util.Log.d("CarTemplate", describe(template))
        val oldTab = (current?.template as? TabTemplate)?.activeTabContentId
        val tabSwitch = old != null && template is TabTemplate && oldTab != null && template.activeTabContentId != oldTab
        val oldScroll = old?.findViewWithTag<ScrollView>(TemplateRenderer.SCROLL_TAG)?.scrollY ?: 0
        behind.keys.removeAll { it >= depth }
        if (depth != currentDepth) tabScreens.clear()
        if (tabSwitch) keepTab()
        val previous = current
        if (!refresh && depth > currentDepth && previous != null && old != null &&
            previous.template !is MediaPlaybackTemplate && !renderer.usesSurface(previous.template)) {
            behind[currentDepth] = previous to old
        }
        renderer.complete = oldScroll > 0
        val view = renderer.render(template)
        val useSurface = renderer.usesSurface(template)
        surface.isVisible = useSurface
        // Apps sit on Android Auto's rounded grey panel; maps fill their area.
        if (renderer.isMapTemplate(template)) area.setBackgroundColor(if (useSurface) 0 else 0xFF1B1D20.toInt())
        else area.setBackgroundResource(R.drawable.bg_media_panel)
        area.clipToOutline = !useSurface
        templateHost.addView(view, if (refresh && old != null) templateHost.indexOfChild(old) + 1 else -1, FrameLayout.LayoutParams(-1, -1))
        topView = view

        if (tabSwitch) {
            fadeTabs(old!!, view)
        } else if (refresh) {
            // Same screen updated in place (Android Auto keeps the scroll position, no animation),
            // except that content arriving after the spinner fades in.
            if (old != null) replaceInPlace(old, view)
            if (oldScroll > 0) view.post { view.findViewWithTag<ScrollView>(TemplateRenderer.SCROLL_TAG)?.scrollTo(0, oldScroll) }
        } else {
            animateSwap(old, view, depth.compareTo(currentDepth))
        }
        current = wrapper
        currentDepth = depth
        drawnFor = key
        renderedTabsAtBottom = CarRail.Settings.tabsAtBottom(this)
        if (useSurface) view.post { reportVisibleArea(view) }
    }

    /** A tab change: the header stays put, only the entries fade out and then in. */
    private fun fadeTabs(old: View, new: View) {
        renderer.headerOf(old)?.visibility = View.INVISIBLE
        renderer.body(old).animate().alpha(0f).setStartDelay(0).setDuration(FADE_OUT_MS).withLayer()
            .withEndAction { templateHost.removeView(old) }.start()
        renderer.body(new).apply {
            alpha = 0f
            animate().alpha(1f).setStartDelay(FADE_OUT_MS).setDuration(FADE_IN_MS).withLayer().start()
        }
    }

    private fun replaceInPlace(old: View, new: View) {
        val before = renderer.body(old)
        val after = renderer.body(new)
        // An app may answer while the screen is still on its way in: carry that motion on.
        new.alpha = old.alpha
        new.translationX = old.translationX
        new.translationY = old.translationY
        if (new.alpha < 1f || new.translationX != 0f || new.translationY != 0f) {
            new.animate().alpha(1f).translationX(0f).translationY(0f).setDuration(FADE_IN_MS).setInterpolator(emphasized).start()
        }
        val arrived = renderer.isLoading(old) && !renderer.isLoading(new)
        if (arrived || before.alpha < 1f) {
            if (after !== new || arrived) after.alpha = if (arrived) 0f else before.alpha
            after.animate().alpha(1f).setDuration(FADE_IN_MS).withLayer().start()
        }
        old.animate().cancel()
        templateHost.removeView(old)
    }

    /** Push slides in from the end, pop from the start, same-level changes cross-fade. */
    private fun animateSwap(old: View?, new: View, direction: Int) {
        val shift = 56 * resources.displayMetrics.density * if (layoutDirectionRtl()) -1 else 1
        new.alpha = 0f
        new.translationX = direction * shift
        new.animate().alpha(1f).translationX(0f).setDuration(if (direction == 0) FADE_IN_MS else PUSH_MS)
            .setInterpolator(emphasized).withLayer().start()
        old?.animate()?.alpha(0f)?.translationX(-direction * shift)?.setDuration(FADE_OUT_MS)?.withLayer()?.withEndAction { templateHost.removeView(old) }?.start()
    }

    /** The equalizer bars on a template only move while something plays. */
    private fun updateEqualizers(v: View) {
        if (v is EqualizerView) v.playing = playback.isPlaying
        else if (v is android.view.ViewGroup) for (i in 0 until v.childCount) updateEqualizers(v.getChildAt(i))
    }

    private fun layoutDirectionRtl() = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL

    override fun onToast(text: CharSequence, duration: Int) {
        banner.text = text
        banner.alpha = 0f
        banner.translationY = 24 * resources.displayMetrics.density
        banner.isVisible = true
        banner.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(emphasized).start()
        banner.removeCallbacks(hideBanner)
        banner.postDelayed(hideBanner, if (duration == Toast.LENGTH_LONG) 3500L else 2000L)
    }

    override fun onAlert(alert: Alert) {
        alertView?.let { overlayHost.removeView(it) }
        val d = resources.displayMetrics.density
        val card = LinearLayout(this).apply {
            tag = alert
            orientation = LinearLayout.VERTICAL
            background = getDrawable(R.drawable.bg_card_panel)
            setPadding((20 * d).toInt(), (16 * d).toInt(), (20 * d).toInt(), (16 * d).toInt())
            val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            alert.icon?.let { top.addView(ImageView(context).apply { CarModel.icon(this, it, appIcon) }, LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()).apply { marginEnd = (16 * d).toInt() }) }
            val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(context).apply { text = CarModel.text(context, alert.title); textSize = 20f; setTextColor(0xFFFFFFFF.toInt()) })
            CarModel.text(context, alert.subtitle)?.let { s -> texts.addView(TextView(context).apply { text = s; textSize = 16f; setTextColor(getColor(R.color.car_text2)) }) }
            top.addView(texts)
            addView(top)
            if (alert.actions.isNotEmpty()) {
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, (12 * d).toInt(), 0, 0) }
                alert.actions.forEach { a ->
                    row.addView(pillButton(CarModel.text(context, a.title) ?: "") {
                        a.onClickDelegate?.sendClick(done())
                        removeAlertView()
                    }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (12 * d).toInt() })
                }
                addView(row)
            }
        }
        overlayHost.addView(card, FrameLayout.LayoutParams((520 * d).toInt(), -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = (16 * d).toInt() })
        card.translationY = -120 * d
        card.animate().translationY(0f).setDuration(300).setInterpolator(emphasized).start()
        alertView = card
        if (alert.durationMillis > 0) card.postDelayed({ if (alertView === card) dismissAlert(alert, AlertCallback.REASON_TIMEOUT) }, alert.durationMillis)
    }

    override fun onDismissAlert(id: Int) {
        val a = alertView?.tag as? Alert ?: return
        if (a.id == id) removeAlertView()
    }

    private fun dismissAlert(alert: Alert, reason: Int) {
        alert.callbackDelegate?.sendCancel(reason, done())
        removeAlertView()
    }

    private fun removeAlertView() {
        val v = alertView ?: return
        alertView = null
        v.animate().translationY(-v.height.toFloat() - 32).alpha(0f).setDuration(200).withEndAction { overlayHost.removeView(v) }.start()
    }

    override fun onSurfaceCallback(callback: ISurfaceCallback?) {
        surfaceCallback = callback
        if (callback != null && surfaceReady) sendSurface(surface.holder)
    }

    override fun onStartCarApp(intent: Intent) {
        val target = when (intent.action) {
            "androidx.car.app.action.NAVIGATE" -> Intent(Intent.ACTION_VIEW, intent.data)
            Intent.ACTION_DIAL, Intent.ACTION_CALL -> Intent(Intent.ACTION_DIAL, intent.data)
            else -> intent
        }
        try {
            startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            onToast(getString(R.string.shortcut_app_missing), Toast.LENGTH_SHORT)
        }
    }

    override fun onNavigationActive(active: Boolean) {}

    override fun onMediaSession(token: MediaSessionCompat.Token) {
        bindMediaController(try { MediaControllerCompat(this, token) } catch (_: Exception) { null })
    }

    private fun bindMediaController(c: MediaControllerCompat?) {
        mediaController?.unregisterCallback(mediaCallback)
        mediaController = c
        c?.registerCallback(mediaCallback)
        playback.onControllerChanged(c)
        playback.bindState(c?.playbackState)
        playback.bindMetadata(c?.metadata)
        updateEqualizers(templateHost)
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        // Steering-wheel / hardware media keys go to a templated media app's session.
        val c = mediaController
        if (c != null && event != null && android.view.KeyEvent.isMediaSessionKey(keyCode)) return c.dispatchMediaButtonEvent(event)
        return super.onKeyDown(keyCode, event)
    }

    override fun playbackView(template: PlaybackPanel.TemplateSpec): View {
        playback.template = template
        // It may have been swiped away as part of an earlier screen.
        playback.root.animate().cancel()
        playback.root.translationY = 0f
        playback.root.alpha = 1f
        return playback.root
    }

    override fun hasMedia() = playback.hasMedia

    override fun isPlaying() = playback.isPlaying

    override fun titleClick(title: CharSequence): (() -> Unit)? =
        if (CarRail.Settings.appSwitcher(this) && title.toString() == app.label.toString()) {
            { rail.showLauncher(mediaOnly = true) }
        } else null

    override fun showPlayback() {
        val v = playback.root
        if (v.parent !== overlayHost) {
            (v.parent as? android.view.ViewGroup)?.removeView(v)
            v.visibility = View.GONE
            overlayHost.addView(v, 0, FrameLayout.LayoutParams(-1, -1))
        }
        playback.template = null
        playback.setVisible(true)
    }

    /** Shown over the app's screens by us, rather than being one of them. */
    private fun playbackOverlaid() = playback.root.parent === overlayHost

    private fun hidePlaybackOverlay() {
        if (playbackOverlaid()) playback.setVisible(false)
    }

    override fun onFinish() = moveTaskToBack(true).let {}

    override fun onFailure(message: String, unknownHost: Boolean) {
        if (current != null && !unknownHost) { onToast(message, Toast.LENGTH_LONG); return }
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        val disabled = !MediaApp.isServiceEnabled(this, app.component)
        // Any app works without per-app setup: the first refusal unlocks it with root automatically
        // (enable its car service, add it to the module scope, restart it). Later ones show the button.
        if ((disabled || (unknownHost && SpoofBridge.active(this))) && !autoUnlockTried) {
            autoUnlockTried = true
            unlockWithRoot()
            return
        }
        // A media app whose own car screen can't run here still has its media library, which is
        // what Android Auto falls back to as well: show that instead of an error.
        if (current == null && app.carAppCategory == MediaApp.CATEGORY_MEDIA) {
            android.util.Log.w("CarAppActivity", "${app.packageName}: templated media failed ($message), using the media library")
            CalFallback.markBroken(this, app)
            if (openClassicMedia()) return
        }
        val text = if (disabled) {
            actions += getString(R.string.cal_unlock_root) to { unlockWithRoot() }
            getString(R.string.cal_service_disabled, app.label)
        } else if (unknownHost) {
            if (SpoofBridge.active(this)) {
                actions += getString(R.string.cal_unlock_root) to { unlockWithRoot() }
                getString(R.string.cal_unknown_host, app.label)
            } else getString(if (SpoofBridge.moduleLoaded()) R.string.cal_unknown_host_no_aa
                else R.string.cal_unknown_host_no_module, app.label)
        } else getString(R.string.cal_failed, app.label, message)
        actions += getString(R.string.retry) to { restartHost() }
        actions += getString(R.string.open_app_plain) to {
            packageManager.getLaunchIntentForPackage(app.packageName)?.let { startActivity(it) }
        }
        showStatus(text, progress = false, actions = actions)
    }

    /** Replaces this screen with the app's classic media-library screen. False if it has none. */
    private fun openClassicMedia(): Boolean {
        val classic = MediaApp.classicMedia(this, app.packageName) ?: return false
        startActivity(de.marcely.testauto.Shortcuts.launchIntent(this, classic).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finishAndRemoveTask()
        return true
    }

    private fun restartHost() {
        showConnectingDelayed()
        forgetScreens()
        drawnFor = null
        host.stop()
        host.start()
        host.resume()
    }

    private var autoUnlockTried = false

    private fun unlockWithRoot() {
        showStatus(getString(R.string.cal_unlocking, app.label), progress = true)
        Thread {
            val ok = ModuleScope.prepare(app.packageName, app.serviceClass)
            runOnUiThread {
                if (ok) restartHost()
                else showStatus(getString(R.string.cal_unlock_failed, app.label), progress = false,
                    actions = listOf(getString(R.string.retry) to { restartHost() }))
            }
        }.start()
    }

    /** Shows "Connecting…" only if the app hasn't answered within [CONNECTING_DELAY_MS]. */
    private val showConnecting = Runnable { showStatus(getString(R.string.cal_connecting), progress = true) }

    private val CONNECTING_DELAY_MS = 3000L
    private val FADE_OUT_MS = 70L
    private val FADE_IN_MS = 150L
    private val PUSH_MS = 220L
    private val HOLD_SPINNER_MS = 1200L

    private fun showConnectingDelayed() {
        statusBox.removeCallbacks(showConnecting)
        statusBox.isVisible = false
        statusBox.postDelayed(showConnecting, CONNECTING_DELAY_MS)
    }

    private fun showStatus(text: String, progress: Boolean, actions: List<Pair<String, () -> Unit>> = emptyList()) {
        statusBox.removeCallbacks(showConnecting)
        statusBox.isVisible = true
        statusText.text = text
        findViewById<View>(R.id.status_progress).isVisible = progress
        statusActions.removeAllViews()
        val d = resources.displayMetrics.density
        actions.forEachIndexed { i, (label, action) ->
            statusActions.addView(pillButton(label, primary = i == 0) { action() },
                LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) marginStart = (12 * d).toInt() })
        }
    }

    // ---------------------------------------------------------------- renderer callbacks

    override fun onBack() = host.back()

    /** Templated conversations use Android Auto's conversation view: read aloud, voice reply. */
    override fun openConversation(item: ConversationItem) = conversations.open(CarConversations.Conversation(
        title = CarModel.text(this, item.title) ?: "",
        isGroup = item.isGroupConversation,
        messages = item.messages.map { m ->
            CarConversations.Message(m.sender?.name ?: item.self.name, CarModel.text(this, m.body) ?: "", m.receivedTimeEpochMillis, m.isRead)
        },
        canReply = true,
        bindIcon = { v -> item.icon?.let { CarModel.icon(v, it, appIcon) } },
        markRead = { item.conversationCallbackDelegate.sendMarkAsRead(done()) },
        reply = { text, cb ->
            item.conversationCallbackDelegate.sendTextReply(text, object : OnDoneCallback {
                override fun onSuccess(response: Bundleable?) = cb(true)
                override fun onFailure(response: Bundleable) = cb(false)
            })
        },
    ))

    override fun done(): OnDoneCallback = object : OnDoneCallback {
        override fun onFailure(response: Bundleable) {
            onToast(getString(R.string.load_failed), Toast.LENGTH_SHORT)
        }
    }

    override fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            onToast(url, Toast.LENGTH_LONG)
        }
    }

    /**
     * Android Auto's conversation view: the messages, read aloud on open; reply by voice (or the
     * keyboard when no recognizer exists) and mark as read.
     */
    private fun pillButton(label: CharSequence, primary: Boolean = false, icon: Int = 0, onClick: () -> Unit) = MaterialButton(this).apply {
        text = label
        isAllCaps = false
        letterSpacing = 0f
        textSize = 18f
        minHeight = (56 * resources.displayMetrics.density).toInt()
        insetTop = 0; insetBottom = 0
        cornerRadius = 9999
        val pad = (24 * resources.displayMetrics.density).toInt()
        setPadding(pad, 0, pad, 0)
        backgroundTintList = ColorStateList.valueOf(getColor(if (primary) R.color.car_accent else R.color.car_surface2))
        setTextColor(if (primary) 0xFF202124.toInt() else 0xFFFFFFFF.toInt())
        if (icon != 0) { setIconResource(icon); iconTint = ColorStateList.valueOf(currentTextColor) }
        setOnClickListener { onClick() }
    }

    // ---------------------------------------------------------------- map surface

    private fun setupSurface() {
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surfaceReady = true
                sendSurface(holder)
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                val cb = surfaceCallback ?: return
                try { cb.onSurfaceDestroyed(Bundleable.create(container(holder)), noop) } catch (_: Exception) {}
            }
        })
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                surfaceCallback?.let { try { it.onScroll(dx, dy) } catch (_: Exception) {} }
                return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                surfaceCallback?.let { try { it.onFling(vx, vy) } catch (_: Exception) {} }
                return true
            }
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                surfaceCallback?.let { try { it.onClick(e.x, e.y) } catch (_: Exception) {} }
                return true
            }
        })
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                surfaceCallback?.let { try { it.onScale(d.focusX, d.focusY, d.scaleFactor) } catch (_: Exception) {} }
                return true
            }
        })
        surface.setOnTouchListener { _, e -> scale.onTouchEvent(e); gestures.onTouchEvent(e); true }
    }

    private fun container(holder: SurfaceHolder) =
        SurfaceContainer(holder.surface, surface.width, surface.height, resources.displayMetrics.densityDpi)

    private fun sendSurface(holder: SurfaceHolder) {
        val cb = surfaceCallback ?: return
        if (!surfaceReady || surface.width == 0) return
        try {
            cb.onSurfaceAvailable(Bundleable.create(container(holder)), noop)
            current?.let { reportVisibleArea(topView) }
        } catch (_: Exception) {}
    }

    /** Tells the map app which part of its surface is not covered by our cards. */
    private fun reportVisibleArea(overlay: View?) {
        val cb = surfaceCallback ?: return
        var left = 0
        (overlay as? FrameLayout)?.let { f ->
            for (i in 0 until f.childCount) {
                val c = f.getChildAt(i)
                if (c.left < f.width / 4 && c.height > f.height / 2) left = maxOf(left, c.right)
            }
        }
        val rect = Rect(left, 0, surface.width, surface.height)
        try {
            cb.onVisibleAreaChanged(rect, noop)
            cb.onStableAreaChanged(rect, noop)
        } catch (_: Exception) {}
    }

    private val noop = object : IOnDoneCallback.Stub() {
        override fun onSuccess(response: Bundleable?) {}
        override fun onFailure(response: Bundleable?) {}
        override fun getInterfaceVersion() = IOnDoneCallback.VERSION
    }
}
