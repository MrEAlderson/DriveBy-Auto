package de.marcely.testauto.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.support.v4.media.session.MediaSessionCompat
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.car.app.OnDoneCallback
import androidx.car.app.model.Action
import androidx.car.app.model.Alert
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.TemplateWrapper
import androidx.car.app.serialization.Bundleable
import androidx.car.app.ISurfaceCallback
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.carapp.CarAppActivity
import de.marcely.testauto.carapp.CarAppHost
import de.marcely.testauto.carapp.LentCarApps

/**
 * A car screen the assistant shows besides its plate (Gemini asking to connect an app), drawn
 * as a card over the car screens, above the plate, so that the conversation goes on under it.
 * A screen that is more than such a question opens as a car app of its own.
 */
class AssistantPane(
    private val ctx: Context,
    private val parent: FrameLayout,
    private val app: MediaApp,
    private val onClosed: () -> Unit,
) : CarAppHost.Listener {
    private val host = CarAppHost(ctx, app.component, this)
    private var card: View? = null

    fun start() {
        host.start()
        host.resume()
    }

    fun close(keepLent: Boolean = false) {
        card?.let(parent::removeView)
        card = null
        host.destroy(keepLent)
    }

    override fun onTemplate(wrapper: TemplateWrapper) {
        val message = wrapper.template as? MessageTemplate
        if (message == null) {
            Log.i(TAG, "${wrapper.template.javaClass.simpleName}: opens as a car app")
            // The car app screen takes over the service the Google app lent us.
            close(keepLent = true)
            ctx.startActivity(Intent(Intent.ACTION_VIEW, app.uri, ctx, CarAppActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            onClosed()
            return
        }
        show(message)
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    private fun show(message: MessageTemplate) {
        card?.let(parent::removeView)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(24), dp(28), dp(20))
            background = GradientDrawable().apply { setColor(CARD); cornerRadius = dp(24).toFloat() }
            // Taps on the card don't reach the scrim, which would close the assistant.
            isClickable = true
        }
        @Suppress("DEPRECATION")
        message.title?.toString()?.takeIf { it.isNotBlank() }?.let {
            box.addView(text(it, 18f, Color.argb(190, 255, 255, 255)))
        }
        box.addView(text(message.message.toString(), 24f, Color.WHITE))
        val actions = message.actions
        if (actions.isNotEmpty()) {
            val row = LinearLayout(ctx).apply { gravity = Gravity.CENTER; setPadding(0, dp(20), 0, 0) }
            actions.forEach { action -> row.addView(button(action, primary = action.flags and Action.FLAG_PRIMARY != 0)) }
            box.addView(row)
        }
        card = box
        parent.addView(box, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply {
            leftMargin = dp(24); rightMargin = dp(24)
        })
    }

    private fun text(s: String, sp: Float, color: Int) = TextView(ctx).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        gravity = Gravity.CENTER
    }

    @SuppressLint("RestrictedApi")
    private fun button(action: Action, primary: Boolean) = Button(ctx).apply {
        text = action.title?.toString().orEmpty()
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTextColor(if (primary) Color.BLACK else Color.WHITE)
        val shape = GradientDrawable().apply {
            setColor(if (primary) PRIMARY else SECONDARY)
            cornerRadius = dp(28).toFloat()
        }
        // Pressed, the button lights up like Android Auto's.
        background = RippleDrawable(ColorStateList.valueOf(if (primary) PRESS_ON_PRIMARY else PRESS), shape, null)
        stateListAnimator = null
        minHeight = dp(56)
        setPadding(dp(28), 0, dp(28), 0)
        isEnabled = action.isEnabled
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8); rightMargin = dp(8) }
        setOnClickListener {
            val click = action.onClickDelegate ?: return@setOnClickListener
            // As in the car, the question goes once answered; whatever comes next brings it back.
            val answered = card
            postDelayed({ if (card === answered) hide() }, PRESS_MS)
            try {
                click.sendClick(object : OnDoneCallback {})
            } catch (e: Exception) {
                Log.w(TAG, "click", e)
            }
        }
    }

    private fun hide() {
        card?.let(parent::removeView)
        card = null
    }

    override fun onToast(text: CharSequence, duration: Int) = Toast.makeText(ctx, text, duration).show()
    override fun onAlert(alert: Alert) {}
    override fun onDismissAlert(id: Int) {}
    override fun onSurfaceCallback(callback: ISurfaceCallback?) {}
    override fun onStartCarApp(intent: Intent) {
        runCatching { ctx.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    override fun onNavigationActive(active: Boolean) {}
    override fun onMicrophone(recording: Boolean) {}
    override fun needMicrophone() {}
    override fun onConnectionLost() = done()
    override fun onFinish() = done()
    override fun onFailure(message: String, unknownHost: Boolean) {
        Log.w(TAG, message)
        done()
    }
    override fun onMediaSession(token: MediaSessionCompat.Token) {}

    private fun done() {
        close()
        onClosed()
    }

    companion object {
        private const val TAG = "AssistantPane"
        private val CARD = Color.rgb(0x2a, 0x2d, 0x33)
        private val PRIMARY = Color.rgb(0xa8, 0xc7, 0xfa)
        private val SECONDARY = Color.rgb(0x3c, 0x40, 0x47)
        private val PRESS = Color.argb(0x50, 0xff, 0xff, 0xff)
        private val PRESS_ON_PRIMARY = Color.argb(0x40, 0, 0, 0)
        /** Long enough to see the press. */
        private const val PRESS_MS = 250L
    }
}
