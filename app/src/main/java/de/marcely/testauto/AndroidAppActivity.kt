package de.marcely.testauto

import android.app.ActivityManager
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import de.marcely.testauto.vdisplay.LaunchTarget
import de.marcely.testauto.vdisplay.VirtualDisplayView

/**
 * An ordinary Android app the user put into the app switcher, running on a virtual display below
 * the car's banner (the app's logo and name, which open the switcher). Needs root.
 *
 * The app keeps running while another car screen is in front, and closes with this one.
 */
class AndroidAppActivity : AppCompatActivity() {

    private lateinit var app: MediaApp
    private lateinit var rail: CarRail
    private var display: VirtualDisplayView? = null
    private lateinit var displayHost: FrameLayout
    private lateinit var loading: View
    private lateinit var messageBox: View
    private var shownIcon: android.graphics.Bitmap? = null

    private val showLoading = Runnable { loading.isVisible = true }

    override fun onCreate(savedInstanceState: Bundle?) {
        CarRail.Settings.applyTheme(this)
        super.onCreate(savedInstanceState)
        if (SetupGateActivity.blocks(this)) return
        val resolved = MediaApp.fromIntent(this, intent)
        if (resolved == null || !resolved.android) {
            Toast.makeText(this, R.string.shortcut_app_missing, Toast.LENGTH_LONG).show()
            finishAndRemoveTask()
            return
        }
        app = resolved
        CarScale.setContentView(this, R.layout.activity_android_app)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById<View>(R.id.root).parent as View) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            // The keyboard of the app on the display opens on this screen: stay above it.
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(i.left, i.top, i.right, maxOf(i.bottom, ime.bottom))
            insets
        }
        hideSystemBars()
        displayHost = findViewById(R.id.display_host)
        loading = findViewById(R.id.loading)
        messageBox = findViewById(R.id.message_box)
        rail = CarRail(this, findViewById(R.id.root), app.packageName, onMic = null, recentSlot = null,
            currentIsAndroidApp = true)
        bindBanner()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    rail.isLauncherShowing -> rail.hideLauncher()
                    display != null -> display?.pressBack()
                    else -> moveTaskToBack(true)
                }
            }
        })
        openApp()
        LiveSettings(this) { changed ->
            // The theme needs a new screen; the rest leaves the app inside running.
            if (CarRail.Settings.KEY_OLED in changed) recreate()
            else {
                rail.onSettingsChanged()
                bindSwitcher()
                if (CarRail.Settings.androidAppDensityKey(app.packageName) in changed) display?.let(::applyDensity)
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        // The app inside keeps running: only the banner changes with the switcher.
        CarSession.takeIntent(this, intent) { bindSwitcher() }
    }

    override fun onStart() {
        super.onStart()
        if (!::rail.isInitialized) return
        rail.refresh()
        bindIdentity()
    }

    override fun onDestroy() {
        closeDisplay()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // The display follows its view's new size by itself.
        if (::rail.isInitialized) rail.applyOrientation()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() = WindowInsetsControllerCompat(window, window.decorView).run {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
    }

    // ---------------------------------------------------------------- banner

    private fun bindBanner() {
        bindSwitcher()
        findViewById<ImageView>(R.id.app_icon).setImageDrawable(SkeletonDrawable())
        bindIdentity()
    }

    /** The banner's logo and name open the app switcher, while that is on. */
    private fun bindSwitcher() {
        val title = findViewById<TextView>(R.id.header_title)
        CarRail.bindAppButton(findViewById(R.id.btn_app), resources.getDimensionPixelSize(R.dimen.app_header_icon)) {
            rail.showLauncher(mediaOnly = false)
        }
        if (CarRail.Settings.switcherHere(this)) title.setOnClickListener { rail.showLauncher(mediaOnly = false) }
        else {
            title.setOnClickListener(null)
            title.isClickable = false
        }
    }

    /** The app's current name and icon. */
    @Suppress("DEPRECATION")
    private fun bindIdentity() {
        AppIdentity.label(this, app.packageName)?.let { app = app.copy(label = it) }
        findViewById<TextView>(R.id.header_title).text = app.label
        fun describeTask() = setTaskDescription(
            ActivityManager.TaskDescription(getString(R.string.shortcut_label, app.label), shownIcon))
        describeTask()
        ArtLoader.appIcon(this, app.packageName, (resources.displayMetrics.density * 48).toInt()) { icon ->
            if (icon == null || icon === shownIcon) return@appIcon
            shownIcon = icon
            findViewById<ImageView>(R.id.app_icon).setImageBitmap(icon)
            describeTask()
        }
    }

    // ---------------------------------------------------------------- the app

    private fun openApp() {
        closeDisplay()
        messageBox.isVisible = false
        val launch = packageManager.getLaunchIntentForPackage(app.packageName)
        if (launch == null) {
            showMessage(getString(R.string.shortcut_app_missing))
            return
        }
        val view = VirtualDisplayView(this)
        applyDensity(view)
        view.onFailed = { noRoot ->
            if (display === view) {
                closeDisplay()
                showMessage(getString(if (noRoot) R.string.embed_needs_root else R.string.android_app_failed, app.label))
            }
        }
        view.onEmpty = {
            if (display === view) {
                closeDisplay()
                showMessage(getString(R.string.android_app_closed, app.label))
            }
        }
        view.onFrame = {
            if (display === view) {
                loading.removeCallbacks(showLoading)
                loading.isVisible = false
            }
        }
        display = view
        displayHost.addView(view, FrameLayout.LayoutParams(-1, -1))
        // Only where it takes a while: otherwise it would just blink.
        loading.postDelayed(showLoading, SPINNER_DELAY_MS)
        // As a launcher would: an instance the app has running moves here, none is added.
        view.launch(LaunchTarget.Explicit(launch, ownTask = false))
    }

    private fun applyDensity(view: VirtualDisplayView) {
        view.densityFor = CarRail.Settings.androidAppDensity(this, app.packageName)::dpi
    }

    private fun closeDisplay() {
        if (!::displayHost.isInitialized) return
        loading.removeCallbacks(showLoading)
        loading.isVisible = false
        val view = display ?: return
        display = null
        view.release()
        displayHost.removeView(view)
    }

    private fun showMessage(text: String) {
        messageBox.isVisible = true
        findViewById<TextView>(R.id.message_text).text = text
        findViewById<Button>(R.id.message_action).apply {
            setText(R.string.retry)
            setOnClickListener { openApp() }
        }
        findViewById<Button>(R.id.message_action2).setOnClickListener {
            packageManager.getLaunchIntentForPackage(app.packageName)?.let { startActivity(it) }
        }
    }

    private companion object {
        const val SPINNER_DELAY_MS = 700L
    }
}
