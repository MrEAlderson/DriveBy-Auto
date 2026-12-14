package de.marcely.testauto.apps

import android.content.Context
import java.util.Locale
import kotlin.math.roundToInt
import de.marcely.testauto.R

/**
 * The density an added Android app is shown at: the higher, the larger its content. Either
 * relative to the car screen's own density, or the same on every screen.
 */
sealed interface AppDensity {
    /** The virtual display's dpi on a car screen of [screenDpi]. */
    fun dpi(screenDpi: Int): Int

    data class Multiplier(val factor: Float) : AppDensity {
        override fun dpi(screenDpi: Int) = (screenDpi * factor).roundToInt()
    }

    data class Fixed(val value: Int) : AppDensity {
        override fun dpi(screenDpi: Int) = value
    }

    fun label(ctx: Context): String = when (this) {
        is Multiplier -> multiplierLabel(factor)
        is Fixed -> ctx.getString(R.string.app_dpi_value, value)
    }

    /** As kept in the settings. */
    fun encode(): String = when (this) {
        is Multiplier -> "x$factor"
        is Fixed -> value.toString()
    }

    companion object {
        const val MIN_FACTOR = 0.5f
        const val MAX_FACTOR = 2f
        const val MIN_DPI = 60
        const val MAX_DPI = 640

        val DEFAULT: AppDensity = Multiplier(1f)

        /** "1×", "1.25×": without needless zeros. */
        fun multiplierLabel(factor: Float): String =
            String.format(Locale.getDefault(), "%.2f", factor).trimEnd('0').trimEnd('.', ',') + "×"

        fun decode(text: String?): AppDensity = when {
            text == null -> DEFAULT
            text.startsWith("x") -> text.drop(1).toFloatOrNull()
                ?.let { Multiplier(it.coerceIn(MIN_FACTOR, MAX_FACTOR)) } ?: DEFAULT
            else -> text.toIntOrNull()?.let { Fixed(it.coerceIn(MIN_DPI, MAX_DPI)) } ?: DEFAULT
        }
    }
}
