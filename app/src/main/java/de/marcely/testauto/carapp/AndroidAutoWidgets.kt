package de.marcely.testauto.carapp

import android.annotation.SuppressLint
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.TemplateWrapper
import com.android.car.libraries.apphost.external.model.widgets.PaneWidget

/**
 * Screens of Android Auto's own host library, which only Google's apps send (Gemini's car
 * screens), turned into the standard templates that say the same.
 */
object AndroidAutoWidgets {
    @SuppressLint("RestrictedApi")
    fun standardize(wrapper: TemplateWrapper) {
        val pane = wrapper.template as? PaneWidget ?: return
        val message = pane.paneText?.toString()?.takeIf { it.isNotBlank() } ?: " "
        val builder = MessageTemplate.Builder(message)
        pane.headerText?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { builder.setTitle(it) }
        pane.actions.take(MAX_ACTIONS).forEach { builder.addAction(it) }
        wrapper.template = builder.build()
    }

    private const val MAX_ACTIONS = 2
}
