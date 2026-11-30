package de.marcely.testauto.projection

import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Bundle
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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.activity.OnBackPressedCallback
import de.marcely.testauto.AndroidAutoInstaller
import de.marcely.testauto.ArtLoader
import de.marcely.testauto.carPillButton
import de.marcely.testauto.CarRail
import de.marcely.testauto.CarSession
import de.marcely.testauto.MediaAccent
import de.marcely.testauto.MediaApp
import de.marcely.testauto.Navigation
import de.marcely.testauto.R
import de.marcely.testauto.SetupProblem
import de.marcely.testauto.StartupSplash

/**
 * Hosts Google Maps' real Android Auto car screen inside this app. A [SurfaceView] provides the
 * render target; [ProjectionHost] binds Maps and asks it to draw there, and touches are forwarded
 * back. Requires the :aahook module to be active and scoped to Maps (it clears Maps' permission
 * wall); otherwise onSetup is refused and we explain what is missing.
 */
class CarProjectionActivity : AppCompatActivity(), ProjectionHost.Listener {

    private lateinit var surfaceView: SurfaceView
    private lateinit var errorBox: LinearLayout
    private lateinit var errorPage: ScrollView
    private var awaitingAndroidAuto = false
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
    /** What this screen shows, for telling a reload from a fresh opening. */
    private var app: MediaApp? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        de.marcely.testauto.CarRail.Settings.applyTheme(this)
        super.onCreate(savedInstanceState)
        if (de.marcely.testauto.SetupGateActivity.blocks(this)) return
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }

        surfaceView = SurfaceView(this)
        root.addView(surfaceView, FrameLayout.LayoutParams(-1, -1))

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
        val reload = app?.let { CarSession.isReload(this, it, savedInstanceState) } ?: (savedInstanceState != null)

        // Android Auto's rail sits beside the projected display; Maps renders into the rest.
        de.marcely.testauto.CarScale.setContentView(this, R.layout.activity_projection)
        findViewById<FrameLayout>(R.id.projection_area).addView(root, 0, FrameLayout.LayoutParams(-1, -1))
        rail = CarRail(this, findViewById(R.id.root), MediaApp.MAPS_PACKAGE, onMic = null)
        if (!reload) cover()
        ArtLoader.appIcon(this, MediaApp.MAPS_PACKAGE, px(88)) { icon ->
            mapsIcon = icon
            icon?.let { splash?.setIcon(it) }
        }
        de.marcely.testauto.LiveSettings(this) { changed ->
            if (changed.any { it in CarRail.Settings.CREATION_KEYS || it == CarRail.Settings.KEY_AA_MODE }) recreate()
            // A rail shown or hidden resizes the surface, which starts Maps again at that size.
            else {
                rail.onSettingsChanged()
                applyTheme()
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (rail.isLauncherShowing) rail.hideLauncher() else finish()
            }
        })

        val component = CarProjection.mapsComponent(this)
        if (component == null) {
            // Not a matter of the Android Auto setup.
            showWarning(getString(R.string.proj_no_maps), emptyList())
            return
        }
        // Maps' car screen depends on Android Auto's own host services; without the app it stays
        // black. Offer to install it first (the only app here that needs it).
        if (!AndroidAutoInstaller.isInstalled(this) && !intent.getBooleanExtra(EXTRA_SKIP_AA_CHECK, false)) {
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
                // Rotation (portrait <-> landscape) or rail toggling resizes the surface. Maps' car
                // display has a fixed size per projection session, so start a new one at the new size.
                if (started && (width != hostWidth || height != hostHeight) && width > 0 && height > 0) {
                    host?.stop()
                    host = null
                    startProjection(component, width, height)
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceView.removeCallbacks(reveal)
                startsOver = true
                host?.stop()
                host = null
                started = false
            }
        })
    }

    private fun startProjection(component: ComponentName, width: Int, height: Int) {
        started = true
        hostWidth = width
        hostHeight = height
        // Maps' car screen takes a destination only as what it is started with.
        val destination = Navigation.take(MediaApp.MAPS_PACKAGE)
        val start = if (destination == null) Intent()
            else Intent(Intent.ACTION_VIEW, Uri.parse(Navigation.forMaps(destination))).setComponent(component)
        host = ProjectionHost(this, component, this).also {
            it.start(surfaceView.holder.surface, width, height, resources.displayMetrics.densityDpi,
                CarRail.Settings.isNight(this), start)
        }
    }

    /** Starts Maps again while it is on show, to hand it a destination. */
    private fun restartForDestination() {
        val running = host ?: return
        val component = CarProjection.mapsComponent(this) ?: return
        running.stop()
        host = null
        startProjection(component, hostWidth, hostHeight)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        CarSession.takeIntent(this, intent)
        // Out of sight there is no projection: the one starting later takes the destination.
        if (host != null && Navigation.isWaiting(MediaApp.MAPS_PACKAGE)) restartForDestination()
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
    }

    override fun onPause() {
        host?.pause()
        super.onPause()
    }

    override fun onStop() {
        app?.let { CarSession.markShown(this, it) }
        super.onStop()
    }

    override fun onDestroy() {
        host?.stop()
        host = null
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // ---- ProjectionHost.Listener ----

    override fun onStarted() = runOnUiThread {
        // Maps needs a moment for its first frame.
        surfaceView.removeCallbacks(reveal)
        surfaceView.postDelayed(reveal, FIRST_FRAME_MS)
    }

    override fun onError(message: String) = runOnUiThread { showError(message) }

    /** Maps without Android Auto: why that matters depends on which one was chosen. */
    private fun showInstallPrompt() {
        awaitingAndroidAuto = true
        val spoof = CarRail.Settings.aaMode(this) == CarRail.Settings.AaMode.SPOOF
        val message = when {
            spoof -> R.string.problem_maps_spoof
            AndroidAutoInstaller.isStubInstalled(this) -> R.string.problem_aa_stub_maps
            else -> R.string.problem_aa_missing_maps
        }
        // Both ways of getting it mean using the real one from now on.
        val useReal = { CarRail.Settings.setAaMode(this, CarRail.Settings.AaMode.REAL) }
        showWarning(getString(message), listOfNotNull(
            getString(R.string.aa_install_store) to {
                useReal()
                AndroidAutoInstaller.openStore(this)
            },
            getString(R.string.aa_install_apk) to {
                // The main screen offers the installer while the real Android Auto is chosen.
                useReal()
                startActivity(Intent(this, de.marcely.testauto.MainActivity::class.java))
            },
            // With the real one chosen, going on without it makes no sense.
            if (!spoof) null else getString(R.string.aa_try_anyway) to {
                finish()
                startActivity(Intent(intent).putExtra(EXTRA_SKIP_AA_CHECK, true))
            },
        ))
    }

    private fun showError(message: String) {
        android.util.Log.w("CarProjectionActivity", "projection failed: $message")
        // Not a setup problem of the general kind: Maps has no use for the spoof in its place.
        if (!AndroidAutoInstaller.isInstalled(this)) {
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
            ArtLoader.appIcon(this@CarProjectionActivity, MediaApp.MAPS_PACKAGE, px(72)) { setImageDrawable(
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
            MediaAccent.forApp(this, MediaApp.MAPS_PACKAGE).strong)
        mapsIcon?.let { splash?.setIcon(it) }
    }

    private fun px(dp: Int) = (dp * resources.displayMetrics.density).toInt()

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun openMaps() =
        packageManager.getLaunchIntentForPackage("com.google.android.apps.maps")?.let { startActivity(it) }

    companion object {
        private const val EXTRA_SKIP_AA_CHECK = "skip_aa_check"
        private const val FIRST_FRAME_MS = 1500L
    }
}
