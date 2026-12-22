package de.marcely.testauto.projection

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import de.marcely.testauto.install.AndroidAutoInstaller
import de.marcely.testauto.ui.ArtLoader
import de.marcely.testauto.ui.carPillButton
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.ui.CarSearch
import de.marcely.testauto.session.CarSession
import de.marcely.testauto.media.MediaAccent
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.session.Navigation
import de.marcely.testauto.R
import de.marcely.testauto.setup.SetupProblem
import de.marcely.testauto.ui.StartupSplash
import de.marcely.testauto.carapp.ModuleScope
import de.marcely.testauto.util.receiveSafely
import de.marcely.testauto.util.startSafely

/**
 * Hosts Google Maps' real Android Auto car screen inside this app. A [SurfaceView] provides the
 * render target; [ProjectionHost] binds Maps and asks it to draw there, and touches are forwarded
 * back. Requires the :aahook module to be active and scoped to Maps (it clears Maps' permission
 * wall); otherwise onSetup is refused and we explain what is missing.
 */
class CarProjectionActivity : AppCompatActivity(), ProjectionHost.Listener, de.marcely.testauto.voice.CarScreen {

    private lateinit var surfaceView: SurfaceView
    private lateinit var errorBox: LinearLayout
    private lateinit var errorPage: ScrollView
    private var awaitingAndroidAuto = false
    private var listensForVoice = false
    private lateinit var keyboard: KeyboardInput
    private var host: ProjectionHost? = null
    private lateinit var rail: CarRail
    private var started = false
    private var hostWidth = 0
    private var hostHeight = 0
    /** Covers the screen while Maps starts, as with the media apps. */
    private var splash: StartupSplash? = null
    private var mapsIcon: Bitmap? = null
    /** The surface went away and Maps starts anew when it is back: covered again. */
    private var startsOver = false
    private val reveal = Runnable { splash?.dismiss() }
    /** Maps was bound but never told us it started. */
    private val startTimeout = Runnable {
        dropHost()
        showError(getString(R.string.proj_no_answer))
    }
    /** How often in a row the connection was lost and taken up again. */
    private var reconnects = 0
    /** When (uptime) the latest projection started drawing, 0 while none has. */
    private var drawingSince = 0L
    private var reconnect: Runnable? = null
    /** The size the surface is changing to. */
    private var newWidth = 0
    private var newHeight = 0
    /** Maps' car display has a fixed size per session: a new one, once the size has settled. */
    private val applySize = Runnable {
        if (started && host != null && (newWidth != hostWidth || newHeight != hostHeight)) {
            dropHost()
            startProjection(CarProjection.projectionComponent(this, mapsPackage) ?: return@Runnable, newWidth, newHeight)
        }
    }
    /** What this screen shows, for telling a reload from a fresh opening. */
    private var app: MediaApp? = null
    /** The copy of Maps this screen hosts. */
    private lateinit var mapsPackage: String

