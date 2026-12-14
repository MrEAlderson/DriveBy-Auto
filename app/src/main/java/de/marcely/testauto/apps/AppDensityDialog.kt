package de.marcely.testauto.apps

import android.widget.EditText
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import kotlin.math.roundToInt
import de.marcely.testauto.R

private const val DENSITY_STEP = 0.05f

/** One app's dpi: a multiple of the car screen's, or a fixed value. */
fun AppCompatActivity.chooseDensity(app: MediaApp, current: AppDensity, onChosen: (AppDensity) -> Unit) {
    val view = layoutInflater.inflate(R.layout.dialog_app_dpi, null)
    val modes = view.findViewById<RadioGroup>(R.id.dpi_modes)
    val multiplierBox = view.findViewById<View>(R.id.dpi_multiplier_box)
    val slider = view.findViewById<SeekBar>(R.id.dpi_multiplier)
    val sliderValue = view.findViewById<TextView>(R.id.dpi_multiplier_value)
    val input = view.findViewById<EditText>(R.id.dpi_fixed)

    fun factor() = AppDensity.MIN_FACTOR + slider.progress * DENSITY_STEP
    slider.max = ((AppDensity.MAX_FACTOR - AppDensity.MIN_FACTOR) / DENSITY_STEP).roundToInt()
    slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
            sliderValue.text = AppDensity.multiplierLabel(factor())
        }
        override fun onStartTrackingTouch(bar: SeekBar) {}
        override fun onStopTrackingTouch(bar: SeekBar) {}
    })
    val startFactor = (current as? AppDensity.Multiplier)?.factor ?: 1f
    slider.progress = ((startFactor - AppDensity.MIN_FACTOR) / DENSITY_STEP).roundToInt()
    sliderValue.text = AppDensity.multiplierLabel(factor())

    input.hint = getString(R.string.app_dpi_range, AppDensity.MIN_DPI, AppDensity.MAX_DPI)
    // The phone's own density is a sensible start for a fixed one.
    input.setText(((current as? AppDensity.Fixed)?.value ?: resources.displayMetrics.densityDpi).toString())

    fun showMode() {
        val fixed = modes.checkedRadioButtonId == R.id.dpi_mode_fixed
        multiplierBox.isVisible = !fixed
        input.isVisible = fixed
    }
    modes.check(if (current is AppDensity.Fixed) R.id.dpi_mode_fixed else R.id.dpi_mode_multiplier)
    modes.setOnCheckedChangeListener { _, _ -> showMode() }
    showMode()

    val dialog = AlertDialog.Builder(this)
        .setTitle(getString(R.string.app_dpi_title, app.label))
        .setView(view)
        .setPositiveButton(android.R.string.ok, null)
        .setNeutralButton(R.string.app_dpi_reset) { _, _ -> onChosen(AppDensity.DEFAULT) }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    // Set after showing: an invalid value must keep the dialog open.
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val chosen = if (modes.checkedRadioButtonId == R.id.dpi_mode_fixed) {
            val dpi = input.text.toString().toIntOrNull()
            if (dpi == null || dpi !in AppDensity.MIN_DPI..AppDensity.MAX_DPI) {
                input.error = getString(R.string.app_dpi_invalid, AppDensity.MIN_DPI, AppDensity.MAX_DPI)
                return@setOnClickListener
            }
            AppDensity.Fixed(dpi)
        } else AppDensity.Multiplier(factor())
        onChosen(chosen)
        dialog.dismiss()
    }
}
