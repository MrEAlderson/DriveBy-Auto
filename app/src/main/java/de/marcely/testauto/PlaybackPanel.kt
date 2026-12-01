package de.marcely.testauto

import android.content.Context
import android.content.pm.PackageManager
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
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import de.marcely.testauto.BrowseAdapter.Companion.number
import kotlin.math.abs
import kotlin.math.max

/**
 * Android Auto 18's playback view (layout `view_now_playing`), driven by a media session: blurred
 * art backdrop, metadata, progress bar, and the control row (accent play pill, skip buttons,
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
    /** Hosted for a Car App Library app: Android Auto then draws the flat progress bar. */
    private val templated: Boolean = false,
) {
    interface Callbacks {
        fun onSourceClicked()
        fun onBrowseClicked()
        fun onQueueClicked()
        /** Whether swiping the view down may close it now. */
        fun canSwipeClose(): Boolean
        /** Whether dragging the view down leaves it, whoever handles that; null while it can't be told. */
        fun dragsDown(): Boolean? = canSwipeClose()
        /** Swiped down far enough: close it ([setVisible] carries on from there). */
        fun onSwipeClosed()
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
    private var appLabel: CharSequence = ""
    // The header icon's state: declared up here because init already binds it.
    private var launcherIcon: Bitmap? = null
    private var attribution: Drawable? = null
    private var logoKnown = false
    private var appIconShown = false
    /** Not [root]'s own post: for templated apps it isn't attached until first shown. */
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val d = res.displayMetrics.density
    private val emphasized = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)

    private val bg: BackdropView = root.findViewById(R.id.np_bg)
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
    private val headerTitle: TextView = root.findViewById(R.id.np_header_title)
    private val headerActions: LinearLayout = root.findViewById(R.id.np_header_actions)
    private val progress = MediaProgressDrawable(d, if (templated) MediaProgressDrawable.Style.FLAT else MediaProgressDrawable.Style.WAVY)
    private val controls: LinearLayout = root.findViewById(R.id.np_controls)
    private val overflow: LinearLayout = root.findViewById(R.id.np_overflow)
    private val topBar: View = root.findViewById(R.id.np_top_bar)
    private val bannerHost: FrameLayout = root.findViewById(R.id.np_banner)
    private val body: FrameLayout = root.findViewById(R.id.np_body)
    private val column: LinearLayout = root.findViewById(R.id.np_column)
    private val seekRow: LinearLayout = root.findViewById(R.id.np_seek_row)
    private val actionsRow: LinearLayout = root.findViewById(R.id.np_actions)
    /** The quick buttons (the app's custom actions) on screen, by their place in the order. */
    private val quickViews = java.util.TreeMap<Int, View>()
    /** The actions in those places, and the whole order behind them ([QuickButtons]). */
    private var quickActions: List<PlaybackStateCompat.CustomAction> = emptyList()
    private var arrangement: QuickButtons.Arrangement? = null
    private val quickDrag = QuickButtonDrag(body, { quickViews.values.toList() },
        onStart = {
            overflow.removeCallbacks(idleClose)
            // The places in the menu are places to drag to as well.
            if (overflowActions.isNotEmpty() && !overflow.isVisible) toggleOverflow()
        },
        onMoved = ::moveQuickButton,
        onEnd = {
            if (overflow.isVisible) closeOverflowWhenIdle()
            // What the app changed meanwhile was held back.
            bindControls()
        })
    /** Closes the menu once it has been left alone; a finger still on it counts as using it. */
    private val idleClose: Runnable = Runnable {
        if ((0 until overflow.childCount).any { overflow.getChildAt(it).isPressed }) closeOverflowWhenIdle()
        else closeOverflow()
    }
    /** The settings can reset or reorder the buttons while the view is up. Held weakly there. */
    private val quickListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == packageName || key == null) main.post { if (ready) bindControls() }
    }
    private var portrait = false

    var state: PlaybackStateCompat? = null
        private set
    var metadata: MediaMetadataCompat? = null
        private set
    private var userSeeking = false
    /** The session's extras as last told: asking for them is a call into the media app. */
    private var sessionExtras: Bundle? = null
    /** The names of the app's icons by id, null where there is none. */
    private val iconNames = HashMap<Int, String?>()
    @Volatile private var remoteRes: Resources? = null
    private var controlsSignature: String? = null
    private var playButton: ImageButton? = null
    private var overflowActions: List<PlaybackStateCompat.CustomAction> = emptyList()
    private var lastTrackKey: String? = null
    private var ready = false
    /** Whether the back button is the downward arrow's; null to have it shaped anew. */
    private var backDragsDown: Boolean? = null
    /** Narrow (portrait) layouts shrink the control row. */
    private var compactControls = false

    /** The app's accent: play pill, progress bar, and the host's now-playing button. */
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
        // The text block's height changes with the title's line count.
        info.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (t != ot || b != ob || r - l != or - ol) body.post { fitArt() } }
        bindApp(label, appIcon)
        hideStubbyTitle()
        keepBackArrow()
        // Follows its row, also when the screen turns while the menu is open.
        beforeDraw(overflow) { if (overflow.isVisible) placeOverflow() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bg.setRenderEffect(RenderEffect.createBlurEffect(80f, 80f, Shader.TileMode.CLAMP))
        }
        seek.progressDrawable = progress
        progress.color = accent.light
        setupArtSwipe()
        QuickButtons.preferences(ctx).registerOnSharedPreferenceChangeListener(quickListener)
        (root as SwipeDismissLayout).apply {
            canDismiss = callbacks::canSwipeClose
            // Closing is animated from wherever the drag left it ([setVisible]).
            onDismiss = callbacks::onSwipeClosed
        }
        // Re-plan the custom action slots when the row's width changes (rotation, split screen).
        controls.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) root.post { controlsSignature = null; bindControls() }
        }
        // The source switcher can be turned off in the settings.
        CarRail.bindAppButton(root.findViewById(R.id.np_source), res.getDimensionPixelSize(R.dimen.np_app_icon)) {
            callbacks.onSourceClicked()
        }
        root.findViewById<View>(R.id.np_browse).setOnClickListener { callbacks.onBrowseClicked() }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) pos.text = formatTime(p.toLong())
            }
            override fun onStartTrackingTouch(sb: SeekBar) { userSeeking = true }
            override fun onStopTrackingTouch(sb: SeekBar) {
                userSeeking = false
                val transport = controller()?.transportControls ?: return
                // Held there until the app says it has got there: until then it still reports
                // the old position, and the bar would jump back to that.
                seekTarget = sb.progress.toLong()
                soughtAt = SystemClock.elapsedRealtime()
                transport.seekTo(sb.progress.toLong())
                updateProgress()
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
        topBar.setPaddingRelative(topBar.paddingStart, 0, res.getDimensionPixelSize(R.dimen.np_bar_end), 0)
        val touch = res.getDimensionPixelSize(R.dimen.touch)
        val source = root.findViewById<View>(R.id.np_source)
        for (button in listOf(source, root.findViewById(R.id.np_browse))) {
            button.layoutParams = button.layoutParams.apply { width = touch; height = touch }
        }
        backDragsDown = null
        val controlsGap = res.getDimensionPixelSize(R.dimen.np_controls_gap)
        for (row in listOf(actionsRow, controls)) {
            row.layoutParams = (row.layoutParams as LinearLayout.LayoutParams).apply { topMargin = controlsGap }
        }
        source.layoutParams = (source.layoutParams as LinearLayout.LayoutParams).apply { marginStart = res.getDimensionPixelSize(R.dimen.np_player_source_margin) }
        headerTitle.layoutParams = (headerTitle.layoutParams as LinearLayout.LayoutParams).apply { marginStart = res.getDimensionPixelSize(R.dimen.np_header_title_margin) }
        headerTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.np_title_text))
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.np_title_text))
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.np_subtitle_text))
        pos.setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.np_time_text))
        dur.setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.np_time_text))
        val side = res.getDimensionPixelSize(R.dimen.np_side)
        column.setPadding(side, column.paddingTop, if (portrait) side else res.getDimensionPixelSize(R.dimen.np_art_margin_end),
            res.getDimensionPixelSize(R.dimen.np_bottom))

        val artSize = res.getDimensionPixelSize(R.dimen.np_art)
        art.layoutParams = (art.layoutParams as FrameLayout.LayoutParams).apply {
            // Sized and placed by fitArt once the body is laid out.
            width = artSize
            height = artSize
            gravity = if (portrait) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.TOP or Gravity.END
            marginEnd = if (portrait) 0 else res.getDimensionPixelSize(R.dimen.np_art_margin_end)
            topMargin = (14 * d).toInt()
        }
        // Text and progress stay clear of the art in landscape.
        info.layoutParams = (info.layoutParams as LinearLayout.LayoutParams).apply {
            marginStart = 0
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
        // Portrait: a short title keeps the room of a long one, so nothing moves between tracks.
        // (It sits at the bottom of that room, next to the artist.)
        arrangeText(endMargin = 0, minLines = if (portrait) 2 else 0, maxLines = 2)
        title.gravity = if (portrait) Gravity.BOTTOM else Gravity.TOP
        // Likewise the actions row, whether or not the track has custom actions.
        actionsRow.minimumHeight = if (portrait) res.getDimensionPixelSize(R.dimen.np_slot) else 0
        body.post { fitArt() }
        // The centred portrait row fits full-size buttons down to very narrow screens.
        compactControls = portrait && CarScale.widthDp(ctx) < 360
        if (ready) quickDrag.finish(drop = false)
        controlsSignature = null
        boundQueue = null
        if (ready) bindHeaderActions()
        if (ready) bindControls() // during setup the session isn't connected yet
    }

    private fun fitArt() {
        if (body.width == 0 || info.height == 0) return
        if (portrait) fitPortraitArt() else fitLandscapeArt()
    }

    /** Landscape: the art reaches from the top down to where the progress bar (its thumb) ends. */
    private fun fitLandscapeArt() {
        val top = (14 * d).toInt()
        val barBottom = column.top + info.top + seekRow.top + seek.top + seek.height / 2 + (12 * d).toInt()
        // The text beside it keeps at least half the width.
        val size = minOf(barBottom - top, body.width / 2).coerceAtLeast((96 * d).toInt())
        val lp = art.layoutParams as FrameLayout.LayoutParams
        val margin = (barBottom - size).coerceAtLeast(0)
        val textEnd = size + (24 * d).toInt()
        val infoLp = info.layoutParams as LinearLayout.LayoutParams
        if (infoLp.marginEnd != textEnd) {
            infoLp.marginEnd = textEnd
            info.layoutParams = infoLp
        }
        if (lp.width == size && lp.topMargin == margin) return
        lp.width = size
        lp.height = size
        lp.topMargin = margin
        art.layoutParams = lp
    }

    /**
     * Portrait: the art takes as much of the space above the text as it can (up to most of the
     * width between the side margins) and is centred in it, instead of a fixed size with a gap
     * below. On a squat screen (a split-screen pane) that space leaves it only a small picture or
     * none: there it stands beside title and artist, and the progress bar keeps the full width.
     */
    private fun fitPortraitArt() {
        if (seekRow.height == 0) return
        val top = (14 * d).toInt()
        val side = res.getDimensionPixelSize(R.dimen.np_side)
        val maxW = body.width - 2 * side
        // The column sits on the bottom edge, so the progress bar stays put however the text wraps.
        val barTop = column.top + info.top + seekRow.top
        // What title and artist need stacked, where the title always has two lines. Not read off
        // the current layout, which differs beside the art: the choice must not depend on itself.
        val textHeight = seekRow.top - title.height + 2 * title.lineHeight
        val free = barTop - textHeight - top - (20 * d).toInt()
        val stacked = minOf((maxW * PORTRAIT_ART).toInt(), free)
        // Beside the text: down to just above the progress bar, leaving the text a readable width.
        val gap = (20 * d).toInt()
        val beside = minOf(barTop - top - (8 * d).toInt(), (maxW * PORTRAIT_ART_BESIDE).toInt(),
            maxW - gap - (BESIDE_TEXT_MIN * d).toInt())
        if (stacked < maxW * PORTRAIT_ART_STACKED_MIN && beside >= 96 * d && beside > stacked) {
            insetText(0)
            arrangeText(endMargin = beside + gap, minLines = 2, maxLines = if (barTop - top >= textHeight + title.lineHeight) 3 else 2)
            placeArt(beside, top + (barTop - (8 * d).toInt() - top - beside) / 2, Gravity.TOP or Gravity.END, side)
            return
        }
        // No room for it either way: better none than over the title.
        val size = stacked.let { if (it < 64 * d) 0 else it }
        // Title and progress bar line up with the art. (The title always has two lines here, so
        // the width doesn't change its height, nor with it the room for the art.)
        arrangeText(endMargin = 0, minLines = 2, maxLines = 2)
        insetText(if (size == 0) 0 else (maxW - size).coerceAtLeast(0) / 2)
        placeArt(size, top + ((free - size) / 2).coerceAtLeast(0), Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0)
    }

    private fun placeArt(size: Int, topMargin: Int, gravity: Int, endMargin: Int) {
        val lp = art.layoutParams as FrameLayout.LayoutParams
        if (lp.width == size && lp.topMargin == topMargin && lp.gravity == gravity && lp.marginEnd == endMargin) return
        lp.width = size
        lp.height = size
        lp.topMargin = topMargin
        lp.gravity = gravity
        lp.marginEnd = endMargin
        art.layoutParams = lp
    }

    /** Title and artist, without the progress bar: [endMargin] keeps them clear of art beside them. */
    private fun arrangeText(endMargin: Int, minLines: Int, maxLines: Int) {
        if (title.minLines != minLines) title.minLines = minLines
        if (title.maxLines != maxLines) title.maxLines = maxLines
        for (view in listOf(title, subtitle.parent as View)) {
            val lp = view.layoutParams as LinearLayout.LayoutParams
            if (lp.marginEnd == endMargin) continue
            lp.marginEnd = endMargin
            view.layoutParams = lp
        }
    }

    private fun insetText(inset: Int) {
        val lp = info.layoutParams as LinearLayout.LayoutParams
        if (lp.marginStart == inset && lp.marginEnd == inset) return
        lp.marginStart = inset
        lp.marginEnd = inset
        info.layoutParams = lp
    }

    /** -1: swiped left (to the next track), 1: right (to the previous one). */
    private var swipeDirection = 0
    private var swipeValidUntil = 0L
    private var artLeaving = false
    /** No other track came of the swipe (e.g. "previous" restarted this one): the cover returns. */
    private val returnArt = Runnable { settleArt() }

    private fun settleArt() {
        art.animate().translationX(0f).alpha(1f).scaleX(1f).scaleY(1f).setDuration(250).setInterpolator(emphasized)
            .withEndAction { art.translationZ = 0f }.start()
    }

    /** The cover follows a sideways drag; let go far enough (or flung) it skips, where the app allows it. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupArtSwipe() {
        val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var offset = 0f
        var dragging = false
        var velocity: VelocityTracker? = null

        fun allowed(direction: Float): Boolean {
            val needed = if (direction < 0) PlaybackStateCompat.ACTION_SKIP_TO_NEXT else PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
            return (state?.actions ?: 0L) and needed != 0L && controller() != null
        }
        // In screen coordinates: the view moves under the finger.
        fun track(e: MotionEvent) {
            val copy = MotionEvent.obtain(e)
            copy.setLocation(e.rawX, e.rawY)
            velocity?.addMovement(copy)
            copy.recycle()
        }

        art.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (artLeaving) return@setOnTouchListener false
                    downX = e.rawX
                    downY = e.rawY
                    offset = 0f
                    dragging = false
                    velocity?.recycle()
                    velocity = VelocityTracker.obtain()
                    track(e)
                }
                MotionEvent.ACTION_MOVE -> {
                    track(e)
                    val dx = e.rawX - downX
                    if (!dragging && abs(dx) > slop && abs(dx) > abs(e.rawY - downY)) {
                        dragging = true
                        downX = e.rawX
                        // A sideways drag is the cover's: swiping the view closed is off for it.
                        view.parent.requestDisallowInterceptTouchEvent(true)
                        art.removeCallbacks(returnArt)
                        resetArt()
                        // Over the texts it passes, not under them.
                        art.translationZ = d
                    }
                    if (dragging) {
                        val moved = e.rawX - downX
                        // Where it can't skip, it only gives a little.
                        offset = if (allowed(moved)) moved else moved * 0.2f
                        art.translationX = offset
                        art.alpha = 1f - 0.4f * (abs(offset) / max(1, art.width)).coerceAtMost(1f)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        track(e)
                        velocity?.computeCurrentVelocity(1000)
                        val speed = velocity?.xVelocity ?: 0f
                        val fast = abs(speed) > 600 * d
                        val along = speed * offset > 0
                        val far = abs(offset) > art.width * SWIPE_SHARE
                        // Flicking back always cancels.
                        val skip = e.actionMasked == MotionEvent.ACTION_UP && allowed(offset) &&
                            (if (fast) along && (far || abs(offset) > 32 * d) else far)
                        if (skip) skipBySwipe(if (offset < 0) -1 else 1) else settleArt()
                    }
                    dragging = false
                    velocity?.recycle()
                    velocity = null
                }
            }
            true
        }
    }

    private fun skipBySwipe(direction: Int) {
        artLeaving = true
        art.animate().translationX(direction * art.width * 0.7f).alpha(0f).setDuration(140)
            .setInterpolator(android.view.animation.LinearInterpolator())
            .withEndAction {
                artLeaving = false
                swipeDirection = direction
                swipeValidUntil = SystemClock.uptimeMillis() + SWIPE_VALID_MS
                art.postDelayed(returnArt, ART_RETURN_MS)
                val t = controller()?.transportControls
                if (direction < 0) t?.skipToNext() else t?.skipToPrevious()
            }.start()
    }

    /** Decode size for the art: portrait art can be nearly as wide as the screen. */
    private fun artLoadSize(): Int {
        val base = res.getDimensionPixelSize(R.dimen.np_art)
        val cfg = res.configuration
        return maxOf(base, ((if (portrait) cfg.screenWidthDp else cfg.screenHeightDp) * d).toInt())
    }

    /** What a templated app's `MediaPlaybackTemplate` asks for. */
    class TemplateSpec(
        val title: CharSequence?,
        val actions: List<HeaderAction>,
        val accent: Int?,
        val cap: MediaProgressDrawable.Cap,
        /** A card of the app's own, shown below the top bar. */
        val banner: View? = null,
    )

    /** Set while a playback template is shown: its header and style replace the defaults. */
    var template: TemplateSpec? = null
        set(v) {
            field = v
            headerTitle.text = v?.title
            bindTitleClick()
            bannerHost.removeAllViews()
            v?.banner?.let { bannerHost.addView(it) }
            bannerHost.isVisible = v?.banner != null
            progress.cap = v?.cap ?: MediaProgressDrawable.Cap.DEFAULT
            boundQueue = null
            bindHeaderActions()
            updateAccent()
        }

    /** Shapes the back button ([BackArrow]) for how the view is left now. */
    private fun keepBackArrow() {
        val button: ImageButton = root.findViewById(R.id.np_browse)
        beforeDraw(button) {
            val down = callbacks.dragsDown()
            if (down != null && down != backDragsDown) {
                backDragsDown = down
                BackArrow.shape(button, down, padding = (11 * d).toInt())
            }
        }
    }

    /** Runs [check] before each frame [view] is drawn in. */
    private fun beforeDraw(view: View, check: () -> Unit) {
        val listener = android.view.ViewTreeObserver.OnPreDrawListener {
            check()
            true
        }
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = v.viewTreeObserver.addOnPreDrawListener(listener)
            override fun onViewDetachedFromWindow(v: View) = v.viewTreeObserver.removeOnPreDrawListener(listener)
        })
        if (view.isAttachedToWindow) view.viewTreeObserver.addOnPreDrawListener(listener)
    }

    /**
     * The title beside the logo is left out where the header's buttons leave it so little room
     * that only a few letters and the "…" would show. A short title that fits stays.
     */
    private fun hideStubbyTitle() {
        // Before drawing: new text in a view of the same width brings no layout pass.
        beforeDraw(headerTitle) {
            val layout = headerTitle.layout
            if (layout != null && layout.lineCount > 0) {
                val cut = layout.getEllipsisCount(0) > 0
                val stubby = cut && headerTitle.text.take(layout.getEllipsisStart(0)).trim().length <= STUBBY_TITLE
                // Invisible, not gone: the buttons stay where they are, and it keeps being measured.
                val visibility = if (stubby) View.INVISIBLE else View.VISIBLE
                if (headerTitle.visibility != visibility) headerTitle.visibility = visibility
            }
        }
    }

    /** A title that is the app's name opens the app switcher, like its icon. */
    private fun bindTitleClick() {
        if (CarRail.Settings.switcherHere(ctx) && headerTitle.text.toString() == appLabel.toString()) {
            headerTitle.setOnClickListener { callbacks.onSourceClicked() }
        } else {
            headerTitle.setOnClickListener(null)
            headerTitle.isClickable = false
        }
    }

    /** Whether our own "Queue" button is currently in the header; null forces a rebuild. */
    private var boundQueue: Boolean? = null

    private fun bindHeaderActions() {
        val t = template
        val hasQueue = t == null && queue.isNotEmpty()
        if (hasQueue == boundQueue) return
        boundQueue = hasQueue
        headerActions.removeAllViews()
        val actions = t?.actions ?: if (!hasQueue) emptyList() else listOf(
            HeaderAction(ctx.getString(R.string.queue), { it.setImageResource(R.drawable.ic_queue); it.imageTintList = ColorStateList.valueOf(ctx.getColor(R.color.np_text)) }) {
                callbacks.onQueueClicked()
            })
        // Portrait headers have no room for several labelled buttons next to the title.
        val iconsOnly = portrait && actions.size > 1
        actions.forEachIndexed { i, a ->
            headerActions.addView(a.createView(ctx, iconsOnly).apply {
                if (i > 0) (layoutParams as LinearLayout.LayoutParams).marginStart = ((if (portrait) 8 else 16) * d).toInt()
            })
        }
    }

    /** The header's app icon: the app's monochrome logo if it has one, unless its launcher icon was changed. */
    fun bindApp(label: CharSequence, icon: Bitmap?) {
        appLabel = label
        launcherIcon = icon
        root.findViewById<View>(R.id.np_app_icon).contentDescription = label
        showAppIcon(arrived = false)
        // The logo is a picture of the app's: loaded off the main thread.
        ArtLoader.picture {
            val logo = attributionIcon()
            main.post {
                val arrived = !logoKnown || (logo == null && launcherIcon == null)
                logoKnown = true
                attribution = logo
                showAppIcon(arrived)
            }
        }
    }

    private fun showAppIcon(arrived: Boolean) {
        val logo = attribution
        root.findViewById<SquareImageView>(R.id.np_app_icon).apply {
            circle = logo == null
            scaleType = if (logo == null) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
            val size = res.getDimensionPixelSize(if (logo == null) R.dimen.np_app_icon else R.dimen.np_attribution_icon)
            layoutParams = layoutParams.apply { width = size; height = size }
            val picture = logo ?: launcherIcon?.let { android.graphics.drawable.BitmapDrawable(res, it) }
            // Which of the two it is isn't known yet.
            if (!logoKnown || picture == null) {
                if (!appIconShown) setImageDrawable(SkeletonDrawable())
                return
            }
            if (arrived && !appIconShown) ArtLoader.fadeIn(this, picture, fromSkeleton = true) else setImageDrawable(picture)
            appIconShown = true
        }
    }

    /** The app's monochrome logo (`androidx.car.app.TintableAttributionIcon`), tinted white as in Android Auto. */
    private fun attributionIcon(): Drawable? = if (AppIdentity.hasCustomIcon(ctx, packageName)) null else try {
        val app = ctx.packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
        val id = app.metaData?.getInt(META_ATTRIBUTION_ICON, 0) ?: 0
        if (id == 0) null
        else ctx.packageManager.getResourcesForApplication(app).getDrawable(id, null)?.mutate()?.apply { setTint(0xFFFFFFFF.toInt()) }
    } catch (_: Exception) {
        null
    }

    val isVisible: Boolean get() = root.isVisible

    val isPlaying: Boolean
        get() = state?.state == PlaybackStateCompat.STATE_PLAYING ||
            state?.state == PlaybackStateCompat.STATE_BUFFERING ||
            state?.state == PlaybackStateCompat.STATE_CONNECTING

    val hasMedia: Boolean get() = metadata != null && state != null && state?.state != PlaybackStateCompat.STATE_NONE

    // ---------------------------------------------------------------- session updates

    fun onControllerChanged(c: MediaControllerCompat?) {
        sessionExtras = c?.extras
        refreshQueue()
        bindHeaderActions()
        updateAccent()
        controlsSignature = null
        bindControls()
    }

    fun onExtrasChanged(extras: Bundle?) {
        sessionExtras = extras
        bindControls()
    }

    /** The session's queue as last fetched. */
    var queue: List<MediaSessionCompat.QueueItem> = emptyList()
        private set
    var queueTitle: CharSequence? = null
        private set
    /** Called when [queue] has been fetched. */
    var onQueueLoaded: (() -> Unit)? = null
    private var queueSession: Any? = null
    /** The sessions being asked for their queue: each only once at a time. */
    private val queueReads = HashSet<Any>()
    /** The queue changed while it was being read. */
    private var queueOutdated = false

    /** Fetches the queue off the main thread: long ones take a while to come over. */
    fun refreshQueue() {
        val c = controller()
        val session: Any? = c?.sessionToken
        if (session != queueSession) {
            queueSession = session
            queueOutdated = false
            queue = emptyList()
            queueTitle = null
        }
        if (c == null || session == null) return
        // An app that doesn't answer would otherwise tie up one more thread with every change.
        if (!queueReads.add(session)) {
            queueOutdated = true
            return
        }
        queueReader.execute {
            val items = try { c.queue.orEmpty() } catch (_: Exception) { emptyList() }
            val title = try { c.queueTitle } catch (_: Exception) { null }
            main.post {
                queueReads.remove(session)
                if (session != queueSession) return@post
                queue = items
                queueTitle = title
                bindHeaderActions()
                onQueueLoaded?.invoke()
                if (queueOutdated) {
                    queueOutdated = false
                    refreshQueue()
                }
            }
        }
    }

    fun bindState(s: PlaybackStateCompat?) {
        state = s
        seek.isEnabled = (s?.actions ?: 0L) and PlaybackStateCompat.ACTION_SEEK_TO != 0L
        seek.thumb?.mutate()?.alpha = if (seek.isEnabled) 255 else 0
        bindControls()
        bindHeaderActions()
        root.removeCallbacks(ticker)
        updateProgress()
        if (isPlaying) root.postDelayed(ticker, 500)
    }

    fun bindMetadata(m: MediaMetadataCompat?) {
        metadata = m
        updateAccent()
        val desc = m?.description
        val trackKey = desc?.mediaId ?: desc?.title?.toString()
        if (trackKey != lastTrackKey) {
            if (lastTrackKey != null) animateTrackChange()
            seekTarget = null
            artShown = false
        }
        lastTrackKey = trackKey
        title.text = desc?.title
        subtitle.text = desc?.subtitle ?: m?.getString(MediaMetadataCompat.METADATA_KEY_ARTIST)
        val albumText = m?.getString(MediaMetadataCompat.METADATA_KEY_ALBUM)?.takeIf { it.isNotBlank() } ?: desc?.description
        album.text = albumText
        // Android Auto 18 shows title and artist only.
        album.isVisible = false
        explicit.isVisible = m?.getLong(BrowseAdapter.KEY_EXPLICIT) == 1L
        val bitmaps = listOfNotNull(
            m?.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART),
            m?.getBitmap(MediaMetadataCompat.METADATA_KEY_ART),
            desc?.iconBitmap)
        // Apps send a picture of a music note while the cover is on its way: not shown.
        val bitmap = bitmaps.firstOrNull { !ArtLoader.isStandIn(it) }
        val uris = listOfNotNull(
            desc?.iconUri,
            m?.getString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI)?.takeIf { it.isNotBlank() }?.let(android.net.Uri::parse),
            m?.getString(MediaMetadataCompat.METADATA_KEY_ART_URI)?.takeIf { it.isNotBlank() }?.let(android.net.Uri::parse))
        // A drawable out of the app itself is never a track's cover.
        val uri = uris.firstOrNull { !it.scheme.equals(android.content.ContentResolver.SCHEME_ANDROID_RESOURCE, true) }
        // Off unless asked for: `adb shell setprop log.tag.PlaybackArt DEBUG`.
        if (android.util.Log.isLoggable(ART_TAG, android.util.Log.DEBUG)) {
            android.util.Log.d(ART_TAG, "bitmaps=" +
                bitmaps.map { "${it.width}x${it.height}" + if (ArtLoader.isStandIn(it)) " stand-in" else "" } + " uris=$uris")
        }
        // Apps often publish a track before its picture; an update without one doesn't take it away again.
        if (bitmap != null || uri != null || !artShown) {
            // Android Auto colours the player from the artwork (Material palette seeded by the art).
            ArtLoader.load(art, bitmap, uri, artLoadSize(), ArtLoader.SKELETON, ArtLoader::isStandIn) { b ->
                // Only told once the picture is there: until then the previous one stays behind.
                bg.show(b)
                artSeed = null
                if (b == null) { updateAccent(); return@load }
                artShown = true
                val key = lastTrackKey
                MediaAccent.seedFromArt(b) { seed -> if (lastTrackKey == key) { artSeed = seed; updateAccent() } }
            }        }
        val length = m?.getLong(MediaMetadataCompat.METADATA_KEY_DURATION) ?: 0L
        seek.max = max(0L, length).toInt()
        dur.text = if (length > 0) " / " + formatTime(length) else ""
        // Live streams have no duration: Android Auto drops the progress bar for them.
        // Hidden, but keeping their room: nothing else moves.
        seek.isInvisible = length <= 0
        times.isInvisible = length <= 0
        updateProgress()
    }

    /** The current track's picture is showing. */
    private var artShown = false

    /**
     * After a swipe the new track's cover and texts come in from the side the swipe leads to.
     * Otherwise (buttons, the next track starting) the texts just change and the cover eases in.
     */
    private fun animateTrackChange() {
        val direction = if (SystemClock.uptimeMillis() < swipeValidUntil) swipeDirection else 0
        swipeValidUntil = 0
        art.removeCallbacks(returnArt)
        info.animate().cancel()
        info.alpha = 1f
        info.translationX = 0f
        if (!root.isVisible) {
            if (!artLeaving) resetArt()
            return
        }
        if (direction != 0) {
            info.alpha = 0f
            info.translationX = -direction * 48 * d
            info.animate().alpha(1f).translationX(0f).setDuration(350).setInterpolator(emphasized).start()
        }
        // A cover still on its way out finishes that first: its end sends the skip.
        if (artLeaving) return
        resetArt()
        art.alpha = 0f
        if (direction != 0) {
            art.translationX = -direction * art.width * 0.35f
        } else {
            art.scaleX = 0.94f
            art.scaleY = 0.94f
        }
        art.animate().alpha(1f).translationX(0f).scaleX(1f).scaleY(1f).setDuration(350).setInterpolator(emphasized).start()
    }

    private fun resetArt() {
        art.animate().cancel()
        art.alpha = 1f
        art.translationX = 0f
        art.translationZ = 0f
        art.scaleX = 1f
        art.scaleY = 1f
    }

    fun stop() = root.removeCallbacks(ticker)

    // ---------------------------------------------------------------- visibility & motion

    /** The playback view rises over whatever is below it, as in Android Auto. */
    fun setVisible(visible: Boolean) {
        root.animate().cancel()
        val sheet = CarMotion.Sheet.PLAYER
        // Before its first layout it has no height to take a share of.
        val height = root.height.takeIf { it > 0 } ?: (480 * d).toInt()
        if (visible && (!root.isVisible || root.alpha < 1f || root.translationY != 0f)) {
            root.isVisible = true
            CarMotion.sheetIn(root, sheet, height)
        } else if (!visible && root.isVisible) {
            overflow.isVisible = false
            // Already dragged down: leave through the bottom instead of sinking a little.
            val end = if (root.translationY > 0f) height.toFloat() else height * sheet.shift
            CarMotion.sheetOut(root, sheet, height, to = end) {
                root.isVisible = false
                root.alpha = 1f
                root.translationY = 0f
            }
        }
    }

    /** Puts the menu just above the row its button is in, at the end the other buttons keep to. */
    private fun placeOverflow() {
        val row = if (portrait) actionsRow else controls
        if (body.height == 0 || row.height == 0) return
        val bottom = body.height - (column.top + row.top) + (8 * d).toInt()
        val end = column.paddingEnd
        val lp = overflow.layoutParams as FrameLayout.LayoutParams
        if (lp.bottomMargin == bottom && lp.marginEnd == end) return
        lp.bottomMargin = bottom
        lp.marginEnd = end
        overflow.layoutParams = lp
    }

    /** Closes the overflow row if open; true if it was. */
    fun closeOverflow(): Boolean {
        if (!overflow.isVisible) return false
        toggleOverflow()
        return true
    }

    /** After something was done in the menu: it stays for more, and goes if nothing follows. */
    private fun closeOverflowWhenIdle() {
        overflow.removeCallbacks(idleClose)
        overflow.postDelayed(idleClose, OVERFLOW_IDLE_MS)
    }

    private fun toggleOverflow() {
        overflow.removeCallbacks(idleClose)
        if (overflow.isVisible) {
            overflow.animate().alpha(0f).translationY(12 * d).setDuration(150).withEndAction { overflow.isVisible = false }.start()
        } else {
            // Before it shows: it must not be seen moving into place.
            placeOverflow()
            overflow.isVisible = true
            overflow.alpha = 0f
            overflow.translationY = 12 * d
            overflow.animate().alpha(1f).translationY(0f).setDuration(250).setInterpolator(emphasized).start()
        }
    }

    // ---------------------------------------------------------------- progress

    /** Where the user sought to, and when, while the app hasn't caught up; null otherwise. */
    private var seekTarget: Long? = null
    private var soughtAt = 0L

    private fun currentPosition(): Long {
        val s = state ?: return 0
        val now = SystemClock.elapsedRealtime()
        val playing = s.state == PlaybackStateCompat.STATE_PLAYING
        var p = s.position
        if (playing && s.lastPositionUpdateTime > 0) {
            p += ((now - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
        }
        seekTarget?.let { target ->
            // Where it should be by now if the seek went through.
            val expected = target + if (playing) ((now - soughtAt) * s.playbackSpeed).toLong() else 0L
            // The app is there, or it has had long enough: its word counts again.
            if (abs(p - expected) < SEEK_TOLERANCE_MS || now - soughtAt > SEEK_PATIENCE_MS) seekTarget = null
            else p = expected
        }
        val length = metadata?.getLong(MediaMetadataCompat.METADATA_KEY_DURATION) ?: 0
        return if (length > 0) p.coerceIn(0, length) else max(0, p)
    }

    private fun updateProgress() {
        if (userSeeking) return
        val p = currentPosition()
        seek.setProgress(p.toInt(), false)
        pos.text = formatTime(p)
    }

    // ---------------------------------------------------------------- controls

    /** Seed colour extracted from the current artwork, if any. */
    private var artSeed: Int? = null

    /** Called when [accent] changes (the host tints its now-playing button). */
    var onAccentChanged: (() -> Unit)? = null

    private fun updateAccent() {
        val a = MediaAccent.resolve(ctx, packageName, template?.accent, artSeed, metadata?.bundle)
        if (a == accent && ready) return
        accent = a
        progress.color = a.light
        playButton?.let { tintPlay(it) }
        onAccentChanged?.invoke()
    }

    /**
     * Android Auto 18's control row: [play] [prev] [next] ... [custom actions]. When the app can't
     * skip and hasn't reserved that slot, the next custom action takes it. More custom actions
     * than fit on the right turn the last one into an overflow button.
     */
    private fun bindControls() {
        // The button under the finger must stay: built again once it is let go.
        if (quickDrag.isDragging) return
        val actions = state?.actions ?: 0L
        val extras = sessionExtras
        val reservePrev = extras.flag(RESERVE_PREV) || extras.flag(RESERVE_PREV_LEGACY)
        val reserveNext = extras.flag(RESERVE_NEXT) || extras.flag(RESERVE_NEXT_LEGACY)
        quickActions = arrangedActions()
        val customs = ArrayDeque(quickActions)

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
            quickViews.clear()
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
            actionsRow.visibility = when {
                !portrait -> View.GONE
                right.isEmpty() -> View.INVISIBLE
                else -> View.VISIBLE
            }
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

    /** The app's custom actions in the user's order, where one was made. */
    private fun arrangedActions(): List<PlaybackStateCompat.CustomAction> {
        arrangement = null
        val actions = state?.customActions.orEmpty()
        if (actions.isEmpty()) return actions
        val saved = QuickButtons.load(ctx, packageName) ?: return actions
        val arranged = QuickButtons.arrange(saved, actions.map(::offered))
        arrangement = arranged
        // A toggled or new button belongs to the order from now on.
        if (arranged.buttons != saved) QuickButtons.save(ctx, packageName, arranged.buttons)
        return arranged.offered.map(actions::get)
    }

    private fun offered(a: PlaybackStateCompat.CustomAction) =
        QuickButtons.Offered(a.action, a.name.toString(), a.icon, iconName(a.icon))

    private fun iconName(id: Int): String? {
        if (!iconNames.containsKey(id)) iconNames[id] = try {
            appResources().getResourceName(id)
        } catch (_: Exception) {
            null
        }
        return iconNames[id]
    }

    private fun appResources(): Resources =
        remoteRes ?: ctx.packageManager.getResourcesForApplication(packageName).also { remoteRes = it }

    /** The button in place [from] was dragged to place [to]. */
    private fun moveQuickButton(from: Int, to: Int) {
        // Without a saved order yet, the app's own is what is on screen.
        val arranged = arrangement
            ?: QuickButtons.arrange(emptyList(), state?.customActions.orEmpty().map(::offered))
        val a = arranged.places.getOrNull(from) ?: return
        val b = arranged.places.getOrNull(to) ?: return
        val buttons = QuickButtons.move(arranged.buttons, a, b)
        if (QuickButtons.isAppOrder(buttons)) QuickButtons.reset(ctx, packageName)
        else QuickButtons.save(ctx, packageName, buttons)
    }

    private fun tintPlay(b: ImageButton) {
        b.backgroundTintList = ColorStateList.valueOf(accent.light)
        b.imageTintList = ColorStateList.valueOf(accent.onLight)
    }

    private fun slotView(slot: Control): View {
        val box = FrameLayout(ctx)
        box.clipChildren = false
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
            Control.Prev -> controlButton(R.drawable.ic_skip_prev, R.string.previous, slotSize) {
                swipeValidUntil = 0
                t()?.skipToPrevious()
            }
            Control.Next -> controlButton(R.drawable.ic_skip_next, R.string.next, slotSize) {
                swipeValidUntil = 0
                t()?.skipToNext()
            }
            Control.Overflow -> controlButton(R.drawable.ic_more, R.string.more_actions, slotSize) { toggleOverflow() }
            is Control.Custom -> customButton(slot.action, slotSize)
        }
        // Portrait keeps the custom actions' own row only as tall as they are.
        box.minimumHeight = if (portrait && slot != Control.Play) slotSize else playH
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
            val pad = if (play) (size * 0.2f).toInt() else (size * 0.18f).toInt()
            setPadding(pad, pad, pad, pad)
            background = ctx.getDrawable(if (play) R.drawable.bg_play_pill else R.drawable.bg_round_button)
            imageTintList = ColorStateList.valueOf(ctx.getColor(R.color.np_text))
            setOnClickListener { onClick() }
        }

    private fun customButton(a: PlaybackStateCompat.CustomAction, size: Int) = ImageButton(ctx).apply {
        contentDescription = a.name
        scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = (size * 0.18f).toInt()
        setPadding(pad, pad, pad, pad)
        background = ctx.getDrawable(R.drawable.bg_round_button)
        bindActionIcon(this, a.icon)
        setOnClickListener { controller()?.transportControls?.sendCustomAction(a, a.extras) }
        quickViews[quickActions.indexOfFirst { it === a }] = this
        quickDrag.attach(this)
    }

    private fun bindOverflow() {
        overflow.removeAllViews()
        val size = res.getDimensionPixelSize(R.dimen.custom_action)
        for (a in overflowActions) {
            overflow.addView(customButton(a, size).apply {
                setOnClickListener {
                    controller()?.transportControls?.sendCustomAction(a, a.extras)
                    closeOverflowWhenIdle()
                }
            }, LinearLayout.LayoutParams(size, size).apply { marginStart = size / 8; marginEnd = size / 8 })
        }
        if (overflowActions.isEmpty()) overflow.isVisible = false
    }

    private val actionIcons = HashMap<Int, Drawable.ConstantState>()

    /** A custom action's icon is the media app's: loaded off the main thread, then faded in. */
    private fun bindActionIcon(button: ImageButton, resId: Int) {
        actionIcons[resId]?.let { button.setImageDrawable(it.newDrawable(res)); return }
        ArtLoader.picture {
            val icon = remoteDrawable(resId)
            main.post {
                icon?.constantState?.let { actionIcons[resId] = it }
                ArtLoader.fadeIn(button, icon ?: ctx.getDrawable(R.drawable.ic_more)!!, fromSkeleton = false)
            }
        }
    }

    private fun remoteDrawable(resId: Int): Drawable? = try {
        appResources().getDrawable(resId, null)?.mutate()?.apply { setTint(ctx.getColor(R.color.np_text)) }
    } catch (_: Exception) {
        null
    }

    private fun Bundle?.flag(key: String) = this?.getBoolean(key, false) == true || number(key) == 1L

    companion object {
        /** An app that doesn't answer holds up its own thread only. */
        private val queueReader = java.util.concurrent.Executors.newCachedThreadPool { r ->
            Thread(r, "queue-reader").apply { isDaemon = true }
        }
        private const val ART_TAG = "PlaybackArt"
        /** A cut-off header title showing no more letters than this is hidden. */
        private const val STUBBY_TITLE = 5
        /** Portrait: the share of the width the cover takes at most. */
        private const val PORTRAIT_ART = 0.86f
        /** Portrait: a stacked cover smaller than this share of the width goes beside the text. */
        private const val PORTRAIT_ART_STACKED_MIN = 0.5f
        /** Beside the text: the share of the width the cover takes at most. */
        private const val PORTRAIT_ART_BESIDE = 0.5f
        /** Beside the cover: the width in dp the title keeps at least. */
        private const val BESIDE_TEXT_MIN = 150
        /** Dragged beyond this share of its width the cover skips when let go. */
        private const val SWIPE_SHARE = 0.3f
        /** How long after a swipe a track change still counts as the swipe's doing. */
        private const val SWIPE_VALID_MS = 4000L
        /** How close the app's position must come to count as having sought. */
        private const val SEEK_TOLERANCE_MS = 2500L
        /** The longest the sought position is shown over what the app reports. */
        private const val SEEK_PATIENCE_MS = 4000L
        /** How long the quick buttons' menu stays after it was last used. */
        private const val OVERFLOW_IDLE_MS = 2000L
        /** How long the swiped-away cover waits for the next track before it returns. */
        private const val ART_RETURN_MS = 900L
        /** Custom actions on the right of the control row (AA 18 shows four with YT Music). */
        private const val MAX_RIGHT = 4
        /** Portrait: as many large buttons as fit the width of a narrow phone. */
        private const val MAX_RIGHT_PORTRAIT = 4
        private const val META_ATTRIBUTION_ICON = "androidx.car.app.TintableAttributionIcon"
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
