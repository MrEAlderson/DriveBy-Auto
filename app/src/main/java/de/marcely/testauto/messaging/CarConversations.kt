package de.marcely.testauto.messaging

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.button.MaterialButton
import de.marcely.testauto.R
import de.marcely.testauto.ui.SquareImageView
import java.text.DateFormat
import java.util.Date

/**
 * Android Auto's messaging experience for any source (templated ConversationItems or apps'
 * MessagingStyle notifications): the conversation view, reading messages aloud, replying by voice
 * (keyboard when there is no recognizer), marking as read, and incoming-message heads-up cards.
 *
 * Create it in onCreate (it registers an activity result).
 */
class CarConversations(
    private val activity: ComponentActivity,
    private val overlay: FrameLayout,
    private val toast: (String) -> Unit,
) {
    /** One conversation as shown in the car, independent of where it came from. */
    class Conversation(
        val title: CharSequence,
        val isGroup: Boolean,
        val messages: List<Message>,
        val canReply: Boolean,
        val bindIcon: (ImageView) -> Unit,
        val markRead: () -> Unit,
        /** Sends the reply; calls back with success. */
        val reply: (String, (Boolean) -> Unit) -> Unit,
    ) {
        val unread: List<Message> get() = messages.filter { !it.read }
    }

    class Message(val sender: CharSequence?, val text: CharSequence, val time: Long, val read: Boolean)

    private val d = activity.resources.displayMetrics.density
    private fun px(v: Int) = (v * d).toInt()
    private val emphasized = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    private val speaker by lazy { Speaker(activity) { toast(activity.getString(R.string.msg_tts_failed)) } }
    private var destroyed = false
    private var pendingReply: Conversation? = null
    private var panel: View? = null
    private var headsUp: View? = null

    private val voiceReply = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val conv = pendingReply ?: return@registerForActivityResult
        pendingReply = null
        val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return@registerForActivityResult
        send(conv, text)
    }

    private val voiceInput = de.marcely.testauto.voice.dictation.VoiceInput(activity)

    val isOpen: Boolean get() = panel != null

    private var excluded: String? = null
    private val incomingListener = MessageCenter.Listener { incoming ->
        if (incoming != null && incoming.packageName != excluded && panel == null) showHeadsUp(incoming.toCar(activity))
    }

    /** Shows Android Auto's heads-up for new messages from other apps while this screen is visible. */
    fun startWatching(exclude: String?) {
        excluded = exclude
        if (!de.marcely.testauto.ui.CarRail.Settings.messagePopups(activity)) return
        MessageCenter.addListener(incomingListener)
    }

    fun stopWatching() {
        MessageCenter.removeListener(incomingListener)
        dismissHeadsUp(animate = false)
    }

    /** Back handling: closes the heads-up or conversation; true if something was closed. */
    fun handleBack(): Boolean {
        headsUp?.let { dismissHeadsUp(); return true }
        if (panel != null) { close(); return true }
        return false
    }

    fun destroy() {
        destroyed = true
        speaker.shutdown()
    }

    fun stopSpeech() = speaker.stop()

    /** A card [dp] wide, narrower where the screen is. */
    private fun cardWidth(dp: Int) =
        if (overlay.width > 0) minOf(px(dp), overlay.width - px(24)) else px(dp)

    // ---------------------------------------------------------------- conversation view

    fun open(c: Conversation) {
        close(animate = false)
        dismissHeadsUp()
        val view = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(activity.getColor(R.color.car_bg))
            isClickable = true
        }
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), 0, px(8), 0)
            addView(ImageButton(activity).apply {
                setImageResource(R.drawable.ic_back)
                background = activity.getDrawable(R.drawable.bg_round_button)
                imageTintList = ColorStateList.valueOf(WHITE)
                setPadding(px(14), px(14), px(14), px(14))
                setOnClickListener { close() }
            }, LinearLayout.LayoutParams(px(56), px(56)))
            addView(avatar(c), LinearLayout.LayoutParams(px(40), px(40)).apply { marginStart = px(8) })
            addView(TextView(activity).apply {
                text = c.title
                textSize = 22f
                setTextColor(WHITE)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                maxLines = 1
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(16) })
        }
        view.addView(bar, LinearLayout.LayoutParams(-1, px(64)))

        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(px(24), 0, px(24), px(8)) }
        val timeFmt = android.text.format.DateFormat.getTimeFormat(activity) as DateFormat
        for (m in c.messages) {
            list.addView(TextView(activity).apply {
                text = listOfNotNull(m.sender?.takeIf { c.isGroup || it.isNotEmpty() }, timeFmt.format(Date(m.time))).joinToString(" · ")
                textSize = 14f
                setTextColor(activity.getColor(R.color.car_text2))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12) })
            list.addView(TextView(activity).apply {
                text = m.text
                textSize = 20f
                setTextColor(WHITE)
                background = activity.getDrawable(R.drawable.bg_banner)
                setPadding(px(16), px(10), px(16), px(10))
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(4) })
        }
        val scroll = ScrollView(activity).apply { addView(list) }
        view.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val actions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(px(24), px(8), px(24), px(16))
            if (c.canReply) addView(pill(activity.getString(R.string.msg_reply), true, R.drawable.ic_reply) { reply(c) })
            addView(pill(activity.getString(R.string.msg_read_aloud), false, R.drawable.ic_volume) { readAloud(c) },
                LinearLayout.LayoutParams(-2, -2).apply { if (c.canReply) marginStart = px(12) })
            addView(pill(activity.getString(R.string.msg_mark_read), false, R.drawable.ic_done_all) { c.markRead(); close() },
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(12) })
        }
        view.addView(actions, LinearLayout.LayoutParams(-1, -2))

        // Above the queue's sheet, which is raised a little over the playback view.
        view.translationZ = 1f
        view.outlineProvider = null
        overlay.addView(view, FrameLayout.LayoutParams(-1, -1))
        view.translationY = 48 * d
        view.alpha = 0f
        view.animate().translationY(0f).alpha(1f).setDuration(250).setInterpolator(emphasized).start()
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        panel = view
        // Android Auto reads new messages aloud as soon as a conversation is opened.
        if (c.unread.isNotEmpty()) readAloud(c)
    }

    fun close(animate: Boolean = true) {
        stopSpeech()
        val v = panel ?: return
        panel = null
        if (!animate) { overlay.removeView(v); return }
        v.animate().alpha(0f).translationY(32 * d).setDuration(180).withEndAction { overlay.removeView(v) }.start()
    }

    // ---------------------------------------------------------------- heads-up

    /** Incoming message card at the top, like Android Auto's message notification. */
    fun showHeadsUp(c: Conversation) {
        dismissHeadsUp(animate = false)
        val last = c.messages.lastOrNull() ?: return
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = activity.getDrawable(R.drawable.bg_card_panel)
            setPadding(px(20), px(14), px(20), px(14))
            elevation = 12 * d
            isClickable = true
            setOnClickListener { open(c) }
        }
        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(avatar(c), LinearLayout.LayoutParams(px(44), px(44)))
        val texts = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(activity).apply {
            val sender = last.sender?.toString()
            text = if (!sender.isNullOrBlank() && sender != c.title.toString()) "$sender · ${c.title}" else c.title
            textSize = 18f; setTextColor(WHITE); maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        texts.addView(TextView(activity).apply { text = last.text; textSize = 16f; setTextColor(activity.getColor(R.color.car_text2)); maxLines = 2 })
        top.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(16) })
        card.addView(top)
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(12), 0, 0) }
        row.addView(pill(activity.getString(R.string.msg_read_aloud), true, R.drawable.ic_volume) { dismissHeadsUp(); readAloud(c) })
        if (c.canReply) row.addView(pill(activity.getString(R.string.msg_reply), false, R.drawable.ic_reply) { dismissHeadsUp(); reply(c) },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(12) })
        card.addView(row)

        overlay.addView(card, FrameLayout.LayoutParams(cardWidth(560), -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = px(12) })
        card.translationY = -160 * d
        card.animate().translationY(0f).setDuration(320).setInterpolator(emphasized).start()
        card.postDelayed({ if (headsUp === card) dismissHeadsUp() }, HEADS_UP_MS)
        headsUp = card
    }

    fun dismissHeadsUp(animate: Boolean = true) {
        val v = headsUp ?: return
        headsUp = null
        if (!animate) { overlay.removeView(v); return }
        v.animate().translationY(-v.height - 32 * d).alpha(0f).setDuration(200).withEndAction { overlay.removeView(v) }.start()
    }

    // ---------------------------------------------------------------- speech

    fun readAloud(c: Conversation) {
        if (destroyed) return
        val msgs = c.unread.ifEmpty { c.messages.takeLast(1) }
        if (msgs.isEmpty()) return
        val speech = msgs.joinToString(". ") { m -> activity.getString(R.string.msg_says, m.sender ?: c.title, m.text) }
        // Read only once heard: not where speaking fails or is cut short.
        speaker.speak(speech) { if (c.unread.isNotEmpty()) c.markRead() }
    }

    fun reply(c: Conversation) {
        if (!c.canReply) return
        // Names of the people in it, which a dictated message is likely to mention.
        voiceInput.biasing = buildList {
            add(c.title.toString())
            c.messages.forEach { m -> m.sender?.toString()?.let(::add) }
        }.map { it.trim() }.filter { it.isNotEmpty() && it.length <= 60 }.distinct()
        // Android Auto's style first; the recognizer's own screen where there is no recognizer.
        if (voiceInput.start(
                onResult = { send(c, it) },
                onEnd = { failed -> if (failed) typedReply(c) },
                freeForm = true,
            )
        ) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, c.title.toString())
        pendingReply = c
        try {
            voiceReply.launch(intent)
        } catch (_: ActivityNotFoundException) {
            pendingReply = null
            typedReply(c)
        } catch (_: SecurityException) {
            pendingReply = null
            typedReply(c)
        }
    }

    /** Keyboard fallback when the device has no speech recognizer. */
    private fun typedReply(c: Conversation) {
        if (panel == null) open(c)
        val p = panel as? LinearLayout ?: return
        val field = EditText(activity).apply {
            background = activity.getDrawable(R.drawable.bg_pill)
            setPadding(px(20), 0, px(20), 0)
            hint = activity.getString(R.string.msg_reply_hint)
            setTextColor(WHITE); setHintTextColor(activity.getColor(R.color.car_text2)); textSize = 18f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { v, _, _ ->
                val text = v.text.toString()
                if (text.isNotBlank()) send(c, text)
                true
            }
        }
        p.addView(field, p.childCount - 1, LinearLayout.LayoutParams(-1, px(56)).apply { setMargins(px(24), px(8), px(24), 0) })
        field.requestFocus()
        activity.getSystemService(InputMethodManager::class.java).showSoftInput(field, 0)
    }

    private fun send(c: Conversation, text: String) {
        c.reply(text) { ok ->
            activity.runOnUiThread {
                toast(activity.getString(if (ok) R.string.msg_reply_sent else R.string.load_failed))
                if (ok) close()
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun avatar(c: Conversation) = SquareImageView(activity).apply {
        circle = true
        scaleType = ImageView.ScaleType.CENTER_CROP
        setBackgroundColor(activity.getColor(R.color.car_surface2))
        setImageDrawable(activity.getDrawable(R.drawable.ic_person)?.mutate()?.apply { setTint(WHITE) })
        c.bindIcon(this)
    }

    private fun pill(label: CharSequence, primary: Boolean, icon: Int, onClick: () -> Unit) = MaterialButton(activity).apply {
        text = label
        isAllCaps = false
        letterSpacing = 0f
        textSize = 18f
        minHeight = px(56)
        insetTop = 0; insetBottom = 0
        cornerRadius = 9999
        setPadding(px(24), 0, px(24), 0)
        backgroundTintList = ColorStateList.valueOf(activity.getColor(if (primary) R.color.car_accent else R.color.car_surface2))
        setTextColor(if (primary) 0xFF202124.toInt() else WHITE)
        setIconResource(icon)
        iconTint = ColorStateList.valueOf(currentTextColor)
        setOnClickListener { onClick() }
    }

    companion object {
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val HEADS_UP_MS = 8000L
    }
}
