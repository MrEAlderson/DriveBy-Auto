package de.marcely.testauto

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * Stands in for a car screen while [SystemCheck] doesn't pass: says what is missing, and opens
 * the car screen once it is there.
 */
class SetupGateActivity : AppCompatActivity() {
    private lateinit var box: LinearLayout
    private var generation = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        CarRail.Settings.applyTheme(this)
        super.onCreate(savedInstanceState)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(px(32), px(32), px(32), px(32))
        }
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            fitsSystemWindows = true
            addView(box, -1, -2)
        })
    }

    /** Also on the way back from the root manager or Vector, where it may have been fixed. */
    override fun onResume() {
        super.onResume()
        checkAgain()
    }

    private fun checkAgain() {
        box.removeAllViews()
        box.addView(ProgressBar(this))
        add(text(getString(R.string.gate_checking), 18f))
        val mine = ++generation
        SystemCheck.check(this) { state ->
            if (mine != generation || isFinishing || isDestroyed) return@check
            if (state == SystemCheck.State.OK) open() else show(state)
        }
    }

    private fun show(state: SystemCheck.State) {
        box.removeAllViews()
        box.addView(text(getString(state.title), 24f))
        add(text(getString(state.body), 18f))
        val fix = SystemCheck.fix(this, state)
        if (fix != null) add(carPillButton(this, getString(fix.first), primary = true) { fix.second() })
        add(carPillButton(this, getString(R.string.gate_check_again), primary = fix == null) { checkAgain() })
    }

    private fun open() {
        @Suppress("DEPRECATION")
        val target = intent.getParcelableExtra<Intent>(EXTRA_TARGET)
        // Only ever one of our own screens.
        if (target?.component?.packageName == packageName) {
            startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }

    private fun add(view: android.view.View) =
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
         */
        fun blocks(screen: Activity): Boolean {
            if (SystemCheck.last == SystemCheck.State.OK) return false
            screen.startActivity(Intent(screen, SetupGateActivity::class.java)
                .putExtra(EXTRA_TARGET, Intent(screen.intent)))
            screen.finish()
            return true
        }
    }
}
