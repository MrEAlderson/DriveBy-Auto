package de.marcely.testauto

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.Intent
import android.view.Display
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import de.marcely.testauto.virtualdisplay.LaunchTarget
import de.marcely.testauto.virtualdisplay.ShrinkingLayout
import de.marcely.testauto.virtualdisplay.VirtualDisplayView
import kotlin.math.roundToInt
import de.marcely.testauto.apps.AppIdentity
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.carapp.ModuleScope
import de.marcely.testauto.headunit.FytMedia
import de.marcely.testauto.session.CarSession
import de.marcely.testauto.setup.SetupGateActivity
import de.marcely.testauto.ui.ArtLoader
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.ui.CarScale
import de.marcely.testauto.ui.LiveSettings
import de.marcely.testauto.ui.SkeletonDrawable
import de.marcely.testauto.util.startSafely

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
    /** The app is [FytMedia]'s screen: scaled to fit, with the banner over its menu. */
    private var fytMedia = false
    /** Whether the screen is taken back should it be found gone; see [takeScreenBack]. */
    private var mayTakeBack = true
    private var takeBackOnResume = false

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
        fytMedia = FytMedia.shows(this, app.packageName)
        if (fytMedia && CarRail.Settings.patchEnabled(this, CarRail.Settings.Patch.FYT_ADAPTIVE_RATIO)) layBannerOverApp()
        if (fytMedia && app.packageName == FytMedia.BLUETOOTH_PACKAGE &&
            CarRail.Settings.patchEnabled(this, CarRail.Settings.Patch.FYT_BT_DEVICES)) offerBluetoothDevices()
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
            if (CarRail.Settings.KEY_OLED in changed || CarRail.Settings.PATCH_KEYS.any { it in changed }) recreate()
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
        // The banner stands for the app's own menu: no touch on it may get through to that,
        // and all of it opens the switcher.
        if (fytMedia) findViewById<View>(R.id.banner_bar).setOnClickListener { rail.showLauncher(mediaOnly = false) }
    }

    /**
     * The app gets the whole area, and the banner lies on its menu button: only as large as it
     * takes to cover that, so that what the app has beside it stays usable.
     */
    private fun layBannerOverApp() {
        val content = findViewById<View>(R.id.app_content)
        (content.layoutParams as ViewGroup.MarginLayoutParams).topMargin = 0
        val title = findViewById<TextView>(R.id.header_title)
        title.layoutParams = (title.layoutParams as LinearLayout.LayoutParams).apply {
            width = ViewGroup.LayoutParams.WRAP_CONTENT
            weight = 0f
        }
        // Its size follows from how far the display is scaled down.
        content.addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
            val scale = maxOf(1f, FytMedia.WIDTH / maxOf(1, right - left).toFloat())
            fun px(displayPixels: Int) = (displayPixels / scale).roundToInt()
            val banner = findViewById<View>(R.id.banner_bar)
            val params = banner.layoutParams as ViewGroup.MarginLayoutParams
            // It takes every touch the app's button would, from the edge down. What shows of
            // it is less, and centred on that button.
            val height = px(FytMedia.MENU_BOTTOM)
            val above = px(2 * FytMedia.MENU_Y - FytMedia.SHADE_BOTTOM)
            val below = px(FytMedia.MENU_BOTTOM - FytMedia.SHADE_BOTTOM)
            if (params.height == height) return@addOnLayoutChangeListener
            // Changing it inside this layout pass would not take effect until the next one.
            v.post {
                params.width = ViewGroup.LayoutParams.WRAP_CONTENT
                params.height = height
                banner.minimumWidth = px(FytMedia.BANNER_MIN_WIDTH)
                // No room past the name: what the app has beside its button starts close by.
                banner.setPaddingRelative(banner.paddingStart, above, 0, below)
                banner.layoutParams = params
                shadeAbove = above
                shadeBelow = below
                shadeBanner()
            }
        }
    }

    /** A button at the top right, level with the banner, for the head unit's Bluetooth popup. */
    private fun offerBluetoothDevices() {
        if (packageManager.resolveActivity(FytMedia.bluetoothDevices(), 0) == null) return
        val button = findViewById<View>(R.id.btn_bluetooth_devices)
        button.isVisible = true
        button.setOnClickListener {
            try {
                // On the car's whole screen: the popup is too wide for this pane.
                startActivity(FytMedia.bluetoothDevices().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle())
            } catch (e: RuntimeException) {
                // Gone, or not open to other apps.
                android.util.Log.w("AndroidAppActivity", "can't open the Bluetooth devices", e)
                Toast.makeText(this, R.string.shortcut_app_missing, Toast.LENGTH_SHORT).show()
            }
        }
        val bar = findViewById<View>(R.id.banner_bar)
        findViewById<View>(R.id.app_content).addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
            // Level with the app's menu button, as the banner is, and as far in as its icon.
            val scale = maxOf(1f, FytMedia.WIDTH / maxOf(1, right - left).toFloat())
            val params = button.layoutParams as ViewGroup.MarginLayoutParams
            val top = maxOf(0, (FytMedia.MENU_Y / scale).roundToInt() - params.height / 2)
            val end = bar.paddingStart
            if (params.topMargin == top && params.marginEnd == end) return@addOnLayoutChangeListener
            v.post {
                params.topMargin = top
                params.marginEnd = end
                button.layoutParams = params
            }
        }
    }

    /** How far inside the banner its shade begins, from the top and from the bottom. */
    private var shadeAbove = 0
    private var shadeBelow = 0
    /** The app shows: until then there is nothing for the banner to cover. */
    private var appDrawn = false

    /** Round-ended: on a screen of the app with another background, it looks meant to be there. */
    private fun shadeBanner() {
        val banner = findViewById<View>(R.id.banner_bar)
        val padding = intArrayOf(banner.paddingStart, banner.paddingTop, banner.paddingEnd, banner.paddingBottom)
        banner.background = if (!appDrawn) null else android.graphics.drawable.InsetDrawable(
            android.graphics.drawable.GradientDrawable().apply {
                setColor(FytMedia.BACKGROUND)
                cornerRadius = FytMedia.SHADE_BOTTOM.toFloat()
            }, 0, shadeAbove, 0, shadeBelow)
        // A drawable brings padding of its own.
        banner.setPaddingRelative(padding[0], padding[1], padding[2], padding[3])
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
        if (app.packageName != ModuleScope.FYT_PHONE || !FytMedia.present(this) ||
            !CarRail.Settings.patchEnabled(this, CarRail.Settings.Patch.FYT_PHONE_LAYOUT)) {
            show(launch)
            return
        }
        // The module fits the phone's layout to this pane, and has to be in it by the time it opens.
        val opening = ++openings
        loading.postDelayed(showLoading, SPINNER_DELAY_MS)
        ModuleScope.ensurePhoneThen(this) {
            if (opening == openings && !isFinishing && !isDestroyed) show(launch)
        }
    }

    /** Counts [openApp]s, for one that had to wait to know whether it is still the latest. */
    private var openings = 0

    private fun show(launch: Intent) {
        loading.removeCallbacks(showLoading)
        val view = VirtualDisplayView(this)
        applyDensity(view)
        // For an app that only passes on to another. FytMedia's screen is opened itself.
        view.followHandOff = !fytMedia
        view.onFailed = { noRoot ->
            if (display === view) {
                closeDisplay()
                showMessage(getString(if (noRoot) R.string.embed_needs_root else R.string.android_app_failed, app.label))
            }
        }
        view.onEmpty = {
            if (display === view) {
                closeDisplay()
                if (fytMedia && mayTakeBack) takeScreenBack()
                else showMessage(getString(R.string.android_app_closed, app.label))
            }
        }
        view.onFrame = {
            if (display === view) {
                loading.removeCallbacks(showLoading)
                loading.isVisible = false
                // Every frame comes through here: the shade is only made for the first.
                if (fytMedia && !appDrawn) {
                    appDrawn = true
                    shadeBanner()
                }
            }
        }
        display = view
        val adaptive = fytMedia && CarRail.Settings.patchEnabled(this, CarRail.Settings.Patch.FYT_ADAPTIVE_RATIO)
        displayHost.addView(if (adaptive) ShrinkingLayout(this, view, FytMedia.WIDTH) else view,
            FrameLayout.LayoutParams(-1, -1))
        // Only where it takes a while: otherwise it would just blink.
        loading.postDelayed(showLoading, SPINNER_DELAY_MS)
        // The media screen is opened itself, and then told what to show.
        val screen = if (fytMedia) FytMedia.screen(this) else null
        val choice = if (fytMedia) FytMedia.sourceChoice(app.packageName) else null
        // As a launcher would: an instance the app has running moves here, none is added.
        view.launch(LaunchTarget.Explicit(screen ?: launch, ownTask = false),
            next = choice?.let { LaunchTarget.Explicit(it, ownTask = false) })
    }

    /**
     * [FytMedia] has one screen for all its sources: another of them, opened since, took it
     * along. This one opens it again, which chooses its own source too. While it isn't in front
     * that waits, or the two would take it from each other. Only once each time it comes to the
     * front: a screen that won't stay gets the message.
     */
    private fun takeScreenBack() {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            takeBackOnResume = true
            return
        }
        mayTakeBack = false
        openApp()
    }

    override fun onResume() {
        super.onResume()
        mayTakeBack = true
        if (takeBackOnResume) {
            takeBackOnResume = false
            takeScreenBack()
        }
    }

    private fun applyDensity(view: VirtualDisplayView) {
        // The system holds FytMedia's screen at its own density: there is none to choose.
        if (fytMedia) return
        view.densityFor = CarRail.Settings.androidAppDensity(this, app.packageName)::dpi
    }

    private fun closeDisplay() {
        if (!::displayHost.isInitialized) return
        loading.removeCallbacks(showLoading)
        loading.isVisible = false
        val view = display ?: return
        display = null
        if (fytMedia) {
            appDrawn = false
            shadeBanner()
        }
        view.release()
        // The view, or what holds it.
        displayHost.removeAllViews()
    }

    private fun showMessage(text: String) {
        messageBox.isVisible = true
        findViewById<TextView>(R.id.message_text).text = text
        findViewById<Button>(R.id.message_action).apply {
            setText(R.string.retry)
            setOnClickListener { openApp() }
        }
        findViewById<Button>(R.id.message_action2).setOnClickListener {
            packageManager.getLaunchIntentForPackage(app.packageName)?.let { startSafely(it) }
        }
    }

    private companion object {
        const val SPINNER_DELAY_MS = 700L
    }
}
