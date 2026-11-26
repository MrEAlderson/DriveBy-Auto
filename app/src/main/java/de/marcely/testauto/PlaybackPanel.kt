package de.marcely.testauto

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.AnimatedVectorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.Gravity
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.isVisible
import de.marcely.testauto.BrowseAdapter.Companion.number
import kotlin.math.max

/**
 * Android Auto 18's playback view (layout `view_now_playing`), driven by a media session: blurred
 * art backdrop, metadata, wavy progress bar, and the control row (accent play pill, skip buttons,
 * custom actions) with Android Auto's slot reservation and overflow rules, plus its motion
 * (slide-up, play/pause morph, track change).
 *
 * Shared by the media-browser screen ([CarActivity]) and templated media apps
 * ([carapp.CarAppActivity]).
 */
class PlaybackPanel(
    private val ctx: Context,
    val root: View,
    private val packageName: String,
    label: CharSequence,
    appIcon: Bitmap?,
    private val controller: () -> MediaControllerCompat?,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun onSourceClicked()
        fun onBrowseClicked()
        fun onQueueClicked()
    }

    /** One slot of the playback control row. */
    private sealed class Control {
        object Empty : Control()
        object Prev : Control()
        object Next : Control()
        object Play : Control()
        object Overflow : Control()
        data class Custom(val action: PlaybackStateCompat.CustomAction) : Control()
    }

    private val res = ctx.resources
    private val d = res.displayMetrics.density
    private val emphasized = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)

    private val bg: ImageView = root.findViewById(R.id.np_bg)
    private val art: ImageView = root.findViewById(R.id.np_art)
    private val info: View = root.findViewById(R.id.np_info)
    private val title: TextView = root.findViewById(R.id.np_title)
    private val subtitle: TextView = root.findViewById(R.id.np_subtitle)
    private val album: TextView = root.findViewById(R.id.np_album)
    private val explicit: View = root.findViewById(R.id.np_explicit)
    private val seek: SeekBar = root.findViewById(R.id.np_seek)
    private val times: View = root.findViewById(R.id.np_times)
    private val pos: TextView = root.findViewById(R.id.np_pos)
    private val dur: TextView = root.findViewById(R.id.np_dur)
    private val queue: View = root.findViewById(R.id.np_queue)
    private val wave = WavyProgressDrawable(res.displayMetrics.density)
    private val controls: LinearLayout = root.findViewById(R.id.np_controls)
    private val overflow: LinearLayout = root.findViewById(R.id.np_overflow)
    private val topBar: View = root.findViewById(R.id.np_top_bar)
    private val body: FrameLayout = root.findViewById(R.id.np_body)
    private val column: LinearLayout = root.findViewById(R.id.np_column)
    private val seekRow: LinearLayout = root.findViewById(R.id.np_seek_row)
    private val actionsRow: LinearLayout = root.findViewById(R.id.np_actions)
    private var portrait = false

    var state: PlaybackStateCompat? = null
        private set
    var metadata: MediaMetadataCompat? = null
        private set
    private var userSeeking = false
    private var remoteRes: Resources? = null
    private var controlsSignature: String? = null
    private var playButton: ImageButton? = null
    private var overflowActions: List<PlaybackStateCompat.CustomAction> = emptyList()
    private var lastTrackKey: String? = null
    private var ready = false
    /** Narrow (portrait) layouts shrink the control row. */
    private var compactControls = false

    /** The app's accent: play pill, progress wave, and the host's now-playing button. */
    var accent: MediaAccent = MediaAccent.resolve(ctx, packageName)
        private set

    private val ticker = object : Runnable {
        override fun run() {
            updateProgress()
            if (isPlaying) root.postDelayed(this, 500)
        }
    }

    init {
        applyOrientation()
        // The text block's height changes with the title's line count and the overflow row.
        info.addOnLayoutChangeListener { _, l, t, r, _, ol, ot, or, _ -> if (portrait && (t != ot || r - l != or - ol)) body.post { fitPortraitArt() } }
        root.findViewById<ImageView>(R.id.np_app_icon).apply {
            setImageBitmap(appIcon)
            contentDescription = label
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bg.setRenderEffect(RenderEffect.createBlurEffect(80f, 80f, Shader.TileMode.CLAMP))
        }
        seek.progressDrawable = wave
        wave.color = accent.light
        setupArtSwipe()
        // Re-plan the custom action slots when the row's width changes (rotation, split screen).
        controls.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) root.post { controlsSignature = null; bindControls() }
        }
        // The source switcher can be turned off in the settings.
        val switcher = CarRail.Settings.appSwitcher(ctx)
        root.findViewById<View>(R.id.np_source).apply {
            isClickable = switcher
            if (switcher) setOnClickListener { callbacks.onSourceClicked() } else background = null
        }
        root.findViewById<View>(R.id.np_browse).setOnClickListener { callbacks.onBrowseClicked() }
        queue.setOnClickListener { callbacks.onQueueClicked() }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) pos.text = formatTime(p.toLong())
            }
            override fun onStartTrackingTouch(sb: SeekBar) { userSeeking = true }
            override fun onStopTrackingTouch(sb: SeekBar) {
                userSeeking = false
                controller()?.transportControls?.seekTo(sb.progress.toLong())
            }
        })
        ready = true
    }

    /**
     * Landscape: art at the top end, text and progress beside it, controls along the bottom.
     * Portrait (Android Auto portrait displays): art centred on top, everything else below.
     */
    fun applyOrientation() {
        val cfg = res.configuration
        portrait = cfg.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        // Sizes come from values / values-port / values-sw600dp; re-read them, since rotation
        // doesn't re-inflate this view.
        topBar.layoutParams = topBar.layoutParams.apply { height = res.getDimensionPixelSize(R.dimen.np_bar_height) }
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.np_title_text))
        subtitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.np_subtitle_text))
        pos.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.np_time_text))
        dur.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.np_time_text))
        val side = res.getDimensionPixelSize(R.dimen.np_side)
        column.setPadding(side, column.paddingTop, if (portrait) side else res.getDimensionPixelSize(R.dimen.np_art_margin_end), column.paddingBottom)

        val artSize = res.getDimensionPixelSize(R.dimen.np_art)
        art.layoutParams = (art.layoutParams as FrameLayout.LayoutParams).apply {
            // Portrait: sized and centred by fitPortraitArt once the body is laid out.
            width = artSize
            height = artSize
            gravity = if (portrait) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.TOP or Gravity.END
            marginEnd = if (portrait) 0 else res.getDimensionPixelSize(R.dimen.np_art_margin_end)
            topMargin = (14 * d).toInt()
        }
        // Text and progress stay clear of the art in landscape.
        info.layoutParams = (info.layoutParams as LinearLayout.LayoutParams).apply {
            marginEnd = if (portrait) 0 else artSize + (24 * d).toInt()
        }
        // Portrait: the progress bar gets the full width, the times sit under its end.
        seekRow.orientation = if (portrait) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        seek.layoutParams = (seek.layoutParams as LinearLayout.LayoutParams).apply {
            width = if (portrait) LinearLayout.LayoutParams.MATCH_PARENT else 0
            weight = if (portrait) 0f else 1f
            // A taller touch strip makes the bar easier to grab without looking.
            height = ((if (portrait) 48 else 40) * d).toInt()
        }
        times.layoutParams = (times.layoutParams as LinearLayout.LayoutParams).apply {
            gravity = if (portrait) Gravity.END else Gravity.NO_GRAVITY
            marginStart = if (portrait) 0 else (12 * d).toInt()
        }
        if (portrait) body.post { fitPortraitArt() }
        // The centred portrait row fits full-size buttons down to very narrow screens.
        compactControls = portrait && cfg.screenWidthDp < 360
        controlsSignature = null
        if (ready) bindControls() // during setup the session isn't connected yet
    }

    /**
     * Portrait: the art takes as much of the space above the text as it can (up to the width
     * between the side margins) and is centred in it, instead of a fixed size with a gap below.
     */
    private fun fitPortraitArt() {
        if (!portrait || body.width == 0) return
        val top = (14 * d).toInt()
        val gapBelow = (20 * d).toInt()
        val free = column.top + info.top - top - gapBelow
        val maxW = body.width - 2 * res.getDimensionPixelSize(R.dimen.np_side)
        val size = minOf(maxW, free).coerceAtLeast((96 * d).toInt())
        val margin = top + ((free - size) / 2).coerceAtLeast(0)
        val lp = art.layoutParams as FrameLayout.LayoutParams
        if (lp.width == size && lp.topMargin == margin) return
        lp.width = size
        lp.height = size
        lp.topMargin = margin
        art.layoutParams = lp
    }

    /** Swiping the art sideways skips tracks (left: next, right: previous), where the app allows it. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupArtSwipe() {
        val detector = android.view.GestureDetector(ctx, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: android.view.MotionEvent) = true
            override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, vx: Float, vy: Float): Boolean {
                val dx = e2.x - (e1?.x ?: return false)
                if (kotlin.math.abs(dx) < 48 * d || kotlin.math.abs(vx) < kotlin.math.abs(vy)) return false
                val actions = state?.actions ?: 0L
                val t = controller()?.transportControls ?: return false
                val next = dx < 0
                val allowed = actions and (if (next) PlaybackStateCompat.ACTION_SKIP_TO_NEXT else PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS) != 0L
                if (!allowed) return false
                // A short nudge in the swipe direction acknowledges the gesture.
                val dir = if (next) -1 else 1
                art.animate().translationX(dir * 32 * d).alpha(0.6f).setDuration(120).withEndAction {
                    art.animate().translationX(0f).alpha(1f).setDuration(200).setInterpolator(emphasized).start()
                }.start()
                if (next) t.skipToNext() else t.skipToPrevious()
                return true
            }
        })
        art.setOnTouchListener { _, e -> detector.onTouchEvent(e) }
    }

    /** Decode size for the art: portrait art can be nearly as wide as the screen. */
    private fun artLoadSize(): Int {
        val base = res.getDimensionPixelSize(R.dimen.np_art)
        return if (portrait) maxOf(base, (res.configuration.screenWidthDp * d).toInt()) else base
    }

    /** Templated apps draw their own header; hide ours then. */
    var showTopBar: Boolean
        get() = topBar.isVisible
        set(v) { topBar.isVisible = v }

    val isVisible: Boolean get() = root.isVisible

    val isPlaying: Boolean
        get() = state?.state == PlaybackStateCompat.STATE_PLAYING ||
            state?.state == PlaybackStateCompat.STATE_BUFFERING ||
            state?.state == PlaybackStateCompat.STATE_CONNECTING

    val hasMedia: Boolean get() = metadata != null && state != null && state?.state != PlaybackStateCompat.STATE_NONE

    // ---------------------------------------------------------------- session updates

    fun onControllerChanged(c: MediaControllerCompat?) {
        queue.isVisible = c?.queue?.isNotEmpty() == true
        updateAccent()
        controlsSignature = null
        bindControls()
    }

    fun bindState(s: PlaybackStateCompat?) {
        state = s
        seek.isEnabled = (s?.actions ?: 0L) and PlaybackStateCompat.ACTION_SEEK_TO != 0L
        seek.thumb?.mutate()?.alpha = if (seek.isEnabled) 255 else 0
        bindControls()
        queue.isVisible = controller()?.queue?.isNotEmpty() == true
        wave.animating = isPlaying && root.isShown
        root.removeCallbacks(ticker)
        updateProgress()
        if (isPlaying) root.postDelayed(ticker, 500)
    }

    fun bindMetadata(m: MediaMetadataCompat?) {
        metadata = m
        updateAccent()
        val desc = m?.description
        val trackKey = desc?.mediaId ?: desc?.title?.toString()
        if (trackKey != lastTrackKey && lastTrackKey != null && root.isVisible) {
            // New track: art and metadata ease in, like Android Auto's playback view.
            art.alpha = 0f; art.scaleX = 0.94f; art.scaleY = 0.94f
            art.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(350).setInterpolator(emphasized).start()
            info.alpha = 0f; info.translationX = 24 * d
            info.animate().alpha(1f).translationX(0f).setDuration(350).setInterpolator(emphasized).start()
        }
        lastTrackKey = trackKey
        title.text = desc?.title
        subtitle.text = desc?.subtitle ?: m?.getString(MediaMetadataCompat.METADATA_KEY_ARTIST)
        val albumText = m?.getString(MediaMetadataCompat.METADATA_KEY_ALBUM)?.takeIf { it.isNotBlank() } ?: desc?.description
        album.text = albumText
        // Android Auto 18 shows title and artist only.
        album.isVisible = false
        explicit.isVisible = m?.getLong(BrowseAdapter.KEY_EXPLICIT) == 1L
        val bitmap = m?.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART)
            ?: m?.getBitmap(MediaMetadataCompat.METADATA_KEY_ART)
            ?: desc?.iconBitmap
        val uri = desc?.iconUri
            ?: m?.getString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI)?.let(android.net.Uri::parse)
            ?: m?.getString(MediaMetadataCompat.METADATA_KEY_ART_URI)?.let(android.net.Uri::parse)
        // Android Auto colours the player from the artwork (Material palette seeded by the art).
        ArtLoader.load(art, bitmap, uri, artLoadSize(), R.drawable.ic_music_note) { b ->
            artSeed = null
            if (b == null) { updateAccent(); return@load }
            val key = trackKey
            MediaAccent.seedFromArt(b) { seed -> if (lastTrackKey == key) { artSeed = seed; updateAccent() } }
        }
        ArtLoader.load(bg, bitmap, uri, res.getDimensionPixelSize(R.dimen.np_art), 0)
        val length = m?.getLong(MediaMetadataCompat.METADATA_KEY_DURATION) ?: 0L
        seek.max = max(0L, length).toInt()
        dur.text = if (length > 0) " / " + formatTime(length) else ""
        // Live streams have no duration: Android Auto drops the progress bar for them.
        seek.isVisible = length > 0
        times.isVisible = length > 0
        updateProgress()
    }

    fun stop() = root.removeCallbacks(ticker)

    // ---------------------------------------------------------------- visibility & motion

    /** The playback view rises over whatever is below it, as in Android Auto. */
    fun setVisible(visible: Boolean) {
        root.animate().cancel()
        val shift = root.height.takeIf { it > 0 }?.let { it * 0.1f } ?: (48 * d)
        wave.animating = visible && isPlaying
        if (visible && (!root.isVisible || root.alpha < 1f)) {
            root.isVisible = true
            root.alpha = 0f
            root.translationY = shift
            root.animate().alpha(1f).translationY(0f).setDuration(320).setInterpolator(emphasized).start()
        } else if (!visible && root.isVisible) {
            overflow.isVisible = false
            root.animate().alpha(0f).translationY(shift).setDuration(200)
                .setInterpolator(PathInterpolator(0.3f, 0f, 0.8f, 0.15f))
                .withEndAction { root.isVisible = false; root.alpha = 1f; root.translationY = 0f }.start()
        }
    }

    /** Closes the overflow row if open; true if it was. */
    fun closeOverflow(): Boolean {
        if (!overflow.isVisible) return false
        toggleOverflow()
        return true
    }

    private fun toggleOverflow() {
        if (overflow.isVisible) {
            overflow.animate().alpha(0f).translationY(-12 * d).setDuration(150).withEndAction { overflow.isVisible = false }.start()
        } else {
            overflow.isVisible = true
            overflow.alpha = 0f
            overflow.translationY = -12 * d
            overflow.animate().alpha(1f).translationY(0f).setDuration(250).setInterpolator(emphasized).start()
        }
    }

    // ---------------------------------------------------------------- progress

    private fun currentPosition(): Long {
        val s = state ?: return 0
        var p = s.position
        if (s.state == PlaybackStateCompat.STATE_PLAYING && s.lastPositionUpdateTime > 0) {
            p += ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
        }
        val length = metadata?.getLong(MediaMetadataCompat.METADATA_KEY_DURATION) ?: 0
        return if (length > 0) p.coerceIn(0, length) else max(0, p)
    }

    private fun updateProgress() {
        if (userSeeking) return
        val p = currentPosition()
        seek.setProgress(p.toInt(), seek.isShown)
        pos.text = formatTime(p)
    }

    // ---------------------------------------------------------------- controls

    /** Seed colour extracted from the current artwork, if any. */
    private var artSeed: Int? = null

    /** Called when [accent] changes (the host tints its now-playing button). */
    var onAccentChanged: (() -> Unit)? = null

    private fun updateAccent() {
        val a = MediaAccent.resolve(ctx, packageName, artSeed, metadata?.bundle)
        if (a.color == accent.color && ready) return
        accent = a
        wave.color = a.light
        playButton?.let { tintPlay(it) }
        onAccentChanged?.invoke()
    }

    /**
     * Android Auto 18's control row: [play] [prev] [next] ... [custom actions]. When the app can't
     * skip and hasn't reserved that slot, the next custom action takes it. More custom actions
     * than fit on the right turn the last one into an overflow button.
     */
    private fun bindControls() {
        val actions = state?.actions ?: 0L
        val extras = controller()?.extras
        val reservePrev = extras.flag(RESERVE_PREV) || extras.flag(RESERVE_PREV_LEGACY)
        val reserveNext = extras.flag(RESERVE_NEXT) || extras.flag(RESERVE_NEXT_LEGACY)
        val customs = ArrayDeque(state?.customActions.orEmpty())

        val prev = when {
            actions and PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS != 0L -> Control.Prev
            reservePrev -> Control.Empty
            else -> customs.removeFirstOrNull()?.let { Control.Custom(it) } ?: Control.Empty
        }
        val next = when {
            actions and PlaybackStateCompat.ACTION_SKIP_TO_NEXT != 0L -> Control.Next
            reserveNext -> Control.Empty
            else -> customs.removeFirstOrNull()?.let { Control.Custom(it) } ?: Control.Empty
        }
        // Room on the right: whatever the play pill and the two skip slots leave.
        val scale = if (compactControls) 0.8f else 1f
        val slot = (res.getDimensionPixelSize(R.dimen.np_slot) + res.getDimensionPixelSize(R.dimen.np_slot_gap)) * scale
        val used = (res.getDimensionPixelSize(R.dimen.np_play_width) * scale) + 2 * slot + 16 * d
        // Portrait: the custom actions get a row of their own, so the whole width is theirs.
        val maxRight = if (portrait) MAX_RIGHT_PORTRAIT else MAX_RIGHT
        val free = if (portrait) controls.width.toFloat() else controls.width - used
        val room = if (controls.width > 0) (free / slot).toInt().coerceIn(0, maxRight) else maxRight
        val right = ArrayList<Control>()
        if (customs.size <= room) {
            customs.forEach { right += Control.Custom(it) }
            customs.clear()
        } else if (room > 0) {
            repeat(room - 1) { right += Control.Custom(customs.removeFirst()) }
            right += Control.Overflow
        }
        overflowActions = customs.toList()
        val slots = listOf(Control.Play, prev, next) + right

        val signature = slots.joinToString { if (it is Control.Custom) "c:${it.action.action}:${it.action.icon}" else it.javaClass.simpleName } +
            "|" + overflowActions.joinToString { "${it.action}:${it.icon}" } + "|$room|$portrait"
        if (signature != controlsSignature) {
            controlsSignature = signature
            controls.removeAllViews()
            actionsRow.removeAllViews()
            playButton = null
            val gap = (res.getDimensionPixelSize(R.dimen.np_slot_gap) * scale).toInt()
            val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
            if (portrait) {
                // Thumb-friendly: [prev] [play] [next] centred at the bottom, custom actions
                // evenly spread on the row above.
                controls.addView(android.widget.Space(ctx), LinearLayout.LayoutParams(0, 1, 1f))
                listOf(prev, Control.Play, next).forEachIndexed { i, c ->
                    controls.addView(slotView(c), LinearLayout.LayoutParams(wrap, wrap).apply { if (i > 0) marginStart = gap * 2 })
                }
                controls.addView(android.widget.Space(ctx), LinearLayout.LayoutParams(0, 1, 1f))
                right.forEach { actionsRow.addView(slotView(it), LinearLayout.LayoutParams(0, wrap, 1f)) }
            } else {
                slots.forEachIndexed { i, c ->
                    if (i == 3) controls.addView(android.widget.Space(ctx), LinearLayout.LayoutParams(0, 1, 1f))
                    controls.addView(slotView(c), LinearLayout.LayoutParams(wrap, wrap).apply { if (i > 0) marginStart = gap })
                }
            }
            actionsRow.isVisible = portrait && right.isNotEmpty()
            bindOverflow()
        }
        val playing = isPlaying
        playButton?.let { b ->
            val before = b.tag as? Boolean
            if (before == null) {
                b.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            } else if (before != playing) {
                // Android Auto morphs the play and pause glyphs into each other.
                val avd = ctx.getDrawable(if (playing) R.drawable.avd_play_to_pause else R.drawable.avd_pause_to_play) as AnimatedVectorDrawable
                b.setImageDrawable(avd)
                avd.start()
            }
            b.tag = playing
            tintPlay(b)
        }
    }

    private fun tintPlay(b: ImageButton) {
        b.backgroundTintList = ColorStateList.valueOf(accent.light)
        b.imageTintList = ColorStateList.valueOf(accent.onLight)
    }

    private fun slotView(slot: Control): View {
        val box = FrameLayout(ctx)
        val scale = if (compactControls) 0.8f else 1f
        val slotSize = (res.getDimensionPixelSize(R.dimen.np_slot) * scale).toInt()
        val playH = (res.getDimensionPixelSize(R.dimen.np_play) * scale).toInt()
        val playW = (res.getDimensionPixelSize(R.dimen.np_play_width) * scale).toInt()
        val t = { controller()?.transportControls }
        val btn: ImageButton? = when (slot) {
            Control.Empty -> null
            Control.Play -> controlButton(R.drawable.ic_pause, R.string.play_pause, playH, play = true) {
                if (isPlaying) t()?.pause() else t()?.play()
            }.also { playButton = it; tintPlay(it) }
            Control.Prev -> controlButton(R.drawable.ic_skip_prev, R.string.previous, slotSize) { t()?.skipToPrevious() }
            Control.Next -> controlButton(R.drawable.ic_skip_next, R.string.next, slotSize) { t()?.skipToNext() }
            Control.Overflow -> controlButton(R.drawable.ic_more, R.string.more_actions, slotSize) { toggleOverflow() }
            is Control.Custom -> customButton(slot.action, slotSize)
        }
        box.minimumHeight = playH
        box.minimumWidth = if (slot == Control.Play) playW else slotSize
        if (btn != null) {
            val lp = if (slot == Control.Play) FrameLayout.LayoutParams(playW, playH, Gravity.CENTER)
            else FrameLayout.LayoutParams(slotSize, slotSize, Gravity.CENTER)
            box.addView(btn, lp)
        }
        return box
    }

    private fun controlButton(icon: Int, desc: Int, size: Int, play: Boolean = false, onClick: () -> Unit) =
        ImageButton(ctx).apply {
            setImageResource(icon)
            contentDescription = ctx.getString(desc)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = if (play) (size * 0.27f).toInt() else (size * 0.22f).toInt()
            setPadding(pad, pad, pad, pad)
            background = ctx.getDrawable(if (play) R.drawable.bg_play_pill else R.drawable.bg_round_button)
            imageTintList = ColorStateList.valueOf(ctx.getColor(R.color.car_text))
            setOnClickListener { onClick() }
        }

    private fun customButton(a: PlaybackStateCompat.CustomAction, size: Int) = ImageButton(ctx).apply {
        contentDescription = a.name
        scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = (size * 0.22f).toInt()
        setPadding(pad, pad, pad, pad)
        background = ctx.getDrawable(R.drawable.bg_round_button)
        setImageDrawable(remoteDrawable(a.icon) ?: ctx.getDrawable(R.drawable.ic_more))
        setOnClickListener { controller()?.transportControls?.sendCustomAction(a, a.extras) }
    }

    private fun bindOverflow() {
        overflow.removeAllViews()
        val size = res.getDimensionPixelSize(R.dimen.custom_action)
        for (a in overflowActions) {
            overflow.addView(customButton(a, size).apply {
                setOnClickListener {
                    controller()?.transportControls?.sendCustomAction(a, a.extras)
                    toggleOverflow()
                }
            }, LinearLayout.LayoutParams(size, size).apply { marginStart = size / 8; marginEnd = size / 8 })
        }
        if (overflowActions.isEmpty()) overflow.isVisible = false
    }

    private fun remoteDrawable(resId: Int): Drawable? = try {
        val r = remoteRes ?: ctx.packageManager.getResourcesForApplication(packageName).also { remoteRes = it }
        r.getDrawable(resId, null)?.mutate()?.apply { setTint(0xFFFFFFFF.toInt()) }
    } catch (_: Exception) {
        null
    }

    private fun Bundle?.flag(key: String) = this?.getBoolean(key, false) == true || number(key) == 1L

    companion object {
        /** Custom actions on the right of the control row (AA 18 shows four with YT Music). */
        private const val MAX_RIGHT = 4
        /** Portrait: the actions row spans the width, so one more fits. */
        private const val MAX_RIGHT_PORTRAIT = 5
        private const val RESERVE_PREV = "android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_PREVIOUS"
        private const val RESERVE_NEXT = "android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_NEXT"
        private const val RESERVE_PREV_LEGACY = "com.google.android.gms.car.media.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_PREVIOUS"
        private const val RESERVE_NEXT_LEGACY = "com.google.android.gms.car.media.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_NEXT"

        fun formatTime(ms: Long): String {
            val s = ms / 1000
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }
    }
}
