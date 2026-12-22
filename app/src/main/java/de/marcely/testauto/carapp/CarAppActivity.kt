@file:SuppressLint("RestrictedApi")

package de.marcely.testauto.carapp

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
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
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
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
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.SectionedItemTemplate
import androidx.car.app.model.PlaceListMapTemplate
import androidx.car.app.model.TemplateWrapper
import androidx.car.app.serialization.Bundleable
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnLayout
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import de.marcely.testauto.ui.ArtLoader
import de.marcely.testauto.ui.CarBanner
import de.marcely.testauto.ui.CarMotion
import de.marcely.testauto.apps.LaunchRules
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.ui.CarScale
import de.marcely.testauto.session.CarSession
import de.marcely.testauto.ui.LiveSettings
import de.marcely.testauto.ui.switchForm
import de.marcely.testauto.ui.CarSearch
import de.marcely.testauto.media.MediaAccent
import de.marcely.testauto.ui.StartupSplash
import de.marcely.testauto.virtualdisplay.EmbeddedScreen
import de.marcely.testauto.virtualdisplay.LaunchTarget
import de.marcely.testauto.media.EqualizerView
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.voice.CarScreen
import de.marcely.testauto.session.Navigation
import de.marcely.testauto.voice.VoiceCommand
import de.marcely.testauto.apps.AppIdentity
import de.marcely.testauto.media.PlaybackPanel
import de.marcely.testauto.R
import de.marcely.testauto.setup.SetupProblem
import de.marcely.testauto.setup.SpoofBridge
import de.marcely.testauto.carapp.map.PhoneLocation
import de.marcely.testauto.ui.carPillButton
import de.marcely.testauto.ui.SwipeDismissLayout
import de.marcely.testauto.ui.SquareImageView
import de.marcely.testauto.messaging.CarConversations
import java.text.DateFormat
import java.util.Date
import de.marcely.testauto.util.startSafely

/**
 * Android Auto screen for one Car App Library app (WhatsApp, navigation, POI, charging, IoT…).
 * Hosts the app via [CarAppHost], renders its templates with [TemplateRenderer], gives map apps
 * a surface, and handles messaging the way Android Auto does: reading conversations aloud and
 * replying by voice.
 */
class CarAppActivity : AppCompatActivity(), CarAppHost.Listener, TemplateRenderer.Callbacks, CarScreen {

    private lateinit var app: MediaApp
    private lateinit var host: CarAppHost
    private lateinit var renderer: TemplateRenderer
    private lateinit var rail: CarRail
    private var appIcon: Bitmap? = null

