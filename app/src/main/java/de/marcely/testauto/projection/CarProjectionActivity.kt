package de.marcely.testauto.projection

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.activity.OnBackPressedCallback
import de.marcely.testauto.AndroidAutoInstaller
import de.marcely.testauto.CarRail
import de.marcely.testauto.MediaApp
import de.marcely.testauto.R

/**
 * Hosts Google Maps' real Android Auto car screen inside this app. A [SurfaceView] provides the
 * render target; [ProjectionHost] binds Maps and asks it to draw there, and touches are forwarded
 * back. Requires the :aahook module to be active and scoped to Maps (it clears Maps' permission
 * wall); otherwise onSetup is refused and we offer Maps' own driving mode instead.
 */
class CarProjectionActivity : AppCompatActivity(), ProjectionHost.Listener {

    private lateinit var surfaceView: SurfaceView
    private lateinit var statusText: TextView
    private lateinit var errorBox: LinearLayout
    private lateinit var errorText: TextView
    private var host: ProjectionHost? = null
    private lateinit var rail: CarRail
    private var started = false
    private var hostWidth = 0
    private var hostHeight = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        de.marcely.testauto.CarRail.Settings.applyTheme(this)
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }

        surfaceView = SurfaceView(this)
        root.addView(surfaceView, FrameLayout.LayoutParams(-1, -1))

        statusText = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0x80000000.toInt())
            setPadding(24, 16, 24, 16)
            text = getString(R.string.proj_connecting)
        }
        root.addView(statusText, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))

        errorBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
            isVisible = false
        }
        errorText = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 18f
            gravity = Gravity.CENTER
        }
        errorBox.addView(errorText, LinearLayout.LayoutParams(-2, -2))
        errorBox.addView(Button(this).apply {
            text = getString(R.string.proj_open_driving)
            setOnClickListener { openDrivingMode(); finish() }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 32 })
        errorBox.addView(Button(this).apply {
            text = getString(R.string.proj_open_maps)
            setOnClickListener { openMaps(); finish() }
        }, LinearLayout.LayoutParams(-2, -2))
        root.addView(errorBox, FrameLayout.LayoutParams(-1, -1))

        // Android Auto's rail sits beside the projected display; Maps renders into the rest.
        setContentView(R.layout.activity_projection)
        findViewById<FrameLayout>(R.id.projection_area).addView(root, 0, FrameLayout.LayoutParams(-1, -1))
        rail = CarRail(this, findViewById(R.id.root), MediaApp.MAPS_PACKAGE, onMic = null)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (rail.isLauncherShowing) rail.hideLauncher() else finish()
            }
        })

        val component = CarProjection.mapsComponent(this)
        if (component == null) {
            showError(getString(R.string.proj_no_maps))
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
                startProjection(holder, surfaceView.width, surfaceView.height)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                // Rotation (portrait <-> landscape) or rail toggling resizes the surface. Maps' car
                // display has a fixed size per projection session, so start a new one at the new size.
                if (started && (width != hostWidth || height != hostHeight) && width > 0 && height > 0) {
                    host?.stop()
                    host = null
                    startProjection(holder, width, height)
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                host?.stop()
                host = null
                started = false
            }

            private fun startProjection(holder: SurfaceHolder, width: Int, height: Int) {
                started = true
                hostWidth = width
                hostHeight = height
                host = ProjectionHost(this@CarProjectionActivity, component, this@CarProjectionActivity)
                    .also { it.start(holder.surface, width, height, resources.displayMetrics.densityDpi) }
            }
        })
    }

    override fun onStart() {
        super.onStart()
        rail.refresh()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // The rail moves to the bottom in portrait; the surface then resizes and surfaceChanged
        // restarts Maps at the new car-display size.
        rail.applyOrientation()
        hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        host?.resume()
    }

    override fun onPause() {
        host?.pause()
        super.onPause()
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

    override fun onStatus(text: String) = runOnUiThread {
        statusText.text = text
        // Once drawing has started the surface shows Maps; fade our status overlay away.
        if (text.contains("started")) statusText.postDelayed({ statusText.isVisible = false }, 1500)
    }

    override fun onError(message: String) = runOnUiThread { showError(message) }

    private fun showInstallPrompt() {
        statusText.isVisible = false
        errorBox.removeAllViews()
        errorBox.addView(TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt()); textSize = 22f; gravity = Gravity.CENTER
            text = getString(R.string.aa_install_title)
        })
        errorBox.addView(TextView(this).apply {
            setTextColor(getColor(R.color.car_text2)); textSize = 17f; gravity = Gravity.CENTER
            text = getString(R.string.aa_install_body) + "\n\n" + getString(R.string.aa_mode_spoof_hint)
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 16 })
        errorBox.addView(Button(this).apply {
            text = getString(R.string.aa_install_store)
            setOnClickListener {
                CarRail.Settings.setAaMode(this@CarProjectionActivity, CarRail.Settings.AaMode.REAL)
                AndroidAutoInstaller.openStore(this@CarProjectionActivity)
            }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 32 })
        errorBox.addView(Button(this).apply {
            text = getString(R.string.aa_install_apk)
            setOnClickListener {
                // The main screen offers the installer while the real Android Auto is chosen.
                CarRail.Settings.setAaMode(this@CarProjectionActivity, CarRail.Settings.AaMode.REAL)
                startActivity(Intent(this@CarProjectionActivity, de.marcely.testauto.MainActivity::class.java))
            }
        }, LinearLayout.LayoutParams(-2, -2))
        errorBox.addView(Button(this).apply {
            text = getString(R.string.proj_open_driving)
            setOnClickListener { openDrivingMode(); finish() }
        }, LinearLayout.LayoutParams(-2, -2))
        errorBox.addView(Button(this).apply {
            text = getString(R.string.aa_try_anyway)
            setOnClickListener { finish(); startActivity(Intent(intent).putExtra(EXTRA_SKIP_AA_CHECK, true)) }
        }, LinearLayout.LayoutParams(-2, -2))
        errorBox.isVisible = true
    }

    private fun showError(message: String) {
        statusText.isVisible = false
        errorText.text = getString(R.string.proj_failed, message)
        errorBox.isVisible = true
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun openDrivingMode() = startActivity(
        Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:/?free_nav=1"))
            .setPackage("com.google.android.apps.maps")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

    private fun openMaps() =
        packageManager.getLaunchIntentForPackage("com.google.android.apps.maps")?.let { startActivity(it) }

    companion object {
        private const val EXTRA_SKIP_AA_CHECK = "skip_aa_check"
    }
}