    private val voice = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val query = r.data?.takeIf { r.resultCode == Activity.RESULT_OK }
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            ?: return@registerForActivityResult
        goTo(query)
    }

    /** Listening with the car screen's own look. */
    private val voiceInput = de.marcely.testauto.voice.dictation.VoiceInput(this)

    private fun goTo(query: String) {
        // The way into Maps' car screen is the destination it starts with. With the surface gone
        // meanwhile, the projection that starts once it is back takes it.
        Navigation.send(mapsPackage, "google.navigation:q=" + Uri.encode(query))
        restartForDestination()
    }

    /** The mic in Maps' car screen was tapped: :aahook passes on what Maps asks Android Auto for. */
    private val voiceRequests = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Any app can send this. From Android 14 on the sender can be told, which :aahook
            // has Maps allow; before that there is no way to.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                sentFromPackage != mapsPackage
            ) {
                android.util.Log.w("CarProjectionActivity", "voice search asked for by $sentFromPackage: ignored")
                return
            }
            startVoice()
        }
    }

    /** Maps' text field gained or lost focus: the phone's keyboard follows. */
    private val keyboardRequests = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = receiveSafely {
            // As for the voice search: from Android 14 on the sender can be told.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                sentFromPackage != mapsPackage
            ) return
            if (intent.getBooleanExtra(EXTRA_SHOW_KEYBOARD, false)) keyboard.show() else keyboard.hide()
        }
    }

    /** :aahook asks which changes to the buttons of the copy of Maps shown here are wanted. */
    private val buttonQuestions = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = receiveSafely {
            if (!isOrderedBroadcast || intent.getStringExtra(EXTRA_MAPS_PACKAGE) != mapsPackage) return
            val screen = this@CarProjectionActivity
            getResultExtras(true).apply {
                // As on the other car screens: only for an app the switcher has in a list.
                putBoolean(EXTRA_SWITCHER, CarRail.Settings.patchEnabled(screen, CarRail.Settings.Patch.MAPS_SWITCHER) &&
                    CarRail.Settings.switcherHere(screen))
                val remove = CarRail.Settings.patchEnabled(screen, CarRail.Settings.Patch.MAPS_MOVE_BUTTONS)
                // The order is part of the patch: off, Maps keeps its own.
                if (remove) {
                    putString(EXTRA_BUTTON_ORDER,
                        CarRail.Settings.mapsButtonOrder(screen).joinToString(",") { it.key })
                }
                for (button in CarRail.Settings.MapsButton.entries.filter { it.removable }) {
                    putBoolean(EXTRA_REMOVE_BUTTON + button.key,
                        remove && CarRail.Settings.mapsButtonRemoved(screen, button))
                }
            }
        }
    }

    /** The app switcher button :aahook puts into Maps' car screen was tapped. */
    private val switcherRequests = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // As for the voice search: from Android 14 on the sender can be told.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                sentFromPackage != mapsPackage
            ) return
            if (CarRail.Settings.switcherHere(this@CarProjectionActivity)) rail.showLauncher(mediaOnly = false)
        }
    }

    /** Listens for Maps. Without voice search on this phone, typing in Maps remains. */
    private fun startVoice() {
        // Android Auto's style first; the recognizer's own screen where there is no recognizer.
        if (voiceInput.start(
                onResult = ::goTo,
                onEnd = { failed ->
                    if (failed) Toast.makeText(this, R.string.voice_unavailable_maps, Toast.LENGTH_LONG).show()
                },
            )
        ) return
        if (CarSearch.intentAvailable(this)) {
            try {
                voice.launch(CarSearch.speechIntent()
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_prompt_destination)))
                return
            } catch (_: ActivityNotFoundException) {
                CarSearch.voiceFailed()
            } catch (_: SecurityException) {
                CarSearch.voiceFailed()
            }
        }
        Toast.makeText(this, R.string.voice_unavailable_maps, Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        de.marcely.testauto.ui.CarRail.Settings.applyTheme(this)
        super.onCreate(savedInstanceState)
        if (de.marcely.testauto.setup.SetupGateActivity.blocks(this)) return
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }

        surfaceView = SurfaceView(this)
        root.addView(surfaceView, FrameLayout.LayoutParams(-1, -1))
        keyboard = KeyboardInput(this) { event -> host?.sendKey(event) }
        root.addView(keyboard, FrameLayout.LayoutParams(1, 1))

        errorBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(px(32), px(32), px(32), px(32))
        }
        // Scrolls where the buttons don't all fit, as on a landscape phone.
        errorPage = ScrollView(this).apply {
            isFillViewport = true
            isVisible = false
            val panel = android.util.TypedValue()
            theme.resolveAttribute(R.attr.carPanelColor, panel, true)
            setBackgroundColor(panel.data)
            addView(errorBox, FrameLayout.LayoutParams(-1, -2))
        }
        root.addView(errorPage, FrameLayout.LayoutParams(-1, -1))

        app = MediaApp.fromIntent(this, intent)
        mapsPackage = app?.packageName ?: intent.data?.pathSegments?.firstOrNull() ?: MediaApp.MAPS_PACKAGE
        val reload = app?.let { CarSession.isReload(this, it, savedInstanceState) } ?: (savedInstanceState != null)

        // Android Auto's rail sits beside the projected display; Maps renders into the rest.
        de.marcely.testauto.ui.CarScale.setContentView(this, R.layout.activity_projection)
        findViewById<FrameLayout>(R.id.projection_area).addView(root, 0, FrameLayout.LayoutParams(-1, -1))
        rail = CarRail(this, findViewById(R.id.root), mapsPackage, onMic = null, recentSlot = "nav")
        if (!reload) cover()
        ArtLoader.appIcon(this, mapsPackage, px(88)) { icon ->
            mapsIcon = icon
            icon?.let { splash?.setIcon(it) }
        }
        de.marcely.testauto.ui.LiveSettings(this) { changed ->
            if (changed.any { it in CarRail.Settings.CREATION_KEYS || it == CarRail.Settings.KEY_AA_MODE }) recreate()
            // A rail shown or hidden resizes the surface, which starts Maps again at that size.
            else {
                rail.onSettingsChanged()
                applyTheme()
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    rail.isLauncherShowing -> rail.hideLauncher()
                    // A pane's only screen: closing it leaves the pane black, and nothing opens
                    // it again. Back belongs to Maps there, as it does for a real car.
                    CarSession.onVirtualDisplay(this@CarProjectionActivity) -> {
                        val down = android.os.SystemClock.uptimeMillis()
                        fun back(action: Int, at: Long) = android.view.KeyEvent(
                            down, at, action, android.view.KeyEvent.KEYCODE_BACK, 0, 0,
                            android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                            android.view.KeyEvent.FLAG_FROM_SYSTEM or android.view.KeyEvent.FLAG_VIRTUAL_HARD_KEY,
                            android.view.InputDevice.SOURCE_KEYBOARD,
                        )
                        host?.sendKey(back(android.view.KeyEvent.ACTION_DOWN, down))
                        // A short press, as a real Back key is: Maps acts on the release.
                        surfaceView.postDelayed({
                            host?.sendKey(back(android.view.KeyEvent.ACTION_UP, android.os.SystemClock.uptimeMillis()))
                        }, 60)
                    }
                    else -> finish()
                }
            }
        })

        val component = CarProjection.projectionComponent(this, mapsPackage)
        if (component == null) {
            // Not a matter of the Android Auto setup.
            showWarning(getString(R.string.proj_no_maps), emptyList())
            return
        }
        // With the real Android Auto chosen, Maps takes its host services from that app, so it
        // has to be there. The spoof (:aahook) supplies them itself.
        if (needsRealAndroidAuto()) {
            showInstallPrompt()
            return
        }

        surfaceView.setOnTouchListener { _: View, event ->
            host?.sendMotion(event)
            true
        }
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (started) return
                if (startsOver && !CarSession.onVirtualDisplay(this@CarProjectionActivity)) cover()
                startsOver = false
                startProjection(component, surfaceView.width, surfaceView.height)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                // Rotation (portrait <-> landscape), split screen or rail toggling resizes the
                // surface, often in several steps.
                if (width <= 0 || height <= 0) return
                newWidth = width
                newHeight = height
                surfaceView.removeCallbacks(applySize)
                if (started && (width != hostWidth || height != hostHeight)) {
                    // One still waiting to reconnect takes the size that is current then.
                    surfaceView.postDelayed(applySize, RESIZE_SETTLE_MS)
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceView.removeCallbacks(reveal)
                surfaceView.removeCallbacks(applySize)
                startsOver = true
                dropHost()
                reconnects = 0
                started = false
            }
        })
        // Maps takes us only with the module in it, and a copy installed after the module was
        // activated isn't in its scope yet. Until it is, there is no surface to start it on.
        surfaceView.isVisible = false
        ModuleScope.ensureThen(this, mapsPackage) {
            if (!isDestroyed) surfaceView.isVisible = true
        }
    }

    private fun startProjection(component: ComponentName, width: Int, height: Int) {
        started = true
        hostWidth = width
        hostHeight = height
        // Maps' car screen takes a destination only as what it is started with.
        val destination = Navigation.take(mapsPackage)
        val start = if (destination == null) Intent()
            else Intent(Intent.ACTION_VIEW, Uri.parse(Navigation.forMaps(destination))).setComponent(component)
        errorPage.isVisible = false
        drawingSince = 0
        surfaceView.postDelayed(startTimeout, START_TIMEOUT_MS)
        host = ProjectionHost(this, component, this).also {
            it.start(surfaceView.holder.surface, width, height, resources.displayMetrics.densityDpi,
                CarRail.Settings.isNight(this), start)
        }
    }

    /** Ends the projection under way, along with whatever was waiting for it. */
    private fun dropHost() {
        surfaceView.removeCallbacks(startTimeout)
        reconnect?.let(surfaceView::removeCallbacks)
        reconnect = null
        if (host != null) MapsNavigation.shown(this, mapsPackage, false)
        host?.stop()
        host = null
    }

    /** Starts Maps again while it is on show, to hand it a destination. */
    private fun restartForDestination() {
        if (host == null) return
        val component = CarProjection.projectionComponent(this, mapsPackage) ?: return
        dropHost()
        startProjection(component, hostWidth, hostHeight)
    }

    // ---- voice commands from outside ([de.marcely.testauto.voice.CarScreen])

    override val shownApp: MediaApp? get() = if (::rail.isInitialized) app else null
    override val offersSwitcher: Boolean get() = CarRail.Settings.switcherHere(this)
    override fun switchTo(app: MediaApp) = rail.open(app)

    override fun takeVoiceDestination() {
        // Without a projection, the one starting later takes it.
        if (host != null && Navigation.isWaiting(mapsPackage)) restartForDestination()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        CarSession.takeIntent(this, intent)
        // Out of sight there is no projection: the one starting later takes the destination.
        if (host != null && Navigation.isWaiting(mapsPackage)) restartForDestination()
    }

    override fun onStart() {
        super.onStart()
        app?.let { CarSession.markShown(this, it) }
        rail.refresh()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // The rail moves to the bottom in portrait; the surface then resizes and surfaceChanged
        // restarts Maps at the new car-display size.
        rail.applyOrientation()
        hideSystemBars()
        applyTheme()
    }

    /** Gives Maps the colours of the theme setting, which may follow the phone's. */
    private fun applyTheme() {
        host?.setNight(CarRail.Settings.isNight(this))
    }

    override fun onResume() {
        super.onResume()
        if (awaitingAndroidAuto && AndroidAutoInstaller.isInstalled(this)) {
            awaitingAndroidAuto = false
            recreate()
        }
        applyTheme()
        host?.resume()
        // Only while on show: nothing else should be able to open the voice search.
        ContextCompat.registerReceiver(this, voiceRequests, IntentFilter(ACTION_MAPS_VOICE_SEARCH),
            ContextCompat.RECEIVER_EXPORTED)
        ContextCompat.registerReceiver(this, keyboardRequests, IntentFilter(ACTION_HOSTED_KEYBOARD),
            ContextCompat.RECEIVER_EXPORTED)
        ContextCompat.registerReceiver(this, buttonQuestions, IntentFilter(ACTION_MAPS_CAR_OPTIONS),
            ContextCompat.RECEIVER_EXPORTED)
        ContextCompat.registerReceiver(this, switcherRequests, IntentFilter(ACTION_MAPS_APP_SWITCHER),
            ContextCompat.RECEIVER_EXPORTED)
        listensForVoice = true
    }

    override fun onPause() {
        if (listensForVoice) {
            unregisterReceiver(voiceRequests)
            unregisterReceiver(keyboardRequests)
            unregisterReceiver(buttonQuestions)
            unregisterReceiver(switcherRequests)
            keyboard.hide()
        }
        listensForVoice = false
        host?.pause()
        super.onPause()
    }

    override fun onStop() {
        app?.let { CarSession.markShown(this, it) }
        super.onStop()
    }

    override fun onDestroy() {
        if (::surfaceView.isInitialized) {
            surfaceView.removeCallbacks(applySize)
            dropHost()
        }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // ---- ProjectionHost.Listener ----

    override fun onStarted() {
        surfaceView.removeCallbacks(startTimeout)
        MapsNavigation.shown(this, mapsPackage, true)
        drawingSince = SystemClock.uptimeMillis()
        // Maps needs a moment for its first frame.
        surfaceView.removeCallbacks(reveal)
        surfaceView.postDelayed(reveal, FIRST_FRAME_MS)
    }

    override fun onError(message: String) {
        // It is of no further use. Once stopped it reports nothing more: one failure, one warning.
        dropHost()
        showError(message)
    }

    /** Maps was updated, stopped or killed: connected anew after a moment, a few times over. */
    override fun onConnectionLost() {
        // One that drew for a good while makes this a new problem; one that dies at once doesn't.
        if (drawingSince != 0L && SystemClock.uptimeMillis() - drawingSince > STEADY_MS) reconnects = 0
        dropHost()
        if (reconnects >= RECONNECT_DELAYS_MS.size) {
            showError(getString(R.string.proj_lost))
            return
        }
        cover()
        mapsIcon?.let { splash?.setIcon(it) }
        val again = Runnable {
            reconnect = null
            val component = CarProjection.projectionComponent(this, mapsPackage)
            if (component == null) showError(getString(R.string.proj_lost))
            else if (surfaceView.holder.surface.isValid) startProjection(component, surfaceView.width, surfaceView.height)
        }
        reconnect = again
        surfaceView.postDelayed(again, RECONNECT_DELAYS_MS[reconnects++])
    }

    /** The real Android Auto is chosen, but isn't on this phone. */
    private fun needsRealAndroidAuto() =
        CarRail.Settings.aaMode(this) == CarRail.Settings.AaMode.REAL && !AndroidAutoInstaller.isInstalled(this)

    /** The real Android Auto is chosen but missing: install it, or give up on it. */
    private fun showInstallPrompt() {
        awaitingAndroidAuto = true
        val message = when {
            AndroidAutoInstaller.isHidden(this) -> R.string.problem_aa_hidden_maps
            AndroidAutoInstaller.isStubInstalled(this) -> R.string.problem_aa_stub_maps
            else -> R.string.problem_aa_missing_maps
        }
        showWarning(getString(message), listOf(
            getString(R.string.aa_install_store) to { AndroidAutoInstaller.openStore(this) },
            // The main screen offers the installer while the real Android Auto is chosen.
            getString(R.string.aa_install_apk) to {
                startActivity(Intent(this, de.marcely.testauto.MainActivity::class.java))
            },
            getString(R.string.aa_use_spoof) to {
                CarRail.Settings.setAaMode(this, CarRail.Settings.AaMode.SPOOF)
                recreate()
            },
        ))
    }

    private fun showError(message: String) {
        android.util.Log.w("CarProjectionActivity", "projection failed: $message")
        if (needsRealAndroidAuto()) {
            showInstallPrompt()
            return
        }
        // Maps takes us only with the module.
        val problem = SetupProblem.diagnose(this, getString(R.string.proj_maps_name), refused = true)
        val retry = getString(R.string.retry) to { recreate() }
        if (problem != null) {
            showWarning(problem.message, problem.fixes + retry)
        } else {
            showWarning(getString(R.string.proj_failed, message), listOf(retry,
                getString(R.string.proj_open_maps) to { openMaps(); finish() }))
        }
    }

    /** Looks like the warnings of the other car screens; the first action stands out. */
    private fun showWarning(message: String, actions: List<Pair<String, () -> Unit>>) {
        splash?.cancel()
        errorBox.removeAllViews()
        errorBox.addView(ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
            }
            ArtLoader.appIcon(this@CarProjectionActivity, mapsPackage, px(72)) { setImageDrawable(
                it?.let { bitmap -> BitmapDrawable(resources, bitmap) }) }
        }, LinearLayout.LayoutParams(px(72), px(72)))
        errorBox.addView(TextView(this).apply {
            text = message
            textSize = 20f
            gravity = Gravity.CENTER
            maxWidth = px(600)
            setTextColor(getColor(R.color.car_text))
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(20) })
        actions.forEachIndexed { i, (label, action) ->
            errorBox.addView(carPillButton(this, label, primary = i == 0) { action() },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(if (i == 0) 20 else 4) })
        }
        errorPage.isVisible = true
    }

    private fun cover() {
        splash?.cancel()
        splash = StartupSplash(findViewById(R.id.startup),
            MediaAccent.forApp(this, mapsPackage).strong)
        mapsIcon?.let { splash?.setIcon(it) }
    }

    private fun px(dp: Int) = (dp * resources.displayMetrics.density).toInt()

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun openMaps() {
        packageManager.getLaunchIntentForPackage(mapsPackage)?.let { startSafely(it) }
    }

    companion object {
        private const val FIRST_FRAME_MS = 1500L
        /** Generous: Maps may be starting from nothing, with the module reading its code. */
        private const val START_TIMEOUT_MS = 45_000L
        private const val RESIZE_SETTLE_MS = 300L
        private const val STEADY_MS = 30_000L
        private val RECONNECT_DELAYS_MS = longArrayOf(1_000, 3_000, 8_000)
        /** Matches MapsVoice in :aahook. */
        private const val ACTION_MAPS_VOICE_SEARCH = "de.marcely.testauto.action.MAPS_VOICE_SEARCH"
        /** Matches HostedKeyboard in :aahook. */
        private const val ACTION_HOSTED_KEYBOARD = "de.marcely.testauto.action.HOSTED_KEYBOARD"
        /** These match :aahook's `MapsCarButtons`. */
        private const val ACTION_MAPS_CAR_OPTIONS = "de.marcely.testauto.action.MAPS_CAR_OPTIONS"
        private const val ACTION_MAPS_APP_SWITCHER = "de.marcely.testauto.action.MAPS_APP_SWITCHER"
        private const val EXTRA_MAPS_PACKAGE = "package"
        private const val EXTRA_SWITCHER = "switcher"
        private const val EXTRA_REMOVE_BUTTON = "remove_"
        private const val EXTRA_BUTTON_ORDER = "button_order"
        private const val EXTRA_SHOW_KEYBOARD = "show"
    }
}
