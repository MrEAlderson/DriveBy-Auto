package de.marcely.testauto.setup

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import de.marcely.testauto.CarMediaApp
import de.marcely.testauto.R
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.media.MediaAccent
import de.marcely.testauto.ui.ArtLoader
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.ui.CarScale
import de.marcely.testauto.ui.StartupSplash
import de.marcely.testauto.ui.carPillButton

/**
 * Stands in for a car screen while [SystemCheck] doesn't pass: says what is missing, and opens
 * the car screen once it is there.
 */
class SetupGateActivity : AppCompatActivity() {
    private lateinit var box: LinearLayout
    private lateinit var splashView: View
    private var splash: StartupSplash? = null
    /** The app whose screen this stands in for, if it can still be told. */
    private var app: MediaApp? = null
    private var icon: Bitmap? = null
    private var generation = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        CarRail.Settings.applyTheme(this)
        super.onCreate(savedInstanceState)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(px(32), px(32), px(32), px(32))
        }
        // Scaled like the car screen, so its splash screen carries on from this one in place.
        val content = CarScale.setContentView(this, R.layout.view_startup)
        splashView = content.getChildAt(0)
        content.removeView(splashView)
        val frame = FrameLayout(this)
        frame.addView(ScrollView(this).apply {
            isFillViewport = true
            fitsSystemWindows = true
            addView(box, -1, -2)
        }, -1, -1)
        frame.addView(splashView, -1, -1)
        content.addView(frame, -1, -1)
        app = MediaApp.fromIntent(this, target())
        app?.let {
            ArtLoader.appIcon(this, it.packageName, px(88)) { loaded ->
                if (loaded == null) return@appIcon
                icon = loaded
                splash?.setIcon(loaded)
            }
        }
    }

    /** Also on the way back from the root manager or Vector, where it may have been fixed. */
    override fun onResume() {
        super.onResume()
        checkAgain()
    }

    private fun checkAgain() {
        box.removeAllViews()
        splash?.cancel()
        val accent = app?.let { MediaAccent.forApp(this, it.packageName).strong } ?: getColor(R.color.car_accent)
        // The check may take longer than a splash screen otherwise waits.
        splash = StartupSplash(splashView, accent, patient = true).also { shown -> icon?.let(shown::setIcon) }
        val mine = ++generation
        SystemCheck.check(this) { state ->
            if (mine != generation || isFinishing || isDestroyed) return@check
            if (state == SystemCheck.State.OK) open() else show(state)
        }
    }

    private fun show(state: SystemCheck.State) {
        splash?.cancel()
        splash = null
        box.addView(text(getString(state.title), 24f))
        add(text(getString(state.body), 18f))
        val fix = SystemCheck.fix(this, state)
        if (fix != null) add(carPillButton(this, getString(fix.first), primary = true) { fix.second() })
        add(carPillButton(this, getString(R.string.gate_check_again), primary = fix == null) { checkAgain() })
    }

    private fun open() {
        val target = target()
        // Only ever one of our own screens.
        if (target?.component?.packageName == packageName) {
            StartupSplash.handOver()
            startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
        finish()
    }

    @Suppress("DEPRECATION")
    private fun target(): Intent? = intent.getParcelableExtra(EXTRA_TARGET)

    private fun add(view: View) =
        box.addView(view, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(16) })

    private fun text(value: String, size: Float) = TextView(this).apply {
        text = value
        textSize = size
        gravity = Gravity.CENTER
        maxWidth = px(600)
        setTextColor(getColor(R.color.car_text))
    }

    private fun px(dp: Int) = (dp * resources.displayMetrics.density).toInt()

    companion object {
        private const val EXTRA_TARGET = "de.marcely.testauto.TARGET"

        /**
         * For `onCreate` of a car screen. True if it must not open: it is closed, with the
         * warning in its place until the setup passes.
         *
         * Where the module is loaded into this app, the screen opens without waiting for the
         * first check, which takes a root shell: only the module itself says so, so what is left
         * to find out is seldom wrong. Should it be, the screen is built again, behind the warning.
         */
        fun blocks(screen: Activity): Boolean {
            if (SystemCheck.last == SystemCheck.State.OK) return false
            if (SystemCheck.last == null && SpoofBridge.moduleLoaded()) {
                SystemCheck.check(screen) { state ->
                    // One out of sight is seen to when it is back (CarMediaApp.closeCarScreens).
                    val shown = (screen as? LifecycleOwner)?.lifecycle?.currentState
                        ?.isAtLeast(Lifecycle.State.RESUMED) == true
                    if (state != SystemCheck.State.OK && shown) screen.recreate()
                }
                return false
            }
            screen.startActivity(Intent(screen, SetupGateActivity::class.java)
                .putExtra(EXTRA_TARGET, Intent(screen.intent)))
            screen.finish()
            return true
        }
    }
}
