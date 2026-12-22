package de.marcely.testauto.assistant

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.SystemClock
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.provider.Settings
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import de.marcely.testauto.util.RootShell
import de.marcely.testauto.util.backgroundThread
import de.marcely.testauto.util.receiveSafely
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import de.marcely.testauto.R
import de.marcely.testauto.apps.AppIdentity
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.carapp.LentCarApps
import de.marcely.testauto.carapp.ModuleScope
import de.marcely.testauto.projection.ProjectionHost
import kotlin.math.min

/**
 * The Android Auto style assistant screen. It runs the session with the Google app
 * ([GoogleAssistantLink]) and, like a car, hosts the voice plate the Google app draws: a car
 * screen of its own (`VoicePlateCarService`), transparent around the plate and its scrim.
 */
class AssistantActivity : AppCompatActivity(), GoogleAssistantLink.Listener, AssistantEvents.Listener,
    ProjectionHost.Listener, SurfaceHolder.Callback {
    private var link: GoogleAssistantLink? = null
    private lateinit var surface: SurfaceView
    private var host: ProjectionHost? = null
    private var width = 0
    private var height = 0
    /** What the Google app asked the car to start the plate with; null until it has. */
    private var plate: Intent? = null
    /** Whose the microphone is ([AssistantMicProvider.begin]). */
    private val session = Any()
    /** A session was asked for and the assistant has not ended it. */
    private var running = false
    override val inSession: Boolean get() = running
    /** When this screen came up: car screens seen since then count as on show. */
    private var startedAt = 0L
    /** A further car screen of the assistant, drawn over the car screens ([AssistantPane]). */
    private var pane: AssistantPane? = null
    private lateinit var screen: FrameLayout

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) begin() else finish()
    }

    /** Asked before the session starts; without it the dialer opens instead. */
    private val callPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { connect() }

    /** The module passes on the Google app's "start your car screen". */
    private val plateRequest = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = receiveSafely {
            // Only from the Google app: it alone learns the token ([AssistantMicProvider]). Below
            // Android 14 the sender can't be checked otherwise.
            if (intent.getStringExtra(EXTRA_TOKEN) != AssistantMicProvider.TOKEN) return
            // A screen still closing while the next one is up: that one is meant.
            if (AssistantEvents.listener !== this@AssistantActivity) return
            if (Build.VERSION.SDK_INT >= 34 && sentFromPackage != plateComponent().packageName) return
            @Suppress("DEPRECATION")
            val start: Intent = intent.getParcelableExtra(EXTRA_INTENT) ?: return
            if (intent.action == ACTION_CAR_INTENT) return carryOut(start)
            if (intent.action == LentCarApps.ACTION) return showCarApp(start, intent.extras ?: return)
            Log.i(TAG, "the assistant asks for its voice plate")
            // Only ever this one of the Google app's services, whoever sent the request.
            plate = start.setComponent(plateComponent())
            showPlate()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        watchNavigationBar()
        startedAt = SystemClock.elapsedRealtime()
        surface = SurfaceView(this)
        surface.setZOrderOnTop(true)
        surface.holder.setFormat(PixelFormat.TRANSLUCENT)
        surface.holder.addCallback(this)
        surface.setOnTouchListener { _, event ->
            host?.sendMotion(event)
            if (event.actionMasked == MotionEvent.ACTION_UP && host == null) finish()
            true
        }
        // Along the bottom: the Google app's plate, which draws its own animation.
        val plateRow = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        plateRow.addView(surface, -1, -1)
        screen = object : FrameLayout(this) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                // The plate is drawn for a car's wide display: give it a strip of that shape.
                val width = MeasureSpec.getSize(widthSpec)
                val height = min(width * PLATE_HEIGHT_DP / PLATE_WIDTH_DP, MeasureSpec.getSize(heightSpec))
                plateRow.layoutParams.height = height
                super.onMeasure(widthSpec, heightSpec)
            }
        }
        // The scrim; a touch beside the plate closes the assistant, as in the car.
        screen.setBackgroundColor(SCRIM)
        screen.setOnClickListener { finish() }
        screen.addView(plateRow, FrameLayout.LayoutParams(-1, 0, Gravity.BOTTOM))
        screen.alpha = 0f
        attachScreen()
        screen.animate().alpha(1f).setDuration(FADE_IN_MS)
        ContextCompat.registerReceiver(this, plateRequest,
            IntentFilter(ACTION_PLATE).apply { addAction(ACTION_CAR_INTENT); addAction(LentCarApps.ACTION) }, ContextCompat.RECEIVER_EXPORTED)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    /** Whether the navigation bar is to be kept hidden; decided once, by how it was when we came up. */
    private var keepNavigationBarHidden = false

    /**
     * The system's navigation bar is left as it was: where it was hidden it stays hidden (this
     * window taking the focus would bring it up), where it was seen it stays seen. Asked for
     * before this window is there, it comes with that wish, and the bar doesn't show in between.
     */
    private fun watchNavigationBar() {
        if (Build.VERSION.SDK_INT >= 30) {
            keepNavigationBarHidden = !windowManager.currentWindowMetrics.windowInsets
                .isVisible(android.view.WindowInsets.Type.navigationBars())
            Log.i(TAG, "navigation bar was ${if (keepNavigationBarHidden) "hidden" else "seen"}")
            if (keepNavigationBarHidden) hideNavigationBar()
            return
        }
        // Older Android only tells with the first insets this window gets.
        var decided = false
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { view, insets ->
            if (!decided) {
                decided = true
                keepNavigationBarHidden = !insets.isVisible(WindowInsetsCompat.Type.navigationBars())
                Log.i(TAG, "navigation bar was ${if (keepNavigationBarHidden) "hidden" else "seen"}")
                if (keepNavigationBarHidden) hideNavigationBar()
            }
            androidx.core.view.ViewCompat.onApplyWindowInsets(view, insets)
        }
    }

    private fun hideNavigationBar() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.navigationBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && keepNavigationBarHidden) hideNavigationBar()
    }

    /** The screen is a window of its own, above the overlays of other apps ([attachScreen]). */
    private var overlay = false

    /**
     * Where the screen is shown. With the permission to draw over other apps it is an overlay
     * window added now, so above those that were there before; otherwise it is the content of
     * this (transparent) activity, which lies below every overlay.
     */
    private fun attachScreen() {
        if (isFinishing || isDestroyed) return
        if (!Settings.canDrawOverlays(this)) {
            if (screen.parent == null) setContentView(screen)
            return
        }
        if (overlay) return
        (screen.parent as? ViewGroup)?.removeView(screen)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Not focusable: the activity keeps the focus, and with it the back key.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT)
        try {
            applicationContext.getSystemService(WindowManager::class.java).addView(screen, params)
            overlay = true
        } catch (e: Exception) {
            Log.w(TAG, "no overlay window", e)
            if (screen.parent == null) setContentView(screen)
        }
    }

    private fun detachOverlay() {
        if (!overlay) return
        overlay = false
        runCatching { applicationContext.getSystemService(WindowManager::class.java).removeViewImmediate(screen) }
    }

    override fun finish() {
        detachOverlay()
        super.finish()
    }

    private fun begin() {
        AssistantMicProvider.begin(session)
        AssistantEvents.listener = this
        val app = applicationContext
        Thread({
            val missing = try {
                GoogleApps.prepare(app, GoogleApps.chosen(app))
            } catch (e: Exception) {
                Log.w(TAG, "can't prepare the Google app", e)
                emptyList()
            }
            // Over the other overlays needs the permission for that; with root it is given here.
            if (!Settings.canDrawOverlays(app)) {
                try { RootShell.run("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow", 8) } catch (_: Exception) {}
            }
            val ask = GoogleApps.askToCall(app)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                attachScreen()
                if (missing.isNotEmpty()) {
                    // What the Google app can't do without them shows up as "something went wrong".
                    Toast.makeText(this, getString(R.string.assistant_missing_permissions, missing.joinToString(", ")),
                        Toast.LENGTH_LONG).show()
                }
                if (ask) callPermission.launch(Manifest.permission.CALL_PHONE) else connect()
            }
        }, "assistant-start").start()
    }

    private fun connect() {
        val app = applicationContext
        // Looked up by [begin] already, off the main thread.
        val googleApp = GoogleApps.chosen(app)
        // Where the module stands in for Android Auto, the Google app must be in its scope.
        ModuleScope.ensureThen(app, googleApp) {
            if (isFinishing || isDestroyed) return@ensureThen
            val link = GoogleAssistantLink.of(app)
            this.link = link
            link.connect(this)
        }
    }

    /** The voice plate of the Google app talked to. */
    private fun plateComponent() = ComponentName(link?.googleApp ?: GoogleApps.STOCK, PLATE_CLASS)

    private fun showPlate() {
        val start = plate ?: return
        if (host != null || width <= 0 || height <= 0) return
        host = ProjectionHost(this, plateComponent(), this).also {
            it.start(surface.holder.surface, width, height, width * 160 / PLATE_WIDTH_DP,
                CarRail.Settings.isNight(this), start)
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {}

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        this.width = width
        this.height = height
        showPlate()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        width = 0
        height = 0
        host?.stop()
        host = null
    }

    override fun onConnected() {
        running = true
        val microphone = AssistantMicProvider.URI.toString()
        link?.startSession(microphone)
        // The plate is asked for right after the start, if the assistant took it.
        window.decorView.postDelayed({
            if (running && plate == null && !isFinishing && !isDestroyed) link?.retryIfHurried(microphone)
        }, PLATE_WAIT_MS)
    }

    override fun onFailure(what: String, error: Throwable) {
        Log.w(TAG, "$what failed", error)
        finish()
    }

    override fun onStarted() {
        Log.i(TAG, "voice plate drawing")
    }

    override fun onError(message: String) {
        Log.w(TAG, "voice plate: $message")
    }

    override fun onConnectionLost() {
        finish()
    }

    override fun onResult(intent: Intent?) {
        if (intent != null) runOnUiThread { carryOut(intent) }
    }

    /**
     * Another car screen of the assistant (Gemini's dashboard, which asks to connect an app),
     * bound by the Google app itself for us: shown like any car app.
     */
    private fun showCarApp(start: Intent, extras: Bundle) {
        val component = start.component?.takeIf { it.packageName == plateComponent().packageName } ?: return
        val binder = extras.getBinder(LentCarApps.EXTRA_APP) ?: return
        val release = extras.getBinder(LentCarApps.EXTRA_RELEASE) ?: return
        Log.i(TAG, "the assistant shows ${component.shortClassName}")
        LentCarApps.put(component, LentCarApps.Lent(binder, Intent(start), release))
        val app = MediaApp(component.packageName, component.className,
            AppIdentity.label(this, component.packageName) ?: "Gemini", carAppCategory = LentCarApps.CATEGORY)
        pane?.close()
        pane = AssistantPane(this, screen, app) { pane = null }.also { it.start() }
    }

    /** What the assistant has a car screen start ([CarIntents]). Main thread. */
    private fun carryOut(intent: Intent) {
        // Nothing of ours: the request reaches us without a sender we could check on every Android.
        val target = intent.component?.packageName ?: intent.`package`
        if (target == packageName) return
        // Status for Android Auto's own screen ("Maps connecting...") is nothing to start.
        if (intent.action == STATUS_FOR_ANDROID_AUTO) return
        Log.i(TAG, "the assistant carries out $intent")
        val app = applicationContext
        val since = startedAt
        backgroundThread("assistant-result") { CarIntents.carryOut(app, intent, since) }
    }

    override fun onEnded() {
        runOnUiThread {
            // Not ours yet: the end of the session before, which this one took over from.
            if (!running) return@runOnUiThread
            running = false
            finish()
        }
    }

    override fun onHeard() {}

    override fun onStop() {
        super.onStop()
        // Out of sight, the session is over: the assistant is called anew next time.
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        detachOverlay()
        unregisterReceiver(plateRequest)
        pane?.close()
        pane = null
        if (AssistantEvents.listener === this) AssistantEvents.listener = null
        host?.stop()
        host = null
        AssistantMicProvider.end(session)
        link?.release(this)
        super.onDestroy()
    }

    private companion object {
        const val TAG = "AssistantActivity"
        /** The size of the car display the plate is given, in its own dp. */
        const val PLATE_WIDTH_DP = 800
        const val PLATE_HEIGHT_DP = 130
        const val SCRIM = 0x99000000.toInt()
        const val FADE_IN_MS = 150L
        const val PLATE_WAIT_MS = 1_500L
        /** As in :aahook's AssistantPlate. */
        const val ACTION_PLATE = "de.marcely.testauto.assistant.PLATE"
        const val STATUS_FOR_ANDROID_AUTO = "com.google.android.voicesearch.UPDATE_TOOL_STATUS_GEARHEAD"
        const val ACTION_CAR_INTENT = "de.marcely.testauto.assistant.CAR_INTENT"
        const val EXTRA_INTENT = "intent"
        const val EXTRA_TOKEN = "token"
        const val PLATE_CLASS = "com.google.android.libraries.assistant.auto.jumpboost.caractivity.VoicePlateCarService"
    }
}