    private lateinit var area: FrameLayout
    private lateinit var surface: SurfaceView
    private lateinit var surfaceCover: View
    private lateinit var templateHost: SwipeDismissLayout
    private lateinit var overlayHost: FrameLayout
    private lateinit var fabHost: FrameLayout
    private lateinit var statusBox: View
    private lateinit var statusText: TextView
    private lateinit var statusActions: LinearLayout
    private val notice by lazy { CarBanner(findViewById(R.id.banner)) }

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
    private val showWaiting = object : Runnable {
        override fun run() {
            val next = waiting ?: return
            // Building it in the middle of a transition would make that stutter: after it.
            if (swap.isRunning || isSheetMoving()) {
                templateHost.postDelayed(this, BURST_MS)
                return
            }
            waiting = null
            show(next)
        }
    }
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
            updateEqualizers(fabHost)
            showPlaybackForVoice()
        }
        override fun onMetadataChanged(metadata: MediaMetadataCompat?) = playback.bindMetadata(metadata)
        override fun onExtrasChanged(extras: Bundle?) = playback.onExtrasChanged(extras)
        override fun onQueueChanged(queue: MutableList<MediaSessionCompat.QueueItem>?) = playback.onControllerChanged(mediaController)
        override fun onSessionDestroyed() = bindMediaController(null)
    }

    private val emphasized = PathInterpolator(0.2f, 0f, 0f, 1f)

    // ---------------------------------------------------------------- lifecycle

    /** Only built again (a virtual display reloading, say): without a splash screen. */
    private var reloaded = false
    /**
     * Lets the app's screens go once this one has been out of sight for a while. Not at once: a
     * virtual display that reloads stops and starts it again, which must not show.
     */
    private val letGo = Runnable { releaseScreens() }

    override fun onCreate(savedInstanceState: Bundle?) {
        de.marcely.testauto.ui.CarRail.Settings.applyTheme(this)
        super.onCreate(savedInstanceState)
        if (de.marcely.testauto.setup.SetupGateActivity.blocks(this)) return
        val resolved = MediaApp.fromIntent(this, intent)
        if (resolved == null) {
            Toast.makeText(this, R.string.shortcut_app_missing, Toast.LENGTH_LONG).show()
            finishAndRemoveTask()
            return
        }
        app = resolved
        // The car screen asked for isn't there (any more): the media library is what comes back.
        if (!app.isCarApp) {
            if (!openClassicMedia()) finishAndRemoveTask()
            return
        }
        // This app version's own media car screen failed before: go straight to the classic one.
        if (CalFallback.isBroken(this, app) && openClassicMedia()) return
        if (embedded) withoutTransition()
        reloaded = CarSession.isReload(this, app, savedInstanceState)
        CarScale.setContentView(this, R.layout.activity_car_app)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setupWindow()
        applyTaskDescription()

        area = findViewById(R.id.app_area)
        surface = findViewById(R.id.surface)
        surfaceCover = findViewById(R.id.surface_cover)
        templateHost = findViewById(R.id.template_host)
        overlayHost = findViewById(R.id.overlay_host)
        fabHost = findViewById(R.id.fab_host)
        statusBox = findViewById(R.id.status_box)
        statusText = findViewById(R.id.status_text)
        statusActions = findViewById(R.id.status_actions)
        findViewById<ImageView>(R.id.status_icon).setImageDrawable(de.marcely.testauto.ui.SkeletonDrawable())

        rail = CarRail(this, findViewById(R.id.root), app.packageName, onMic = null,
            recentSlot = if (app.isNav) "nav" else null, hidden = embedded)
        // The status screen has no app bar yet: its icon opens the drawer.
        CarRail.bindAppButton(findViewById(R.id.status_app), (72 * resources.displayMetrics.density).toInt()) { openSwitcher() }
        renderer =TemplateRenderer(this, appIcon, this)
        conversations = CarConversations(this, overlayHost) { onToast(it, Toast.LENGTH_SHORT) }
        val panelView = layoutInflater.inflate(R.layout.view_now_playing, overlayHost, false)
        playback = PlaybackPanel(this, panelView, app.packageName, app.label, appIcon, { mediaController },
            object : PlaybackPanel.Callbacks {
                override fun onSourceClicked() = rail.showLauncher(mediaOnly = true)
                override fun onBrowseClicked() = goBack()
                override fun onQueueClicked() = hidePlaybackOverlay()
                // As one of the app's screens it is swiped away like any other (setupSwipeBack).
                override fun canSwipeClose() = playbackOverlaid()
                override fun dragsDown(): Boolean? {
                    if (playbackOverlaid()) return true
                    // Not while another screen is taking over: it goes as it came.
                    return if (current?.template is MediaPlaybackTemplate) currentDepth > 1 else null
                }
                override fun onSwipeClosed() = hidePlaybackOverlay()
            }, templated = true)
        host = CarAppHost(this, app.component, this)
        setupSurface()
        setupSwipeBack()
        if (!reloaded) cover() else findViewById<View>(R.id.startup).isVisible = false
        loadAppIcon()
        showSplashDelayed()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        area.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) host.configuration = carConfiguration()
        }
        LiveSettings(this, ::applySettings)
    }

    private fun applySettings(changed: Set<String>) {
        if (CarRail.Settings.KEY_TEMPLATED_MEDIA in changed && !embedded && switchForm(app)) return
        if (changed.any { it in CarRail.Settings.CREATION_KEYS }) {
            recreate()
            return
        }
        rail.onSettingsChanged()
        if (CarRail.Settings.KEY_AA_MODE in changed) {
            restartHost()
            return
        }
        // What is drawn follows the settings (drawingKey): the same screen, laid out again.
        val tabsScreen = rootTabs
        forgetScreens()
        rootTabs = tabsScreen
        current?.let { onTemplate(it) }
    }

    override fun onStart() {
        super.onStart()
        if (!::host.isInitialized) return
        templateHost.removeCallbacks(letGo)
        CarSession.markShown(this, app)
        takeDestination()
        refreshIdentity()
        rail.refresh()
        if (startsOver) {
            startsOver = false
            if (!CarSession.onVirtualDisplay(this)) {
                cover()
            }
        } else if (mediaController != null) {
            // Kept while it was away: the playback view's clock goes on.
            playback.bindState(mediaController?.playbackState)
        }
        // Not before the app's area has its size: told the whole screen's first, the app draws
        // for that, and again a moment later.
        val generation = ++startGeneration
        area.doOnLayout {
            // As the media library does before connecting (adding an app restarts it, once).
            ModuleScope.ensureThen(this, app.packageName) {
                if (generation == startGeneration && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                    host.configuration = carConfiguration()
                    host.start()
                }
            }
        }
        // The tabs may have been moved in the settings meanwhile.
        if (renderedTabsAtBottom != CarRail.Settings.tabsAtBottom(this)) current?.let { onTemplate(it) }
        // Embedded, the screen around this one shows the messages.
    }

    /** Loaded off the main thread; what was drawn without it is drawn again once it is there. */
    private fun loadAppIcon() {
        ArtLoader.appIcon(this, app.packageName, (resources.displayMetrics.density * 72).toInt()) { icon ->
            if (icon == null || icon === appIcon) return@appIcon
            val first = appIcon == null
            appIcon = icon
            renderer.appIcon = icon
            splash?.setIcon(icon)
            forgetScreens()
            val status = findViewById<ImageView>(R.id.status_icon)
            if (first) ArtLoader.fadeIn(status, android.graphics.drawable.BitmapDrawable(resources, icon), fromSkeleton = true)
            else status.setImageBitmap(icon)
            applyTaskDescription()
            playback.bindApp(app.label, icon)
            current?.let { onTemplate(it) }
        }
    }

    @Suppress("DEPRECATION")
    private fun applyTaskDescription() =
        setTaskDescription(ActivityManager.TaskDescription(getString(R.string.shortcut_label, app.label), appIcon))

    /** The user may have changed the app's name or icon inside the app meanwhile. */
    private fun refreshIdentity() {
        MediaAccent.forget(app.packageName)
        val label = AppIdentity.label(this, app.packageName) ?: return
        if (label != app.label) {
            app = app.copy(label = label)
            forgetScreens()
            applyTaskDescription()
            playback.bindApp(label, appIcon)
            current?.let { onTemplate(it) }
        }
        loadAppIcon()
    }

    override fun onResume() {
        super.onResume()
        if (::host.isInitialized) host.resume()
    }

    override fun onPause() {
        if (::host.isInitialized) host.pause()
        super.onPause()
    }

    private fun releaseScreens() {
        host.stop()
        // The next connection brings new screens; what is shown can't be kept for them. It
        // goes now: back on screen it would show as it was, maybe drawn for the other
        // orientation, for as long as building its successor takes.
        clearScreens()
        startsOver = true
        bindMediaController(null)
    }

    /** Takes away everything the app has shown, and what was kept of it. */
    private fun clearScreens() {
        forgetScreens()
        finishTabSwitch()
        templateHost.removeAllViews()
        topView = null
        showFabs(null)
        current = null
        currentDepth = 0
        drawnFor = null
    }

    /**
     * The app's process is gone. Its screens go too: their taps would reach nobody, and the same
     * template sent again would leave them in place.
     */
    override fun onConnectionLost() {
        clearScreens()
        removeEntriesCover()
        deferred = null
        underneath = null
        quietUntil = 0
        awaitedUntil = 0
        returningUntil = 0
        playerDepth = null
        surfaceCallback = null
        navigating = false
        surface.isVisible = false
        surfaceCover.animate().cancel()
        surfaceCover.isVisible = false
        removeAlertView()
        hidePlaybackOverlay()
        bindMediaController(null)
        showSplashDelayed(0)
    }

    override fun onStop() {
        if (::host.isInitialized) {
            CarSession.markShown(this, app)
            if (!search.isDictating) {
                templateHost.removeCallbacks(letGo)
                templateHost.postDelayed(letGo, KEEP_SCREENS_MS)
            }
        }
        if (::playback.isInitialized) playback.stop()
        if (::conversations.isInitialized) conversations.stopSpeech()
        super.onStop()
    }

    override fun onDestroy() {
        if (::host.isInitialized) {
            templateHost.removeCallbacks(letGo)
            bindMediaController(null)
            host.destroy()
        }
        if (::renderer.isInitialized) {
            // Nothing that waits to be drawn gets drawn any more.
            dropWaiting()
            finishTabSwitch()
            topView = null
        }
        if (::area.isInitialized) inside.close(animate = false)
        if (::statusBox.isInitialized) statusBox.removeCallbacks(showSlowSplash)
        if (::conversations.isInitialized) conversations.destroy()
        super.onDestroy()
    }

    // ---- voice commands from outside ([CarScreen])

    override val shownApp: MediaApp? get() = if (::host.isInitialized && !embedded) app else null
    override val isPlayingMedia: Boolean get() = ::playback.isInitialized && playback.isPlaying
    override val offersSwitcher: Boolean get() = CarRail.Settings.switcherHere(this)
    override fun switchTo(app: MediaApp) = rail.open(app)
    override fun takeVoiceDestination() = takeDestination()

    /** Until when (elapsedRealtime) the next thing to play brings up the playback view. */
    private var voicePlaybackUntil = 0L

    override fun awaitVoiceTrack() {
        if (::playback.isInitialized) playback.awaitTrack(null, null)
    }

    override fun showVoicePlayback() {
        if (app.carAppCategory != MediaApp.CATEGORY_MEDIA) return
        voicePlaybackUntil = android.os.SystemClock.elapsedRealtime() + VOICE_PLAYBACK_MS
        showPlaybackForVoice()
    }

    private fun showPlaybackForVoice() {
        if (android.os.SystemClock.elapsedRealtime() >= voicePlaybackUntil || !playback.isPlaying) return
        voicePlaybackUntil = 0
        // Not over the app's own player.
        if (current?.template !is MediaPlaybackTemplate) showPlayback()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        CarSession.takeIntent(this, intent)
        // Our own address only brings the screen to the front: handed on to the app, it could
        // take that as a reason to start over.
        if (::host.isInitialized && intent.data?.scheme != app.uri.scheme) {
            host.newIntent(Intent(intent).setComponent(app.component))
        }
        if (::host.isInitialized) takeDestination()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::playback.isInitialized) return
        rail.applyOrientation()
        playback.applyOrientation()
        val tabsScreen = rootTabs
        forgetScreens() // drawn for the old shape
        rootTabs = tabsScreen
        // Lay the current screen out again for the new shape (same template: no animation).
        current?.let { onTemplate(it) }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val handled = super.dispatchTouchEvent(event)
        // What was tapped may start a track: noted before the app answers, see [noteScreen].
        if (event.actionMasked == MotionEvent.ACTION_UP && ::playback.isInitialized) {
            tappedAt = SystemClock.uptimeMillis()
            trackAtTap = playback.track
        }
        // After the touch has found its target: one on buttons that have faded only brings them back.
        if (event.actionMasked == MotionEvent.ACTION_DOWN && ::renderer.isInitialized) {
            FadingStrip.touched(window.decorView, renderer.mapButtons, event.x.toInt(), event.y.toInt())
        }
        return handled
    }

    private var microphoneCard: View? = null

    /** While the app listens, the screen says so, with a way to end it. */
    override fun onMicrophone(recording: Boolean) {
        if (!recording) {
            microphoneCard?.let(overlayHost::removeView)
            microphoneCard = null
            return
        }
        if (microphoneCard != null) return
        val d = resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        val card = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = getDrawable(R.drawable.bg_card_panel)
            isClickable = true
            setPadding(px(24), px(12), px(12), px(12))
            addView(android.widget.ImageView(context).apply {
                setImageResource(R.drawable.ic_mic)
                imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.car_accent))
            }, android.widget.LinearLayout.LayoutParams(px(32), px(32)))
            addView(android.widget.TextView(context).apply {
                text = getString(R.string.cal_listening, app.label)
                textSize = 20f
                maxLines = 2
                maxWidth = px(360)
                setTextColor(getColor(R.color.car_text))
            }, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(16); marginEnd = px(24) })
            addView(pillButton(getString(R.string.cal_listening_stop)) { host.stopMicrophone() })
        }
        overlayHost.addView(card, FrameLayout.LayoutParams(-2, -2,
            android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply {
            setMargins(px(16), 0, px(16), px(24))
        })
        microphoneCard = card
    }

    private var askedForMicrophone = false

    override fun needMicrophone() {
        // Asked once: after a no, Android may not show the question again.
        if (askedForMicrophone) {
            onToast(getString(R.string.cal_microphone_denied), Toast.LENGTH_LONG)
            return
        }
        askedForMicrophone = true
        requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQUEST_MICROPHONE)
    }

    private var askedForLocation = false

    override fun needLocation() {
        if (askedForLocation) return
        askedForLocation = true
        requestPermissions(PhoneLocation.PERMISSIONS, REQUEST_LOCATION)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MICROPHONE && grantResults.isNotEmpty()) {
            // What the app asked for is over by now: it has to ask again.
            val granted = grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
            onToast(getString(if (granted) R.string.cal_microphone_allowed else R.string.cal_microphone_denied),
                Toast.LENGTH_LONG)
        }
        if (requestCode != REQUEST_LOCATION || !PhoneLocation.allowed(this)) return
        // The map on show was drawn without it.
        drawnFor = null
        current?.let { onTemplate(it) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun setupWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById<View>(R.id.root).parent as View) { v, insets ->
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
        // The app's area may be upright whatever the screen around it is.
        orientation = if (screenHeightDp > screenWidthDp) Configuration.ORIENTATION_PORTRAIT
        else Configuration.ORIENTATION_LANDSCAPE
    }

    private fun goBack() {
        when {
            rail.isLauncherShowing -> rail.hideLauncher()
            inside.handleBack() -> {}
            conversations.handleBack() -> {}
            playbackOverlaid() && playback.isVisible -> if (!playback.closeOverflow()) hidePlaybackOverlay()
            alertView != null -> dismissAlert(alertView!!.tag as Alert, AlertCallback.REASON_USER_ACTION)
            currentDepth > 1 -> back()
            else -> leave()
        }
    }

    /** Shown inside another car screen (see virtualdisplay.EmbeddedScreen). */
    private val embedded: Boolean by lazy { intent?.getBooleanExtra(EXTRA_EMBEDDED, false) == true }

    /** Embedded, there is nothing behind to go back to: closing hands the place back. */
    private fun leave() {
        if (embedded) {
            finishAndRemoveTask()
            withoutTransition()
        } else moveTaskToBack(true)
    }

    @Suppress("DEPRECATION")
    private fun withoutTransition() {
        window.setWindowAnimations(0)
        overridePendingTransition(0, 0)
    }

    /** Embedded, the first screen just appears: it has, once its content is there. */
    private var appeared = false

    /**
     * One screen back. The app answers in its own time, so when leaving the playback view the
     * screen that was there before comes back right away; the app's answer then updates it.
     */
    private fun back() {
        finishTabSwitch()
        val leaving = topView
        val shown = current?.template
        val sheet = if (shown == null) null
            else sheetFor(behind[currentDepth - 1]?.first?.template, shown, currentDepth)
        if (leaving != null && sheet != null) {
            val playing = shown is MediaPlaybackTemplate
            revealPrevious()?.let { previous ->
                // From underneath: the sheet slides away from over it.
                showPrevious(previous)
                sink(leaving, previous.second, sheet, ownBackground = playing)
                expectReturn()
            }
        }
        host.back()
    }

    /**
     * Screens that lie over the one before them, as in the media library: the playback view over
     * the page, the queue (or any screen opened from the player) over the playback view, and
     * whatever else can be swiped down to close ([closesDownwards], [over] being [depth] deep).
     * Null for ordinary pages.
     */
    private fun sheetFor(under: Template?, over: Template, depth: Int): CarMotion.Sheet? = when {
        over is MediaPlaybackTemplate -> CarMotion.Sheet.PLAYER
        under is MediaPlaybackTemplate -> CarMotion.Sheet.QUEUE
        over is SearchTemplate -> CarMotion.Sheet.PAGE
        closesDownwards(over, depth) -> CarMotion.Sheet.PAGE
        else -> null
    }

    /**
     * Whether a screen lies over the one before it as a window that is swiped away. Not a map,
     * and not a folder, which is a place among the tabs.
     */
    private fun closesDownwards(t: Template, depth: Int) =
        depth > 1 && !renderer.isMapTemplate(t) && folderOf(t, depth) == null

    /** Leftovers of a transition that another one has cut short. */
    private fun removeAllBut(vararg keep: View?) {
        for (i in templateHost.childCount - 1 downTo 0) {
            val child = templateHost.getChildAt(i)
            if (keep.none { it === child }) templateHost.removeView(child)
        }
    }

    private fun rise(under: View, over: View, sheet: CarMotion.Sheet, ownBackground: Boolean) {
        removeAllBut(under, over)
        under.animate().cancel()
        // The app's next updates wait until it is up: they would break the motion.
        quietUntil = SystemClock.uptimeMillis() + sheet.inMs
        // Screens have no background of their own: while one lies over another, it needs one.
        if (!ownBackground) over.background = getDrawable(R.drawable.bg_sheet)
        // Over a map, the cover comes along with the sheet: by the time the sheet creeps the last
        // few pixels, no map shows above it that would then vanish at once.
        if (surfaceCover.isVisible && surfaceCover.isClickable && surfaceCover.alpha == 0f) {
            surfaceCover.animate().cancel()
            surfaceCover.animate().alpha(1f).setDuration(sheet.inMs).setInterpolator(CarMotion.EMPHASIZED)
                .withEndAction(null).start()
        }
        val arrived = movingSheet(over, sheet.inMs) {
            // Complete, should the sheet have been cut short. Unless a newer screen has the map back.
            if (surfaceCover.isClickable) {
                surfaceCover.animate().cancel()
                surfaceCover.alpha = 1f
            }
            if (!ownBackground) over.background = null
            templateHost.removeView(under)
        }
        CarMotion.sheetIn(over, sheet, templateHost.height, arrived)
    }

    private fun sink(over: View, under: View, sheet: CarMotion.Sheet, ownBackground: Boolean) {
        removeAllBut(under, over)
        if (templateHost.indexOfChild(under) > templateHost.indexOfChild(over)) {
            templateHost.removeView(under)
            templateHost.addView(under, 0, FrameLayout.LayoutParams(-1, -1))
        }
        quietUntil = SystemClock.uptimeMillis() + sheet.outMs
        if (!ownBackground) over.background = getDrawable(R.drawable.bg_sheet)
        // A sheet leaving a map uncovers it by moving.
        if (!surfaceCover.isClickable) uncoverSurface()
        val gone = movingSheet(over, sheet.outMs) { templateHost.removeView(over) }
        CarMotion.sheetOut(over, sheet, templateHost.height, end = gone)
    }

    /** Ends the sheet under way where it was headed. */
    private var settleSheet: (() -> Unit)? = null
    /** When (uptime) a sheet counts as done, should its motion never report its end. */
    private var sheetDeadline = 0L

    private fun isSheetMoving() = settleSheet != null && SystemClock.uptimeMillis() < sheetDeadline

    /**
     * Keeps [end] for the sheet about to move [view], and returns what to call once it has.
     * A motion cut short never reports that: [finishSheet] then does it, or the screens under
     * the sheet would stay, showing through it.
     */
    private fun movingSheet(view: View, ms: Long, end: () -> Unit): () -> Unit {
        sheetDeadline = SystemClock.uptimeMillis() + ms + SHEET_PATIENCE_MS
        val settle = {
            view.animate().cancel()
            view.translationY = 0f
            view.alpha = 1f
            end()
        }
        settleSheet = settle
        return {
            if (settleSheet === settle) settleSheet = null
            end()
        }
    }

    private fun finishSheet() {
        val settle = settleSheet ?: return
        settleSheet = null
        settle()
    }

    /** The screen one step back, put under the current one. Null if it isn't at hand. */
    private fun revealPrevious(depth: Int = currentDepth - 1): Pair<TemplateWrapper, View>? {
        val (wrapper, old) = behind[depth] ?: return null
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
        view.visibility = View.VISIBLE
        renderer.headersOf(view).forEach { it.visibility = View.VISIBLE }
        renderer.resetTabSelection(view)
        updateEqualizers(view)
    }

    private fun forgetScreens() {
        rootTabs = null
        behind.clear()
        tabScreens.clear()
        dropWaiting()
    }

    private fun dropWaiting() {
        presenting++
        templateHost.removeCallbacks(showWaiting)
        waiting = null
    }

    private fun holdBackUpdates() {
        dropWaiting()
        quietUntil = SystemClock.uptimeMillis() + PUSH_MS
    }

    /** What a screen looks like depends on, apart from its template. */
    private fun drawingKey(): Any = listOf(resources.configuration.orientation, CarRail.Settings.tabsAtBottom(this),
        CarRail.Settings.tabsIconsOnly(this), CarRail.Settings.showAppTitle(this), CarRail.Settings.showRail(this),
        CarRail.Settings.showSettingsTab(this), CarRail.Settings.showAzButton(this),
        System.identityHashCode(appIcon), playback.hasMedia, CarRail.Settings.isNight(this))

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
            is androidx.car.app.navigation.model.NavigationTemplate -> " background=${t.backgroundColor}"
            is TabTemplate -> " endAction=${t.endAction?.let(::name)}"
            is MediaPlaybackTemplate -> " actions=${t.header?.endHeaderActions?.map(::name)} banner=${t.banner}"
            is ListTemplate -> " actions=${(t.header?.endHeaderActions ?: t.actionStrip?.actions)?.map(::name)}"
            is androidx.car.app.model.PaneTemplate -> " actions=${(t.header?.endHeaderActions ?: t.actionStrip?.actions)?.map(::name)}"
            is androidx.car.app.model.SectionedItemTemplate -> " actions=${t.header?.endHeaderActions?.map(::name)}"
            else -> ""
        }
    }

    /** A tab screen that is still loading has no active tab, and throws when asked for it. */
    private fun tabOf(t: Template?) = (t as? TabTemplate)?.takeUnless { it.isLoading }?.activeTabContentId

    /** A tab seen before comes back as it was, without waiting for the app. */
    override fun selectTab(contentId: String, tellApp: () -> Unit) {
        finishTabSwitch()
        val old = topView
        val screen = tabScreens[contentId]
        if (old != null && screen != null) {
            keepTab()
            val (wrapper, view) = screen
            restore(view)
            templateHost.addView(view, FrameLayout.LayoutParams(-1, -1))
            topView = view
            dropWaiting()
            awaitTab(contentId)
            fadeTabs(view, ready = true)
            showFabs(view)
            current = wrapper
            drawnFor = drawingKey()
            showingCached = true
        } else if (old != null) {
            dropWaiting()
            awaitTab(contentId)
            // Nothing to show yet: the old entries leave at once and make room for the same
            // placeholder a loading screen has, until the app answers.
            val body = renderer.body(old)
            body.animate().alpha(0f).setStartDelay(0).setDuration(CarMotion.OUT_MS).withLayer().start()
            val cover = coverEntries(old)
            // Should it never answer, they come back.
            body.postDelayed({
                if (topView === old && cover.parent != null && !templateHost.isBusy) {
                    templateHost.removeView(cover)
                    body.animate().alpha(1f).setStartDelay(0).start()
                    renderer.resetTabSelection(old)
                }
            }, TAB_PATIENCE_MS)
        }
        tellApp()
    }

    /** Stands in for the entries of a tab on its way, between [page]'s bars. */
    private var entriesCover: View? = null

    private fun coverEntries(page: View): View {
        removeEntriesCover()
        val cover = de.marcely.testauto.ui.LoadingRows(this)
        templateHost.addView(cover, FrameLayout.LayoutParams(-1, -1).apply {
            topMargin = renderer.topBarHeight(page)
            bottomMargin = renderer.bottomBarHeight(page)
        })
        entriesCover = cover
        return cover
    }

    private fun removeEntriesCover() {
        entriesCover?.let(templateHost::removeView)
        entriesCover = null
    }

    /** Remembers the tab that is showing, unless it is still loading. */
    private fun keepTab() {
        val wrapper = current ?: return
        val view = topView ?: return
        val id = tabOf(wrapper.template) ?: return
        if (!isLoading(wrapper.template)) tabScreens[id] = wrapper to view
    }

    /** Makes the screen [revealPrevious] brought up the current one. */
    private fun showPrevious(previous: Pair<TemplateWrapper, View>, depth: Int = currentDepth - 1) {
        behind.keys.removeAll { it >= depth }
        setAreaBackground(previous.first.template)
        removeEntriesCover()
        current = previous.first
        topView = previous.second
        showFabs(previous.second)
        currentDepth = depth
        drawnFor = drawingKey()
        showingCached = true
        holdBackUpdates()
    }

    // ---------------------------------------------------------------- swiping back

    private var underneath: Pair<TemplateWrapper, View>? = null
    private var underneathDepth = 0

    /** Where swiping down leads: from whatever was opened over the player back to it, else a step. */
    private fun swipeDepth(): Int {
        val player = playerDepth
        return if (player != null && player < currentDepth && behind[player]?.first?.template is MediaPlaybackTemplate) player
        else currentDepth - 1
    }
    /** A kept screen is showing until the app sends its own. */
    private var showingCached = false
    /** The app's latest screen, if it sent one while a finger was holding the current one. */
    private var deferred: TemplateWrapper? = null

    private fun setupSwipeBack() {
        templateHost.target = { topView }
        templateHost.canDismiss = {
            val template = current?.template
            alertView == null && template != null && closesDownwards(template, currentDepth)
        }
        templateHost.onDragStart = {
            finishTabSwitch()
            removeEntriesCover()
            topView?.let { renderer.body(it).alpha = 1f }
            // Screens have no background of their own: while one lies over another, it needs one.
            topView?.background = getDrawable(R.drawable.bg_sheet)
            underneathDepth = swipeDepth()
            underneath = revealPrevious(underneathDepth)
            if (underneath?.first?.template?.let(renderer::usesSurface) == true) uncoverSurface()
        }
        templateHost.onDragCancelled = {
            underneath?.let { templateHost.removeView(it.second) }
            underneath = null
            topView?.background = null
            current?.let { coverSurface(it.template, ms = 0) }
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
            val steps = if (previous != null) (currentDepth - underneathDepth).coerceAtLeast(1) else 1
            if (previous != null) showPrevious(previous, underneathDepth) else {
                topView = null
                showFabs(null)
            }
            templateHost.flingAway(leaving) { templateHost.removeView(leaving) }
            if (previous == null) { current = null; currentDepth--; drawnFor = null; dropWaiting() }
            expectReturn()
            // The app goes back a screen at a time.
            repeat(steps) { host.back() }
        }
    }

    // ---------------------------------------------------------------- host callbacks

    override fun onTemplate(wrapper: TemplateWrapper) {
        statusBox.removeCallbacks(showSlowSplash)
        statusBox.isVisible = false
        splash?.giveUpLater()
        // Not while a finger holds the screen: it would be replaced under it.
        if (templateHost.isBusy) { deferred = wrapper; return }
        dropWaiting()
        val quiet = quietUntil - SystemClock.uptimeMillis()
        val shown = current
        // A spinner for a screen whose content is there already: give the content time to come.
        // Most are replaced by their content within moments, and would only flash. A new
        // screen's spinner comes sooner than one over content that is there already.
        val hold = if (shown == null || !isLoading(wrapper.template) || isLoading(shown.template)) 0L
        else if (drawnFor == drawingKey() && isSameScreen(wrapper)) HOLD_SPINNER_MS
        else HOLD_NEW_SPINNER_MS
        // Apps often send several screens within milliseconds. Building one takes long, so
        // each waits a moment for a successor: only the last of a burst gets built.
        waiting = wrapper
        templateHost.postDelayed(showWaiting, maxOf(quiet, hold, BURST_MS))
    }

    /** The tab that was tapped, and how long (uptime) the app has to come up with it. */
    private var awaitedTab: String? = null
    private var awaitedUntil = 0L

    private fun awaitTab(contentId: String) {
        awaitedTab = contentId
        awaitedUntil = SystemClock.uptimeMillis() + TAB_PATIENCE_MS
    }

    /**
     * Whether [wrapper] is a newer version of the screen that is showing, to be put in its place
     * without any motion. Its id alone doesn't say: apps get a new one each time they redraw a
     * screen (Spotify sends most screens twice), which looked like opening it a second time. The
     * same kind of screen, as deep in the app's stack and on the same tab, is the same screen.
     */
    private fun isSameScreen(wrapper: TemplateWrapper): Boolean {
        val shown = current ?: return false
        if (wrapper.id == shown.id) return true
        return wrapper.templateInfosForScreenStack.size.coerceAtLeast(1) == currentDepth &&
            wrapper.template.javaClass == shown.template.javaClass &&
            tabOf(wrapper.template) == tabOf(shown.template)
    }

    /** How deep in the app's stack its playback view is, while it or a screen over it shows. */
    private var playerDepth: Int? = null

    @androidx.annotation.OptIn(androidx.car.app.annotations.ExperimentalCarApi::class)
    private fun noteScreen(template: Template, depth: Int) {
        if (depth <= 1) rootTabs = template as? TabTemplate
        if (template is MediaPlaybackTemplate) {
            // A tap that brings up the player picked something: skeletons until its track is
            // there. Not once it is, and not for long, as the tap may have been for the player only.
            if (current?.template !is MediaPlaybackTemplate && ::playback.isInitialized &&
                SystemClock.uptimeMillis() - tappedAt < PICK_MS && playback.track == trackAtTap
            ) playback.awaitTrack(null, null, PICK_WAIT_MS)
            tappedAt = 0
            playerDepth = depth
            playerHeader = template.header?.endHeaderActions.orEmpty()
        } else if (playerDepth?.let { depth <= it } == true) {
            playerDepth = null
        }
        val overPlayer = template !is MediaPlaybackTemplate && playerDepth != null
        renderer.playerActions = if (overPlayer) playerHeader else emptyList()
    }

    private var playerHeader: List<androidx.car.app.model.Action> = emptyList()

    /** The last tap (uptime), and the track playing then. */
    private var tappedAt = 0L
    private var trackAtTap: String? = null

    /** The tab screen everything else is opened from, if the app has one. */
    private var rootTabs: TabTemplate? = null

    /**
     * For a folder, the tab screen it was opened from. Null for anything else, such as what is
     * opened over the player (its queue, a Jam), which is closed like the sheet it is.
     */
    private fun folderOf(template: Template, depth: Int): TabTemplate? {
        if (depth <= 1 || playerDepth?.let { it < depth } == true) return null
        val browses = template is ListTemplate || template is GridTemplate || template is SectionedItemTemplate ||
            template is PaneTemplate || template is MessageTemplate
        // The tab screen as it was left; kept apart too, for when the screens are drawn anew.
        return (behind[1]?.first?.template as? TabTemplate ?: rootTabs)?.takeIf { browses }
    }

    /** A tab tapped inside a folder: back out to the tabs, then on to that one. */
    override fun leaveFolder(contentId: String, tellApp: () -> Unit) {
        finishTabSwitch()
        val steps = (currentDepth - 1).coerceAtLeast(1)
        val previous = revealPrevious(1)
        if (previous != null) {
            // On top, to come in over the folder.
            templateHost.removeView(previous.second)
            templateHost.addView(previous.second, FrameLayout.LayoutParams(-1, -1))
            showPrevious(previous, 1)
            fadeTabs(previous.second, ready = true)
        }
        if (previous != null) expectReturn()
        else if (steps > 1) {
            returningTo = 1
            returningUntil = SystemClock.uptimeMillis() + RETURN_PATIENCE_MS
        }
        // The app goes back a screen at a time.
        repeat(steps) { host.back() }
        if (previous == null) {
            awaitTab(contentId)
            tellApp()
        } else if (tabOf(previous.first.template) != contentId) {
            selectTab(contentId, tellApp)
        }
    }

    /**
     * On the way back, until (uptime): screens deeper than the one gone back to are skipped.
     * Those are the ones between when going several at once, and any the app sent before it
     * heard of the way back. Shown, they would reopen what was just closed: the playback view,
     * swiped away right after the screen over it, came back and had to be swiped again.
     */
    private var returningTo = 0
    private var returningUntil = 0L

    /** The screen now showing is where going back leads; the app has yet to get there. */
    private fun expectReturn() {
        returningTo = currentDepth
        returningUntil = SystemClock.uptimeMillis() + RETURN_PATIENCE_MS
    }

    private fun show(wrapper: TemplateWrapper) {
        if (isDestroyed) return
        if (templateHost.isBusy) { deferred = wrapper; return }
        val template = wrapper.template
        val depth = wrapper.templateInfosForScreenStack.size.coerceAtLeast(1)
        val refresh = isSameScreen(wrapper)
        // Another tab than the one asked for, sent before the app got to the tap: showing it
        // would jump back to a tab already left. It waits, in case it is the app's answer after
        // all (it didn't switch), and is dropped if the asked one comes.
        // A screen the app passes on the way back: it waits, in case the app stops there.
        val passing = returningUntil - SystemClock.uptimeMillis()
        if (passing > 0 && depth > returningTo) {
            waiting = wrapper
            templateHost.removeCallbacks(showWaiting)
            templateHost.postDelayed(showWaiting, passing)
            return
        }
        returningUntil = 0
        val stale = awaitedUntil - SystemClock.uptimeMillis()
        if (stale > 0 && template is TabTemplate && tabOf(template) != awaitedTab && depth == currentDepth) {
            waiting = wrapper
            templateHost.removeCallbacks(showWaiting)
            templateHost.postDelayed(showWaiting, stale)
            return
        }
        awaitedUntil = 0
        val old = topView
        val key = drawingKey()
        // The same content again (apps resend it often): the screen stays as it is.
        if (refresh && old != null && drawnFor == key && template == current?.template && entriesCover?.parent == null) {
            current = wrapper
            currentDepth = depth
            return
        }
        android.util.Log.d("CarTemplate", runCatching { describe(template) }.getOrDefault(template.javaClass.simpleName) +
            " [id=${wrapper.id.takeLast(6)} depth=$depth ${if (refresh) "update" else "new screen"}]")
        finishTabSwitch()
        // One place list after another, deeper, back or newer: changed where it is, so that the
        // map stays and only the card moves.
        // Its back arrow is drawn anew too, and mustn't take after whichever screen was drawn last.
        // The same goes for the screens over a map app's own map.
        val inPlace = template is PlaceListMapTemplate || renderer.usesSurface(template)
        if (inPlace) renderer.dragsDown = closesDownwards(template, depth)
        if (inPlace && old != null && drawnFor == key && entriesCover?.parent == null &&
            if (template is PlaceListMapTemplate) renderer.updatePlaceList(old, template)
            else renderer.updateMapPage(old, template)
        ) {
            if (renderer.usesSurface(template)) {
                showFabs(old)
                // The card may have come, gone or taken another size.
                old.post { reportVisibleArea(old) }
            }
            splash?.dismissWhenSettled()
            hasShown = true
            behind.keys.removeAll { it >= depth }
            current = wrapper
            currentDepth = depth
            return
        }
        val oldTab = tabOf(current?.template)
        val newTab = tabOf(template)
        val tabSwitch = old != null && oldTab != null && newTab != null && newTab != oldTab
        val oldScroll = old?.let(renderer::scrollState)
        behind.keys.removeAll { it >= depth }
        if (tabSwitch) keepTab()
        val previous = current
        if (!refresh && depth > currentDepth && previous != null && old != null) {
            behind[currentDepth] = previous to old
        }
        // The search bar stays as it is while the results under it change.
        if (refresh && old != null && drawnFor == key && template is SearchTemplate && renderer.updateSearch(old, template)) {
            current = wrapper
            currentDepth = depth
            return
        }
        noteScreen(template, depth)
        renderer.complete = oldScroll != null
        val buildingSince = SystemClock.uptimeMillis()
        val folder = folderOf(template, depth)
        // As setupSwipeBack has it: which screens can be dragged down to leave.
        renderer.dragsDown = closesDownwards(template, depth)
        val view = renderer.render(template, within = folder)
        android.util.Log.d("CarTemplate", "built in ${SystemClock.uptimeMillis() - buildingSince} ms")
        val ticket = ++presenting
        val present = {
            // Unless a newer screen came while this one was being completed.
            if (ticket == presenting && !isDestroyed) present(wrapper, view, old, refresh, depth, key, tabSwitch, oldScroll, previous)
        }
        if (old != null && renderer.isIncomplete(view)) {
            var presented = false
            val once = {
                if (!presented) {
                    presented = true
                    renderer.stopWaiting(view)
                    present()
                }
            }
            renderer.onComplete(view, once)
            templateHost.postDelayed(once, BUILD_PATIENCE_MS)
        } else present()
    }

    /** Which screen is the latest asked for. */
    private var presenting = 0

    /** Puts [view], drawn for [wrapper], in the place of [old]. */
    private fun present(
        wrapper: TemplateWrapper, view: View, old: View?, refresh: Boolean, depth: Int, key: Any,
        tabSwitch: Boolean, oldScroll: android.os.Parcelable?, previous: TemplateWrapper?,
    ) {
        // A finger took hold of the screen meanwhile, or it is another one by now.
        if (templateHost.isBusy || old !== topView) {
            deferred = wrapper
            if (!templateHost.isBusy) { deferred = null; onTemplate(wrapper) }
            return
        }
        val template = wrapper.template
        // There is something to see now. More steps may follow: they stay covered too.
        if (!isLoading(template)) splash?.dismissWhenSettled()
        hasShown = true
        finishTabSwitch()
        val useSurface = renderer.usesSurface(template)
        // Once a map has been shown, its surface stays: other screens lie over it.
        if (useSurface) surface.isVisible = true
        setAreaBackground(template)
        templateHost.addView(view, if (refresh && old != null) templateHost.indexOfChild(old) + 1 else -1, FrameLayout.LayoutParams(-1, -1))
        topView = view
        if (!tabSwitch) removeEntriesCover()

        val appearing = embedded && !appeared
        if (!isLoading(template)) appeared = true
        if (appearing) {
            old?.let { it.animate().cancel(); templateHost.removeView(it) }
        } else if (tabSwitch) {
            fadeTabs(view, ready = !isLoading(template))
        } else if (refresh) {
            // Same screen updated in place (Android Auto keeps the scroll position, no animation),
            // except that content arriving after the spinner fades in.
            if (old != null) {
                replaceInPlace(old, view)
            }
            if (oldScroll != null) renderer.restoreScroll(view, oldScroll)
        } else {
            val before = previous?.template
            // Going deeper the new screen may be a sheet; going back, the one that leaves.
            // Search results take over from the search in a fade, with nothing sliding.
            val results = before is SearchTemplate && template !is MediaPlaybackTemplate && depth > currentDepth
            if (results) renderer.headersOf(view).forEach {
                it.alpha = 0f
                it.animate().alpha(1f).setDuration(SEARCH_FADE_MS).start()
            }
            val up = if (old != null && depth > currentDepth && !results) sheetFor(before, template, depth) else null
            val down = if (old != null && before != null && depth < currentDepth) sheetFor(template, before, currentDepth)
                else null
            when {
                up != null -> rise(old!!, view, up, ownBackground = template is MediaPlaybackTemplate)
                down != null -> sink(old!!, view, down, ownBackground = before is MediaPlaybackTemplate)
                else -> fadeTabs(view, ready = !isLoading(template))
            }
        }
        if (!refresh || !isLoading(template)) showingCached = false
        showFabs(view)
        current = wrapper
        currentDepth = depth
        drawnFor = key
        renderedTabsAtBottom = CarRail.Settings.tabsAtBottom(this)
        if (useSurface) view.post { reportVisibleArea(view) }
    }

    /** Apps sit on Android Auto's rounded grey panel; maps fill their area. */
    private fun setAreaBackground(t: Template) {
        if (renderer.isMapTemplate(t)) area.setBackgroundColor(if (renderer.usesSurface(t)) 0 else PLACE_MAP_BACKGROUND)
        else area.setBackgroundResource(R.drawable.bg_media_panel)
        coverSurface(t)
    }

    /**
     * Hides the map from a screen that [t] doesn't draw on it, or uncovers it, in a short fade.
     * The area's own background can't: the surface cuts through whatever is behind it.
     */
    private fun coverSurface(t: Template, ms: Long = FADE_IN_MS) {
        val cover = surface.isVisible && !renderer.usesSurface(t)
        // Touches on a covered map mustn't move it.
        surfaceCover.isClickable = cover
        surfaceCover.animate().cancel()
        if (cover) {
            // Opaque to the corners, where the panel is round.
            val under = if (renderer.isMapTemplate(t)) ColorDrawable(PLACE_MAP_BACKGROUND)
                else LayerDrawable(arrayOf(ColorDrawable(getColor(R.color.car_bg)), getDrawable(R.drawable.bg_media_panel)!!))
            surfaceCover.background = under
            if (!surfaceCover.isVisible) surfaceCover.alpha = if (ms > 0) 0f else 1f
            surfaceCover.isVisible = true
            surfaceCover.animate().alpha(1f).setDuration(ms).withEndAction(null).start()
        } else if (surfaceCover.isVisible) {
            surfaceCover.animate().alpha(0f).setDuration(ms)
                .withEndAction { surfaceCover.isVisible = false }.start()
        }
    }

    /** Shows the map at once, where something is about to move off it. */
    private fun uncoverSurface() {
        surfaceCover.animate().cancel()
        surfaceCover.isVisible = false
    }

    /** One screen's entries taking over from another's, as in the media library. */
    private val swap by lazy { CarMotion.Swap(templateHost) }

    /** Ends a change still under way, for what is about to touch its screens. */
    private fun finishTabSwitch() {
        finishSheet()
        if (!swap.isRunning) return
        swap.finish()
        swap.cancel()
        removeAllBut(topView)
        topView?.let { page ->
            page.visibility = View.VISIBLE
            for (v in listOf(page, renderer.body(page))) {
                v.animate().cancel()
                v.alpha = 1f
                v.translationX = 0f
            }
        }
    }

    /**
     * Brings [new] in for what shows now, a tab's page or a folder's alike. Only the entries
     * below the bars fade; the new bars take the old ones' place at once. With the new entries
     * not [ready], the old ones make way for the loading placeholder.
     */
    private fun fadeTabs(new: View, ready: Boolean) {
        val shown = (0 until templateHost.childCount).map(templateHost::getChildAt)
            .filter { it !== new && it.visibility == View.VISIBLE }
        // The placeholder is up already: the loading page's own simply carries on from it.
        if (!ready && entriesCover?.parent != null) {
            removeAllBut(new)
            entriesCover = null
            return
        }
        removeAllBut(new, *shown.toTypedArray())
        val pages = shown.associateBy(renderer::body)
        // The app's next updates wait until the change is through.
        quietUntil = SystemClock.uptimeMillis() + CarMotion.SWAP_MS
        val ownBars = renderer.headersOf(new).isNotEmpty()
        swap.start(
            leaving = pages.keys.toList(), arriving = renderer.body(new), dim = ready,
            hidden = true,
            show = {
                new.visibility = View.VISIBLE
                // The new page's bars show at once, in place of the old ones: never both.
                if (ownBars) shown.forEach { old -> renderer.headersOf(old).forEach { it.visibility = View.INVISIBLE } }
            },
            retire = { gone -> pages[gone]?.let(templateHost::removeView) },
            isCurrent = { topView === new },
        )
    }

    /**
     * Puts [page]'s floating buttons over the screens. They aren't part of any page's motion:
     * they stay where they are while pages come and go, and change at once.
     */
    private fun showFabs(page: View?) {
        val buttons = page?.let(renderer::fabsOf)
        // A page still loading doesn't know its buttons yet: those there stay meanwhile.
        if (buttons == null && page != null && renderer.isLoading(page)) return
        if (fabHost.getChildAt(0) === buttons) return
        fabHost.removeAllViews()
        if (page == null || buttons == null) return
        (buttons.parent as? android.view.ViewGroup)?.removeView(buttons)
        val edge = (16 * resources.displayMetrics.density).toInt()
        fabHost.addView(buttons, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
            // Above a bar along the bottom.
            setMargins(0, 0, edge, edge + renderer.bottomBarHeight(page))
        })
        updateEqualizers(buttons)
    }

    /** What can be read in [v]. */
    private fun texts(v: View, into: MutableList<String> = ArrayList()): List<String> {
        if (v is TextView) into += v.text.toString()
        else if (v is android.view.ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), into)
        return into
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

    /** The equalizer bars on a template only move while something plays. */
    private fun updateEqualizers(v: View) {
        if (v is EqualizerView) v.playing = playback.isPlaying
        else if (v is android.view.ViewGroup) for (i in 0 until v.childCount) updateEqualizers(v.getChildAt(i))
    }

    private fun layoutDirectionRtl() = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL

    override fun onToast(text: CharSequence, duration: Int) =
        notice.show(text, if (duration == Toast.LENGTH_LONG) 3500L else 2000L)

    override fun onAlert(alert: Alert) {
        val card = try {
            alertCard(alert)
        } catch (e: Exception) {
            android.util.Log.w("CarAppActivity", "can't show an alert of ${app.packageName}", e)
            return
        }
        alertView?.let { overlayHost.removeView(it) }
        val d = resources.displayMetrics.density
        val wide = (520 * d).toInt()
        val width = if (overlayHost.width > 0) minOf(wide, overlayHost.width - (24 * d).toInt()) else wide
        overlayHost.addView(card, FrameLayout.LayoutParams(width, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = (16 * d).toInt() })
        card.translationY = -120 * d
        card.animate().translationY(0f).setDuration(300).setInterpolator(emphasized).start()
        alertView = card
        if (alert.durationMillis > 0) card.postDelayed({ if (alertView === card) dismissAlert(alert, AlertCallback.REASON_TIMEOUT) }, alert.durationMillis)
    }

    private fun alertCard(alert: Alert): View {
        val d = resources.displayMetrics.density
        return LinearLayout(this).apply {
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
                        sendToApp { a.onClickDelegate?.sendClick(done()) }
                        removeAlertView()
                    }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (12 * d).toInt() })
                }
                addView(row)
            }
        }
    }

    override fun onDismissAlert(id: Int) {
        val a = alertView?.tag as? Alert ?: return
        if (a.id == id) removeAlertView()
    }

    private fun dismissAlert(alert: Alert, reason: Int) {
        sendToApp { alert.callbackDelegate?.sendCancel(reason, done()) }
        removeAlertView()
    }

    private fun removeAlertView() {
        val v = alertView ?: return
        alertView = null
        v.animate().translationY(-v.height.toFloat() - 32).alpha(0f).setDuration(200).withEndAction { overlayHost.removeView(v) }.start()
    }

    override fun onSurfaceCallback(callback: ISurfaceCallback?) {
        surfaceCallback = callback
        reportedArea = null
        if (callback != null && surfaceReady) sendSurface(surface.holder)
    }

    override fun onStartCarApp(intent: Intent) {
        val destination = intent.data?.toString()
        when (LaunchRules.carAppStart(intent.action, destination, intent.component?.packageName,
            intent.`package`, app.packageName)
        ) {
            LaunchRules.CarAppStart.NAVIGATE -> navigate(destination)
            // An intent of our own with nothing but the number. Never by way of root.
            LaunchRules.CarAppStart.DIAL -> startOutside(Intent(Intent.ACTION_DIAL, intent.data))
            LaunchRules.CarAppStart.OWN_APP -> startOwnScreen(intent)
            LaunchRules.CarAppStart.REFUSED -> refuseStart(intent)
        }
    }

    /** A screen of the car app's own, asked for with [intent]: shown inside this one where that works. */
    private fun startOwnScreen(intent: Intent) {
        val target = ownActivity(intent) ?: return refuseStart(intent)
        // Embedded already, there is no room for another screen inside.
        if (embedded) startOutside(target)
        else inside.show(app.label, LaunchTarget.Explicit(target, ownTask = false)) { startOutside(target) }
    }

    /**
     * [intent] aimed at the activity of the car app that it means, or null if that is none. What
     * could lead elsewhere or hand out access is left behind: selector, clip data and flags.
     */
    private fun ownActivity(intent: Intent): Intent? = try {
        val clean = Intent(intent).apply {
            selector = null
            clipData = null
            flags = 0
            setPackage(null)
        }
        val component = clean.component
            ?: packageManager.resolveActivity(Intent(clean).setPackage(app.packageName), 0)
                ?.activityInfo?.let { ComponentName(it.packageName, it.name) }
        component
            ?.takeIf { packageManager.getActivityInfo(it, 0).packageName == app.packageName }
            ?.let { clean.setComponent(it) }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun startOutside(target: Intent) {
        try {
            startActivity(Intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            onToast(getString(R.string.shortcut_app_missing), Toast.LENGTH_SHORT)
        }
    }

    private fun refuseStart(intent: Intent) {
        // Not its data, which may say where the user is going or whom they know.
        android.util.Log.w("CarAppActivity", "${app.packageName} may not start " +
            "${intent.component?.flattenToShortString() ?: intent.action}")
        onToast(getString(R.string.cal_start_refused, app.label), Toast.LENGTH_SHORT)
    }

    /** To the standard navigation app's car screen. While there is none, the drawer asks for it. */
    private fun navigate(destination: String?) {
        val context = applicationContext
        ArtLoader.background {
            val apps = Navigation.apps(context)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val standard = Navigation.standard(this, apps)
                when {
                    standard != null -> navigateWith(standard, destination)
                    apps.isEmpty() -> onToast(getString(R.string.navigation_app_none), Toast.LENGTH_LONG)
                    else -> rail.pickApp(R.string.navigation_app_choose, apps) {
                        CarRail.Settings.setNavigationApp(this, it.packageName)
                        navigateWith(it, destination)
                    }
                }
            }
        }
    }

    private fun navigateWith(target: MediaApp, destination: String?) {
        if (destination != null) Navigation.send(target.packageName, destination)
        // This very screen's app takes it where it is.
        if (target.packageName == app.packageName && target.serviceClass == app.serviceClass) takeDestination()
        else rail.open(target)
    }

    /** Hands the app a destination that was meant for it ([Navigation]). */
    private fun takeDestination() {
        if (app.carAppCategory != MediaApp.CATEGORY_NAVIGATION) return
        val destination = Navigation.take(app.packageName) ?: return
        // What acts on the guidance under way ([VoiceCommand.Control]) is viewed, not navigated to.
        val action = if (destination.startsWith(VoiceCommand.CONTROL_SCHEME)) Intent.ACTION_VIEW else Navigation.ACTION_NAVIGATE
        host.newIntent(Intent(action, Uri.parse(Navigation.forCarApp(destination))).setComponent(app.component))
    }

    /** Other activities shown as a screen of this one. */
    private val inside by lazy {
        EmbeddedScreen(area).apply {
            onNoRoot = { onToast(getString(R.string.embed_needs_root), Toast.LENGTH_LONG) }
        }
    }

    private var navigating = false

    override fun onNavigationActive(active: Boolean) {
        navigating = active
    }

    override fun onTrip(trip: androidx.car.app.navigation.model.Trip) {
        navigating = true
    }

    override fun isNavigating() = navigating

    override fun stopNavigation() = host.stopNavigation()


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
        updateEqualizers(fabHost)
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        // Steering-wheel / hardware media keys go to a templated media app's session.
        val c = mediaController
        if (c != null && event != null && de.marcely.testauto.media.MediaKeys.isSessionKey(keyCode)) return c.dispatchMediaButtonEvent(event)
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

    override val search = CarSearch(this)

    override fun openSwitcher() = rail.showLauncher(mediaOnly = app.carAppCategory == MediaApp.CATEGORY_MEDIA)

    override val appLabel: CharSequence get() = app.label

    override fun titleClick(title: CharSequence): (() -> Unit)? =
        if (CarRail.Settings.switcherHere(this) && title.toString() == app.label.toString()) {
            { rail.showLauncher(mediaOnly = true) }
        } else null

    override fun showPlayback() {
        splash?.dismiss()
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

    override fun onFinish() = leave()

    /** Covers the screen while the app starts. */
    private var splash: StartupSplash? = null
    /** The app's screens were let go: they are built again when this one comes back. */
    private var startsOver = false
    /** Which of the starts is the latest. */
    private var startGeneration = 0
    /** A screen of the app's has been up in this activity. */
    private var hasShown = false

    /** The media library's splash screen. Embedded, the screen is part of another: no cover. */
    private fun cover() {
        if (!embedded) showSplash()
    }

    private fun showSplash() {
        splash?.cancel()
        val view = findViewById<View>(R.id.startup)
        // Until the app answers, this is all there is: its icon opens the drawer, to get away.
        view.findViewById<View>(R.id.startup_icon).setOnClickListener {
            if (CarRail.Settings.switcherHere(this)) openSwitcher()
        }
        splash = StartupSplash(view, MediaAccent.forApp(this, app.packageName).strong, patient = true)
        appIcon?.let { splash?.setIcon(it) }
    }

    override fun onFailure(message: String, unknownHost: Boolean) {
        // What went wrong, and what is being done about it, must be readable.
        splash?.dismiss()
        if (current != null && !unknownHost) { onToast(message, Toast.LENGTH_LONG); return }
        android.util.Log.w("CarAppActivity", "${app.packageName}: car screen failed: $message")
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
        // (One that has shown here before just failed this once: not remembered as broken.)
        // With the setup at fault it is explained instead: the car screen may well work once
        // that is fixed. (Without being marked broken, it is also what the library would reopen.)
        val problem = SetupProblem.diagnose(this, app.label, unknownHost)
        if (problem == null && current == null && !hasShown && app.carAppCategory == MediaApp.CATEGORY_MEDIA) {
            android.util.Log.w("CarAppActivity", "${app.packageName}: templated media failed ($message), using the media library")
            CalFallback.markBroken(this, app)
            if (openClassicMedia()) return
        }
        if (problem != null) {
            showStatus(problem.message, progress = false,
                actions = problem.fixes + (getString(R.string.retry) to { restartHost() }))
            return
        }
        val text = if (disabled) {
            actions += getString(R.string.cal_unlock_root) to { unlockWithRoot() }
            getString(R.string.cal_service_disabled, app.label)
        } else if (unknownHost && SpoofBridge.active(this)) {
            actions += getString(R.string.cal_unlock_root) to { unlockWithRoot() }
            getString(R.string.cal_unknown_host, app.label)
        } else getString(R.string.cal_failed, app.label, message)
        actions += getString(R.string.retry) to { restartHost() }
        actions += getString(R.string.open_app_plain) to {
            packageManager.getLaunchIntentForPackage(app.packageName)?.let { startSafely(it) }
        }
        showStatus(text, progress = false, actions = actions)
    }

    /** Replaces this screen with the app's classic media-library screen. False if it has none. */
    private fun openClassicMedia(): Boolean {
        val classic = MediaApp.classicMedia(this, app.packageName) ?: return false
        val next = de.marcely.testauto.apps.Shortcuts.launchIntent(this, classic).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        CarSession.entryOf(intent)?.let { next.putExtra(CarSession.EXTRA_ENTRY, it) }
        startActivity(next)
        finishAndRemoveTask()
        return true
    }

    private fun restartHost() {
        // With nothing of the app's to look at meanwhile, the splash screen comes at once.
        showSplashDelayed(if (current == null) 0 else SPLASH_DELAY_MS)
        forgetScreens()
        drawnFor = null
        host.stop()
        host.start()
        // Otherwise onResume does it.
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) host.resume()
    }

    private var autoUnlockTried = false

    private fun unlockWithRoot() {
        showStatus(getString(R.string.cal_unlocking, app.label), progress = true)
        Thread {
            // Throws for a name it won't hand to a root shell.
            val ok = try {
                ModuleScope.prepare(app.packageName, app.serviceClass)
            } catch (e: Exception) {
                android.util.Log.w("CarAppActivity", "can't unlock ${app.packageName}", e)
                false
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (!ok) {
                    showStatus(getString(R.string.cal_unlock_failed, app.label), progress = false,
                        actions = listOf(getString(R.string.retry) to { restartHost() }))
                } else if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                    restartHost()
                } else {
                    // Out of sight: onStart connects. The app was restarted, so the old line goes.
                    host.stop()
                    clearScreens()
                    showSplashDelayed()
                }
            }
        }.start()
    }

    /** Brings up the splash screen (again) if the app hasn't answered by the time this runs. */
    private val showSlowSplash = Runnable { if (splash?.isUp != true) showSplash() }

    private val SPLASH_DELAY_MS = 3000L
    private val KEEP_SCREENS_MS = 15_000L
    private val FADE_OUT_MS = 70L
    private val FADE_IN_MS = 150L
    private val PUSH_MS = 220L
    private val SHEET_PATIENCE_MS = 400L
    private val TAB_PATIENCE_MS = 4000L
    private val HOLD_SPINNER_MS = 1200L
    private val HOLD_NEW_SPINNER_MS = 300L
    private val BURST_MS = 32L
    private val RETURN_PATIENCE_MS = 1500L
    private val SEARCH_FADE_MS = 240L
    /** The longest a screen waits for the last of its rows before it is shown without them. */
    private val BUILD_PATIENCE_MS = 350L

    private fun showSplashDelayed(delay: Long = SPLASH_DELAY_MS) {
        statusBox.removeCallbacks(showSlowSplash)
        statusBox.isVisible = false
        statusBox.postDelayed(showSlowSplash, delay)
    }

    private fun showStatus(text: String, progress: Boolean, actions: List<Pair<String, () -> Unit>> = emptyList()) {
        statusBox.removeCallbacks(showSlowSplash)
        splash?.dismiss()
        statusBox.isVisible = true
        statusText.text = text
        findViewById<View>(R.id.status_progress).isVisible = progress
        statusActions.removeAllViews()
        val d = resources.displayMetrics.density
        // More than two don't fit side by side on a narrow screen.
        val stacked = actions.size > 2
        statusActions.orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        statusActions.gravity = android.view.Gravity.CENTER_HORIZONTAL
        actions.forEachIndexed { i, (label, action) ->
            statusActions.addView(pillButton(label, primary = i == 0) { action() },
                LinearLayout.LayoutParams(-2, -2).apply {
                    if (i > 0 && stacked) topMargin = (4 * d).toInt()
                    else if (i > 0) marginStart = (12 * d).toInt()
                })
        }
    }

    // ---------------------------------------------------------------- renderer callbacks

    override fun onBack() {
        tappedAt = 0 // Going back picks nothing.
        host.back()
    }

    /** Templated conversations use Android Auto's conversation view: read aloud, voice reply. */
    override fun openConversation(item: ConversationItem) = conversations.open(CarConversations.Conversation(
        title = CarModel.text(this, item.title) ?: "",
        isGroup = item.isGroupConversation,
        messages = item.messages.map { m ->
            CarConversations.Message(m.sender?.name ?: item.self.name, CarModel.text(this, m.body) ?: "", m.receivedTimeEpochMillis, m.isRead)
        },
        canReply = true,
        bindIcon = { v -> item.icon?.let { CarModel.icon(v, it, appIcon) } },
        markRead = { sendToApp { item.conversationCallbackDelegate.sendMarkAsRead(done()) } },
        reply = { text, cb ->
            val id = ++replyCount
            pendingReplies[id] = cb
            val answer = ReplyAnswer(this, id)
            if (!sendToApp { item.conversationCallbackDelegate.sendTextReply(text, answer) }) replied(id, false)
        },
    ))

    /** Replies the app has yet to answer. Held here: the app only holds a [ReplyAnswer]. */
    private val pendingReplies = HashMap<Int, (Boolean) -> Unit>()
    private var replyCount = 0

    private fun replied(id: Int, sent: Boolean) {
        pendingReplies.remove(id)?.invoke(sent)
    }

    /** Like [Done], holding the screen only weakly. */
    private class ReplyAnswer(activity: CarAppActivity, private val id: Int) : OnDoneCallback {
        private val screen = java.lang.ref.WeakReference(activity)

        // Called on a binder thread.
        override fun onSuccess(response: Bundleable?) = deliver(true)
        override fun onFailure(response: Bundleable) = deliver(false)

        private fun deliver(sent: Boolean) {
            val activity = screen.get() ?: return
            activity.runOnUiThread { if (!activity.isDestroyed) activity.replied(id, sent) }
        }
    }

    override fun done(): OnDoneCallback = Done(this)

    /**
     * What the app answers to a tap. It holds on to this as long as it likes, so the screen is
     * only held weakly.
     */
    private class Done(activity: CarAppActivity) : OnDoneCallback {
        private val screen = java.lang.ref.WeakReference(activity)

        // Called on a binder thread.
        override fun onFailure(response: Bundleable) {
            val activity = screen.get() ?: return
            activity.runOnUiThread {
                if (!activity.isDestroyed) activity.onToast(activity.getString(R.string.load_failed), Toast.LENGTH_SHORT)
            }
        }
    }

    override fun openUrl(url: String) {
        if (Navigation.isDestination(url)) {
            navigate(url)
            return
        }
        val address = Uri.parse(url)
        // The address is the app's: anything but a web page is only shown.
        if (address.scheme?.lowercase() !in WEB_SCHEMES) {
            onToast(url, Toast.LENGTH_LONG)
            return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, address).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            onToast(url, Toast.LENGTH_LONG)
        }
    }

    /**
     * Android Auto's conversation view: the messages, read aloud on open; reply by voice (or the
     * keyboard when no recognizer exists) and mark as read.
     */
    private fun pillButton(label: CharSequence, primary: Boolean = false, icon: Int = 0, onClick: () -> Unit) =
        carPillButton(this, label, primary, icon, onClick)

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
            reportedArea = null
            current?.let { reportVisibleArea(topView) }
        } catch (_: Exception) {}
    }

    /** What the map app was last told: it redraws on every word. */
    private var reportedArea: Pair<Rect, Rect>? = null

    override fun mapCoverChanged(page: View) {
        // Once laid out.
        page.post {
            if (page === topView && current?.template?.let(renderer::usesSurface) == true) reportVisibleArea(page)
        }
    }

    /**
     * Tells the map app which part of its surface our cards and buttons leave free. The visible
     * area grows as the buttons fade away (apps move their speed display into the corner then);
     * the stable one is what stays free either way.
     */
    private fun reportVisibleArea(overlay: View?) {
        val cb = surfaceCallback ?: return
        var left = 0
        val visible = Rect(0, 0, surface.width, surface.height)
        val stable = Rect(visible)
        (overlay as? FrameLayout)?.let { f ->
            for (i in 0 until f.childCount) {
                val c = f.getChildAt(i)
                if (c is FadingStrip) {
                    if (!c.hasButtons || c.width == 0) continue
                    for ((area, taken) in listOf(visible to c.covers, stable to true)) {
                        if (!taken) continue
                        if (c.orientation == LinearLayout.VERTICAL) area.right = minOf(area.right, c.left)
                        else area.top = maxOf(area.top, c.bottom)
                    }
                // A card on its way out is disabled: it covers nothing any more.
                } else if (c.isVisible && c.isEnabled && c.left < f.width / 4 && c.height > f.height / 2) {
                    left = maxOf(left, c.right)
                }
            }
        }
        visible.left = left
        stable.left = left
        if (reportedArea == visible to stable) return
        reportedArea = visible to stable
        try {
            cb.onVisibleAreaChanged(visible, noop)
            cb.onStableAreaChanged(stable, noop)
        } catch (_: Exception) {}
    }

    private val noop = object : IOnDoneCallback.Stub() {
        override fun onSuccess(response: Bundleable?) {}
        override fun onFailure(response: Bundleable?) {}
        override fun getInterfaceVersion() = IOnDoneCallback.VERSION
    }

    companion object {
        const val EXTRA_EMBEDDED = "de.marcely.testauto.EMBEDDED"
        private const val PLACE_MAP_BACKGROUND = 0xFF1B1D20.toInt()
        private const val REQUEST_LOCATION = 71
        private const val REQUEST_MICROPHONE = 72
        /** How long after a voice request its result is waited for before the player is left alone. */
        private const val VOICE_PLAYBACK_MS = 20_000L
        /** How soon after a tap the player has to come up for the tap to count as a pick. */
        private const val PICK_MS = 3000L
        /** The longest skeletons wait for it. */
        private const val PICK_WAIT_MS = 4000L
        private val WEB_SCHEMES = setOf("http", "https")
    }
}
