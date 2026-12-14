package de.marcely.testauto.messaging

import android.app.ActivityManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import de.marcely.testauto.apps.AppIdentity
import de.marcely.testauto.ui.ArtLoader
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.R
import de.marcely.testauto.ui.SquareImageView
import de.marcely.testauto.util.startSafely

/**
 * Android Auto screen for a messenger without a car app of its own (Telegram, Signal, Messages…):
 * its current conversations from MessagingStyle notifications, read aloud on open, with voice
 * reply and mark-as-read — the same way Android Auto handles such apps.
 */
class MessagingActivity : AppCompatActivity() {

    private lateinit var app: MediaApp
    private lateinit var rail: CarRail
    private lateinit var conversations: CarConversations
    private lateinit var host: FrameLayout
    private val notice by lazy { de.marcely.testauto.ui.CarBanner(findViewById(R.id.banner)) }
    private var appIcon: Bitmap? = null
    private var conversationList: ScrollView? = null
    private val d by lazy { resources.displayMetrics.density }
    private fun px(v: Int) = (v * d).toInt()

    private val listener = MessageCenter.Listener { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        de.marcely.testauto.ui.CarRail.Settings.applyTheme(this)
        super.onCreate(savedInstanceState)
        if (de.marcely.testauto.setup.SetupGateActivity.blocks(this)) return
        val resolved = MediaApp.fromIntent(this, intent)
        if (resolved == null || !resolved.messaging) {
            Toast.makeText(this, R.string.shortcut_app_missing, Toast.LENGTH_LONG).show()
            finishAndRemoveTask()
            return
        }
        app = resolved
        de.marcely.testauto.ui.CarScale.setContentView(this, R.layout.activity_car_app)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById<View>(R.id.root).parent as View) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(i.left, i.top, i.right, maxOf(i.bottom, ime.bottom))
            insets
        }
        hideSystemBars()
        bindIdentity()
        findViewById<View>(R.id.status_box).isVisible = false
        host = findViewById(R.id.template_host)
        rail = CarRail(this, findViewById(R.id.root), app.packageName, onMic = null, recentSlot = null)
        conversations = CarConversations(this, findViewById(R.id.overlay_host)) { toast(it) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    rail.isLauncherShowing -> rail.hideLauncher()
                    conversations.handleBack() -> {}
                    else -> moveTaskToBack(true)
                }
            }
        })
        de.marcely.testauto.ui.LiveSettings(this) { changed ->
            if (changed.any { it in CarRail.Settings.CREATION_KEYS }) recreate() else rail.onSettingsChanged()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        de.marcely.testauto.session.CarSession.takeIntent(this, intent)
    }

    /** The app's current name and icon, which the user may change inside the app. */
    @Suppress("DEPRECATION")
    private fun bindIdentity() {
        AppIdentity.label(this, app.packageName)?.let { app = app.copy(label = it) }
        setTaskDescription(ActivityManager.TaskDescription(getString(R.string.shortcut_label, app.label), appIcon))
        ArtLoader.appIcon(this, app.packageName, px(72)) { icon ->
            if (icon == null || icon === appIcon) return@appIcon
            appIcon = icon
            setTaskDescription(ActivityManager.TaskDescription(getString(R.string.shortcut_label, app.label), icon))
        }
    }

    override fun onStart() {
        super.onStart()
        if (!::app.isInitialized) return
        bindIdentity()
        rail.refresh()
        MessageCenter.addListener(listener)
        conversations.startWatching(exclude = app.packageName)
        render()
    }

    override fun onStop() {
        if (::app.isInitialized) {
            MessageCenter.removeListener(listener)
            conversations.stopWatching()
            conversations.stopSpeech()
        }
        super.onStop()
    }

    override fun onDestroy() {
        if (::conversations.isInitialized) conversations.destroy()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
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

    private fun render() {
        // Built anew on every message: the list stays where it was scrolled to.
        val scrolled = conversationList?.scrollY ?: 0
        conversationList = null
        host.removeAllViews()
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), 0, px(8), 0)
            addView(FrameLayout(context).apply {
                addView(SquareImageView(context).apply { circle = true; ArtLoader.appIcon(this, app.packageName, px(72)) },
                    FrameLayout.LayoutParams(px(36), px(36), Gravity.CENTER))
                de.marcely.testauto.ui.CarRail.bindAppButton(this, px(36)) { rail.showLauncher(mediaOnly = false) }
            }, LinearLayout.LayoutParams(px(56), px(56)))
            addView(TextView(context).apply {
                text = app.label
                textSize = 22f
                setTextColor(WHITE)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(12) })
        }
        page.addView(bar, LinearLayout.LayoutParams(-1, px(64)))

        val convs = MessageCenter.forPackage(app.packageName)
        when {
            !MessageCenter.connected -> page.addView(message(getString(R.string.msg_need_access), getString(R.string.grant_access)) {
                startSafely(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
            convs.isEmpty() -> page.addView(message(getString(R.string.msg_none, app.label), null, null), LinearLayout.LayoutParams(-1, 0, 1f))
            else -> {
                val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16), 0, px(16), px(16)) }
                convs.forEach { list.addView(row(it)) }
                val scroll = ScrollView(this).apply { addView(list) }
                if (scrolled > 0) scroll.doOnPreDraw { scroll.scrollTo(0, scrolled) }
                conversationList = scroll
                page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            }
        }
        host.addView(page, FrameLayout.LayoutParams(-1, -1))
    }

    private fun row(c: MessageCenter.Conversation): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(80)
        setPadding(px(12), px(8), px(12), px(8))
        background = getDrawable(R.drawable.bg_list_row)
        setOnClickListener { conversations.open(c.toCar(this@MessagingActivity)) }
        addView(SquareImageView(context).apply {
            circle = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(getColor(R.color.car_surface2))
            val person = getDrawable(R.drawable.ic_person)?.mutate()?.apply { setTint(WHITE) }
            c.icon?.let { ArtLoader.icon(this, it, person) } ?: setImageDrawable(person)
        }, LinearLayout.LayoutParams(px(56), px(56)).apply { marginEnd = px(20) })
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(context).apply { text = c.title; textSize = 19f; setTextColor(WHITE); typeface = Typeface.DEFAULT_BOLD; maxLines = 1 })
        c.messages.lastOrNull()?.let { m ->
            texts.addView(TextView(context).apply {
                text = if (c.isGroup && m.sender != null) "${m.sender}: ${m.text}" else m.text
                textSize = 15f; setTextColor(WHITE); maxLines = 2
            })
        }
        addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        addView(TextView(context).apply {
            text = c.messages.size.toString()
            textSize = 14f
            setTextColor(0xFF202124.toInt())
            background = getDrawable(R.drawable.bg_badge_count)
            gravity = Gravity.CENTER
            minWidth = px(28)
            setPadding(px(8), px(2), px(8), px(2))
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(12) })
    }

    private fun message(text: String, action: String?, onClick: (() -> Unit)?) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(px(32), px(16), px(32), px(32))
        addView(TextView(context).apply { this.text = text; textSize = 20f; setTextColor(WHITE); gravity = Gravity.CENTER })
        if (action != null && onClick != null) addView(MaterialButton(context).apply {
            this.text = action
            isAllCaps = false; letterSpacing = 0f; textSize = 18f; cornerRadius = 9999
            insetTop = 0; insetBottom = 0; minHeight = px(56)
            setPadding(px(28), 0, px(28), 0)
            backgroundTintList = ColorStateList.valueOf(getColor(R.color.car_accent))
            setTextColor(0xFF202124.toInt())
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(20) })
    }

    private fun toast(text: String) = notice.show(text, 2500)

    companion object {
        private const val WHITE = 0xFFFFFFFF.toInt()
    }
}
