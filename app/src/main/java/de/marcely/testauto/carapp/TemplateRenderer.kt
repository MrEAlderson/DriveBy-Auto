@file:SuppressLint("RestrictedApi")

package de.marcely.testauto.carapp

import androidx.car.app.navigation.model.Step
import androidx.core.graphics.ColorUtils
import android.text.style.ForegroundColorSpan
import android.text.Spanned
import android.text.SpannableStringBuilder
import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import de.marcely.testauto.ui.LoadingRows
import android.widget.RadioButton
import android.widget.ScrollView
import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.car.app.OnDoneCallback
import androidx.car.app.annotations.ExperimentalCarApi
import androidx.car.app.media.model.MediaPlaybackTemplate
import androidx.car.app.model.BannerSection
import androidx.car.app.model.Chip
import androidx.car.app.model.ChipSection
import androidx.car.app.model.CondensedItem
import androidx.car.app.model.CondensedSection
import androidx.car.app.model.SpotlightSection
import androidx.car.app.model.GridSection
import androidx.car.app.model.RowSection
import androidx.car.app.model.Section
import androidx.car.app.model.SectionedItemTemplate
import androidx.car.app.serialization.Bundleable
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import de.marcely.testauto.media.EqualizerView
import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Badge
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Banner
import androidx.car.app.model.BannerElement
import androidx.car.app.model.CarText
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.Header
import androidx.car.app.model.Item
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.LongMessageTemplate
import androidx.car.app.model.MessageTemplate
import de.marcely.testauto.ui.BackArrow
import de.marcely.testauto.ui.CarScale
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.PlaceListMapTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.StrokeCap
import androidx.car.app.model.TabTemplate
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import androidx.car.app.model.signin.InputSignInMethod
import androidx.car.app.model.signin.PinSignInMethod
import androidx.car.app.model.signin.ProviderSignInMethod
import androidx.car.app.model.signin.QRCodeSignInMethod
import androidx.car.app.model.signin.SignInTemplate
import androidx.car.app.navigation.model.MapTemplate
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.PlaceListNavigationTemplate
import de.marcely.testauto.carapp.map.PhoneLocation
import de.marcely.testauto.carapp.map.PlaceMapView
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.TravelEstimate
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import androidx.appcompat.widget.SwitchCompat
import de.marcely.testauto.ui.CarMotion
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.ui.CarSearch
import de.marcely.testauto.ui.CarTabs
import de.marcely.testauto.media.MediaAccent
import de.marcely.testauto.ui.HeaderAction
import de.marcely.testauto.media.MediaProgressDrawable
import de.marcely.testauto.media.PlaybackPanel
import de.marcely.testauto.R
import de.marcely.testauto.ui.SquareImageView
import kotlin.math.max
import java.util.WeakHashMap

/**
 * Turns Car App Library templates into Android Auto-looking views: header bar with back / app
 * icon, title and action strip; rows with image, texts, toggles and decorations; grids; panes;
 * centered messages; search; tabs; sign-in; and map templates as cards over the app's surface.
 */
class TemplateRenderer(
    private val activity: AppCompatActivity,
    /** Render again after changing it. */
    var appIcon: Bitmap?,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        /** Standard back: the host asks the app to pop its screen. */
        fun onBack()
        fun done(): OnDoneCallback
        fun openConversation(item: ConversationItem)
        fun openUrl(url: String)
        /** Android Auto's playback view for templated media apps (null if none yet). */
        fun playbackView(template: PlaybackPanel.TemplateSpec): View?
        /** The standard "now playing" action: show the playback view. */
        fun showPlayback()
        /** A tap on the tab [contentId]; [tellApp] reports it to the app. */
        fun selectTab(contentId: String, tellApp: () -> Unit)
        /** A tap on the tab [contentId] from inside a folder. */
        fun leaveFolder(contentId: String, tellApp: () -> Unit)
        /** What a tap on a header title does: something only for the app's own name. */
        fun titleClick(title: CharSequence): (() -> Unit)?
        /** The app's icon was tapped: show the app switcher. */
        fun openSwitcher()
        val appLabel: CharSequence
        /** The search bar's behaviour, shared by every car screen. */
        val search: CarSearch
        /** Whether the app's media session has something to show / is playing. */
        fun hasMedia(): Boolean
        fun isPlaying(): Boolean
        /** A map wants to know where the phone is and may not yet: ask the user. */
        fun needLocation()
        /** Whether the app says it is guiding the driver somewhere. */
        fun isNavigating(): Boolean
        fun stopNavigation()
        /** The buttons over the map on [page] came, went or moved. */
        fun mapCoverChanged(page: View)
    }

    /** How long the buttons over a place list's map stay: it outlives the screen's redraws. */
    val mapButtons = FadingStrip.Timer()

    private val ctx = activity
    private val dp = ctx.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val text2 = ctx.getColor(R.color.car_text2)
    private val sectionViews = SectionViews(ctx, { appIcon }) { click -> sendToApp { click.sendClick(callbacks.done()) } }

    /** Map-style templates draw the app's own surface behind their cards. */
    fun usesSurface(t: Template) = t is NavigationTemplate || t is MapTemplate || t is MapWithContentTemplate ||
        t is PlaceListNavigationTemplate || t is RoutePreviewNavigationTemplate

    fun isMapTemplate(t: Template) = usesSurface(t) || t is PlaceListMapTemplate

    /** Renders [t]; a screen this host can't draw shows a message instead of crashing. */
    /** @param within for a folder: the tab screen it was opened from, whose bars stay around it. */
    /** Whether the screen being rendered can be dragged down to leave: its back arrow says so. */
    var dragsDown = false

    fun render(t: Template, within: TabTemplate? = null): View = try {
        whenBuilt { renderOrThrow(t).let { if (within == null) it else inFolder(it, t, within) } }
    } catch (e: Exception) {
        android.util.Log.w("TemplateRenderer", "can't render ${t.javaClass.simpleName}", e)
        centeredText(ctx.getString(R.string.cal_render_failed, t.javaClass.simpleName, e.javaClass.simpleName))
    }

    /** Parts of a screen that are still on their way. */
    private class Building {
        var waiting = 0
        var ready: (() -> Unit)? = null

        fun arrived() {
            if (--waiting == 0) done()
        }

        /** Runs [ready], once. It holds the screens it was waiting to exchange: let go of here. */
        fun done() {
            val then = ready
            ready = null
            then?.invoke()
        }
    }

    private var building: Building? = null

    /**
     * Buttons of the playback view's top bar, while a screen opened from it is drawn: apps repeat
     * them there, though they are what led there (or lie a swipe away).
     */
    var playerActions: List<Action> = emptyList()

    /** The same button: it reads and looks the same. */
    private fun isPlayerAction(a: Action) = a.type == Action.TYPE_CUSTOM && playerActions.any {
        it.type == a.type && it.title?.toString() == a.title?.toString() && it.icon == a.icon
    }

    private fun buildingOf(view: View) = view.getTag(R.id.tag_building) as? Building

    private fun whenBuilt(build: () -> View): View {
        val outer = building
        val own = outer ?: Building()
        building = own
        return try {
            build().also { if (outer == null && own.waiting > 0) it.setTag(R.id.tag_building, own) }
        } finally {
            building = outer
        }
    }

    /** True while [view] (as [render] returned it) still has rows to come. */
    fun isIncomplete(view: View) = (buildingOf(view)?.waiting ?: 0) > 0

    /** Runs [action] when nothing of [view] is missing any more. */
    fun onComplete(view: View, action: () -> Unit) {
        val pending = buildingOf(view)
        if (pending == null || pending.waiting <= 0) action() else pending.ready = action
    }

    /** What [onComplete] was to run for [view] isn't wanted any more. */
    fun stopWaiting(view: View) {
        buildingOf(view)?.ready = null
    }

    /** Templates drawn as a card over a map get a small header instead of the full-width one. */
    private var compactHeaders = false

    private fun renderOrThrow(t: Template): View {
        val outer = compactHeaders
        compactHeaders = outer || isMapTemplate(t)
        try {
            return build(t)
        } finally {
            compactHeaders = outer
        }
    }

    private fun build(t: Template): View = when (t) {
        is ListTemplate -> list(t)
        is GridTemplate -> grid(t)
        is PaneTemplate -> pane(t)
        is MessageTemplate -> message(t)
        is LongMessageTemplate -> longMessage(t)
        is SearchTemplate -> search(t)
        is TabTemplate -> tabs(t)
        is SignInTemplate -> signIn(t)
        is SectionedItemTemplate -> sectioned(t)
        is MediaPlaybackTemplate -> mediaPlayback(t)
        is NavigationTemplate, is MapWithContentTemplate, is MapTemplate, is PlaceListNavigationTemplate,
        is RoutePreviewNavigationTemplate -> mapPage(t)
        is PlaceListMapTemplate -> placeList(t)
        else -> unsupported(t)
    }

    // ---------------------------------------------------------------- templates

    private fun list(t: ListTemplate): View = page(header(t.header, t.title, t.headerAction, t.actionStrip)) {
        if (t.isLoading) return@page spinner()
        val rows = LazyRows()
        val single = t.singleList
        if (single != null) {
            rows.add(listEntries(single))
        } else {
            for (section in t.sectionedLists) {
                rows.add(listOf(entry { sectionHeader(CarModel.text(ctx, section.header)) }) + listEntries(section.itemList))
            }
        }
        withFabs(lazyList(rows), t.actions)
    }

    /** The parts of a page over the app's own map that stay while one screen follows another. */
    private class MapPage(
        val slot: FrameLayout, val card: MorphingCard, val estimate: FrameLayout,
        val strip: FadingStrip, val mapStrip: FadingStrip,
    ) {
        /** What the card holds, as far as a change of it is worth being seen. */
        var entries: Any? = null
    }

    /** What a screen over the map puts into the card. */
    private class CardContent(
        val view: View?,
        val entries: Any?,
        /** The card takes all the room it may, else only as much as it holds needs. */
        val fill: Boolean = false,
        /** Held upright, the card lies along the top, not the bottom. */
        val atTop: Boolean = false,
        /** In dp, where the card is at the side. */
        val width: Int = LIST_CARD_WIDTH,
    )

    private fun mapPage(t: Template): View {
        val overlay = FrameLayout(ctx)
        val card = MorphingCard(ctx).apply {
            background = ctx.getDrawable(R.drawable.bg_place_card)
            clipToOutline = true
        }
        val slot = FrameLayout(ctx).apply { addView(card) }
        overlay.addView(slot, FrameLayout.LayoutParams(0, 0))
        val estimate = FrameLayout(ctx)
        val margin = px(CARD_MARGIN)
        overlay.addView(estimate,
            FrameLayout.LayoutParams(if (isPortrait()) -1 else px(NAV_CARD_WIDTH), -2, Gravity.BOTTOM or Gravity.START)
                .apply { setMargins(margin, 0, if (isPortrait()) margin else 0, margin) })
        val (strip, side) = addStrips(overlay)
        val page = MapPage(slot, card, estimate, strip, side)
        overlay.setTag(R.id.tag_place_page, page)
        fillMapPage(overlay, page, t)
        return overlay
    }

    /**
     * Brings the page over the map that [view] shows up to date with [t], which may be another
     * screen: the card changes, and of the buttons only those that differ. False if [view] is no
     * such page, or can't take [t]: it is then rendered anew.
     */
    fun updateMapPage(view: View, t: Template): Boolean {
        val page = view.getTag(R.id.tag_place_page) as? MapPage ?: return false
        if (!usesSurface(t)) return false
        return updateInPlace("the page over the map") { fillMapPage(view as FrameLayout, page, t) }
    }

    private fun fillMapPage(overlay: FrameLayout, page: MapPage, t: Template) {
        val content = cardContent(t)
        val view = content.view
        showSlot(page.slot, view != null)
        if (view != null) {
            placeCard(page, content)
            view.layoutParams = FrameLayout.LayoutParams(-1, if (content.fill) -1 else -2)
            // Its floating buttons are the page's: the card may still show what came before.
            overlay.setTag(R.id.fabs, view.getTag(R.id.fabs))
            view.setTag(R.id.fabs, null)
            page.card.show(view, fade = page.entries != null && page.entries != content.entries)
        } else overlay.setTag(R.id.fabs, null)
        page.entries = content.entries

        showEstimate(page.estimate, (t as? NavigationTemplate)?.destinationTravelEstimate)

        val (strip, mapStrip) = when (t) {
            is NavigationTemplate -> t.actionStrip to t.mapActionStrip
            is MapWithContentTemplate -> t.actionStrip to t.mapController?.mapActionStrip
            is MapTemplate -> t.actionStrip to t.mapController?.mapActionStrip
            is PlaceListNavigationTemplate -> t.actionStrip to t.mapActionStrip
            is RoutePreviewNavigationTemplate -> t.actionStrip to t.mapActionStrip
            else -> null to null
        }
        placeStrip(page.strip, strip)
        placeStrip(page.mapStrip, mapStrip)
    }

    /**
     * Fades the card's place in or out. On its way out it keeps what it holds, and counts as
     * gone already (it is disabled): the map has its room back.
     */
    private fun showSlot(slot: FrameLayout, show: Boolean) {
        val there = slot.isVisible && slot.isEnabled
        if (show == there) return
        slot.animate().cancel()
        slot.isEnabled = show
        // A page being drawn for the first time comes in as a whole.
        if (!slot.isAttachedToWindow) {
            slot.isVisible = show
            slot.alpha = 1f
            return
        }
        if (show) {
            // Back before it was gone: from where it is.
            if (!slot.isVisible) slot.alpha = 0f
            slot.isVisible = true
            slot.animate().alpha(1f).setDuration(CARD_FADE_MS).withLayer().withEndAction(null).start()
        } else {
            slot.animate().alpha(0f).setDuration(CARD_FADE_MS).withLayer()
                .withEndAction { slot.isVisible = false }.start()
        }
    }

    /** A card at the start side; held upright, one along the bottom (or top) edge. */
    private fun placeCard(page: MapPage, content: CardContent) {
        val upright = isPortrait()
        val low = upright && !content.atTop
        val margin = px(CARD_MARGIN)
        page.slot.layoutParams = FrameLayout.LayoutParams(
            if (upright) -1 else px(content.width) + margin,
            if (low) (CarScale.heightPx(ctx) * 0.45f).toInt() + margin else -1,
            if (low) Gravity.BOTTOM else Gravity.TOP or Gravity.START,
        )
        page.slot.setPadding(margin, if (low) 0 else margin, if (upright) margin else 0, margin)
        page.slot.clipToPadding = false
        page.card.layoutParams = FrameLayout.LayoutParams(-1, if (content.fill) -1 else -2,
            if (low) Gravity.BOTTOM else Gravity.TOP)
    }

    private fun cardContent(t: Template): CardContent = when (t) {
        is NavigationTemplate -> navigationContent(t)
        is MapWithContentTemplate -> when (val content = t.contentTemplate) {
            is NavigationTemplate -> CardContent(null, null)
            is ListTemplate -> {
                val lists = content.singleList?.let(::listOf) ?: content.sectionedLists.map { it.itemList }
                val view = listCard(content.header, content.title, content.headerAction, content.actionStrip,
                    content.isLoading, content.singleList,
                    if (content.singleList == null) content.sectionedLists.map { it.header to it.itemList } else emptyList())
                CardContent(withFabs(view, content.actions),
                    listEntriesKey((content.header?.title ?: content.title), content.isLoading, lists))
            }
            else -> CardContent(render(content), listOf(content.javaClass, titleOf(content)?.toString()), fill = true)
        }
        is PlaceListNavigationTemplate -> {
            val list = if (t.isLoading) null else t.itemList
            CardContent(listCard(t.header, t.title, t.headerAction, null, t.isLoading, list),
                listEntriesKey((t.header?.title ?: t.title), t.isLoading, listOfNotNull(list)))
        }
        is RoutePreviewNavigationTemplate -> {
            val list = if (t.isLoading) null else t.itemList
            val go = t.navigateAction?.let { actionButtons(listOf(it), center = false) }
            CardContent(listCard(t.header, t.title, t.headerAction, null, t.isLoading, list, footer = go),
                listEntriesKey((t.header?.title ?: t.title), t.isLoading, listOfNotNull(list)))
        }
        is MapTemplate -> {
            val pane = t.pane
            val view = column().apply {
                header(t.header, null, null, null)?.let { addView(it) }
                pane?.let { addView(paneBody(it, compact = true), lp(-1, 0, 1f)) }
                t.itemList?.let { addView(itemList(it), lp(-1, -2)) }
            }
            CardContent(view, listOf(MapTemplate::class.java, t.header?.title?.toString()), fill = pane != null)
        }
        else -> CardContent(null, null)
    }

    /** Rows whose distances or switches moved are the same entries: those don't fade. */
    private fun listEntriesKey(title: CarText?, loading: Boolean, lists: List<ItemList>) = listOf(loading,
        title?.toString(), if (loading) null else lists.map { l -> l.items.map { (it as? Row)?.title?.toString() } })

    /** A list in the card beside a map, with the parts of a place list's card. */
    private fun listCard(
        header: Header?, title: CarText?, headerAction: Action?, strip: ActionStrip?, loading: Boolean,
        single: ItemList?, sections: List<Pair<CarText, ItemList>> = emptyList(), footer: View? = null,
    ): View = column().apply {
        val card = PlaceCard(ctx)
        val ends = (header?.endHeaderActions ?: strip?.actions.orEmpty()).filterNot(::isPlayerAction)
        addCardHeader(this, card, header?.startHeaderAction ?: headerAction,
            CarModel.text(ctx, header?.title ?: title), ends.map { actionView(it, toolbar = true) })
        if (loading) {
            addView(spinner(), lp(-1, px(PLACE_LOADING_HEIGHT)))
        } else {
            val body = single?.let { cardRows(card, it) } ?: column().apply {
                for ((name, list) in sections) {
                    addView(sectionHeader(CarModel.text(ctx, name)))
                    addView(cardRows(card, list), lp(-1, -2))
                }
            }
            // Only as tall as its rows; where they don't fit, they give way and scroll.
            addView(scroll(body), lp(-1, -2, 1f))
        }
        footer?.let { addView(it, lp(-1, -2)) }
    }

    private fun addCardHeader(
        into: LinearLayout, card: PlaceCard, action: Action?, title: CharSequence?, ends: List<View> = emptyList(),
    ) {
        val start = action?.let {
            headerActionView(it).also { v ->
                if (it.type == Action.TYPE_BACK && v is ImageButton) {
                    v.setPadding(px(11), px(11), px(11), px(11))
                    BackArrow.shape(v, dragsDown, px(11))
                }
            }
        }
        if (start == null && title == null && ends.isEmpty()) return
        into.addView(card.header(start, title, ends), lp(-1, px(PlaceCard.HEADER_HEIGHT)))
        into.addView(card.divider(), lp(-1, px(1)))
    }

    /** The parts of a place list's page that stay while the app sends new versions of it. */
    private class PlacePage(val card: MorphingCard, val strip: FadingStrip, val coveredLeft: Int, val coveredBottom: Int) {
        var map: PlaceMapView? = null
        /** What the card holds, as far as a change of it is worth being seen. */
        var entries: Any? = null
        /** The rows on screen, by their place in the list; null until the list now there has told. */
        var onScreen: Set<Int>? = null
        /** Which of the lists drawn is the latest. */
        var drawing = 0
    }

    private fun placeList(t: PlaceListMapTemplate): View {
        val box = MorphingCard(ctx)
        val overlay = placeOverlay(box)
        val strip = addStrips(overlay).first
        // Held upright the card lies along the bottom, else at the left.
        val upright = isPortrait()
        val page = PlacePage(box, strip, coveredLeft = if (upright) 0 else px(412),
            coveredBottom = if (upright) (CarScale.heightPx(ctx) * 0.45f).toInt() + px(12) else 0)
        overlay.setTag(R.id.tag_place_page, page)
        fillPlacePage(overlay, page, t)
        return overlay
    }

    /**
     * Brings the place list [view] shows up to date with [t], leaving the map and the card where
     * they are. False if [view] is no place list, or can't take [t]: it is then rendered anew.
     */
    fun updatePlaceList(view: View, t: PlaceListMapTemplate): Boolean {
        val page = view.getTag(R.id.tag_place_page) as? PlacePage ?: return false
        return updateInPlace("the place list") { fillPlacePage(view as FrameLayout, page, t) }
    }

    private fun updateInPlace(what: String, fill: () -> Unit): Boolean {
        val compact = compactHeaders
        val whole = complete
        compactHeaders = true
        // All rows at once: the card needs to know how tall it is going to be.
        complete = true
        return try {
            fill()
            true
        } catch (e: Exception) {
            android.util.Log.w("TemplateRenderer", "can't update $what", e)
            false
        } finally {
            compactHeaders = compact
            complete = whole
        }
    }

    private fun fillPlacePage(overlay: FrameLayout, page: PlacePage, t: PlaceListMapTemplate) {
        val title = CarModel.text(ctx, t.title)
        // Rows whose distances or prices moved are the same entries: those don't fade.
        val entries = listOf(t.isLoading, title?.toString(), t.headerAction?.type,
            if (t.isLoading) null else t.itemList?.items.orEmpty().map { (it as? Row)?.title?.toString() })
        // Other entries: which of those are on screen is still to be seen.
        if (page.entries != entries) page.onScreen = null
        val content = placeContent(t, title)
        watchRows(page, content)
        page.card.show(content, fade = page.entries != null && page.entries != entries)
        page.entries = entries
        placeStrip(page.strip, t.actionStrip)
        placeMap(overlay, page, t)
    }

    /** Tells the map which of the rows in [content] can be seen, as it is laid out and scrolled. */
    private fun watchRows(page: PlacePage, content: View) {
        val drawing = ++page.drawing
        val scroll = content.findViewWithTag<View>(SCROLL_TAG) as? ScrollView ?: return
        val rows = scroll.getChildAt(0) as ViewGroup
        var due = false
        val look = Runnable {
            due = false
            if (drawing != page.drawing || !scroll.isAttachedToWindow || scroll.height == 0) return@Runnable
            val top = scroll.scrollY
            val bottom = top + scroll.height
            // A row counts once enough of it shows to tell which place it is.
            val seen = (0 until rows.childCount).filterTo(HashSet()) { i ->
                val row = rows.getChildAt(i)
                row.height > 0 && minOf(row.bottom, bottom) - maxOf(row.top, top) >= row.height * ROW_SEEN_SHARE
            }
            page.onScreen = seen
            page.map?.showRows(seen)
        }
        // While scrolling the map follows at intervals.
        scroll.setOnScrollChangeListener { _, _, _, _, _ ->
            if (!due) {
                due = true
                scroll.postDelayed(look, ROWS_SCROLL_MS)
            }
        }
        // While the card grows or fills up, only where it ends up counts.
        val laidOut = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            scroll.removeCallbacks(look)
            due = true
            scroll.postDelayed(look, ROWS_SETTLE_MS)
        }
        scroll.addOnLayoutChangeListener(laidOut)
        rows.addOnLayoutChangeListener(laidOut)
    }

    private fun placeContent(t: PlaceListMapTemplate, title: CharSequence?): View {
        val card = PlaceCard(ctx)
        return column().apply {
            addCardHeader(this, card, t.headerAction, title)
            // Only as tall as its rows; where they don't fit, they give way and scroll.
            if (t.isLoading) addView(spinner(), lp(-1, px(PLACE_LOADING_HEIGHT)))
            else addView(scroll(t.itemList?.let { cardRows(card, it) } ?: card.rows()), lp(-1, -2, 1f))
        }
    }

    private fun placeMap(overlay: FrameLayout, page: PlacePage, t: PlaceListMapTemplate) {
        val listed = if (t.isLoading) null else t.itemList?.items.orEmpty().filterIsInstance<Row>().let { rows ->
            val numbers = PlaceMapView.numbers(rows)
            rows.mapIndexedNotNull { i, row -> row.metadata?.place?.let { PlaceMapView.Listed(i, it, row.image, numbers[i]) } }
        }
        // A list still loading says nothing about its places: what the map shows stays.
        if (listed == null && page.map != null) return
        val anchor = t.anchor
        if ((t.isCurrentLocationEnabled || anchor?.let(PlaceMapView::point) == null) &&
            !PhoneLocation.allowed(ctx)
        ) callbacks.needLocation()
        val map = page.map ?: PlaceMapView(ctx, page.coveredLeft, page.coveredBottom)
        val known = map.show(anchor, listed.orEmpty(), page.onScreen, PhoneLocation.last(ctx), t.isCurrentLocationEnabled)
        if (known && page.map == null) {
            page.map = map
            // Under the card and the buttons.
            overlay.addView(map, 0, FrameLayout.LayoutParams(-1, -1))
        }
    }

    /** Buttons over a map: apart from each other, as solid as AA's floating ones. */
    private fun placeStrip(into: FadingStrip, strip: ActionStrip?) {
        // As Android Auto on a touch screen: the map is dragged, and needs no button to pan.
        val actions = strip?.actions.orEmpty().filter { it.type != Action.TYPE_PAN }
        val buttons = actions.map { a ->
            val v = actionView(a, toolbar = true, floating = true)
            if (v is ImageButton) {
                v.background = ctx.getDrawable(R.drawable.bg_place_button)
                v.setPadding(px(13), px(13), px(13), px(13))
                // A colour of the app's own choosing stays.
                if (a.icon?.tint == null) v.imageTintList = ColorStateList.valueOf(ctx.getColor(R.color.car_fab_icon))
            } else if (v is MaterialButton) {
                // A button with a title: the same panel and edge.
                v.backgroundTintList = ColorStateList.valueOf(panelColor())
                v.strokeColor = ColorStateList.valueOf(ctx.getColor(R.color.car_place_edge))
                v.strokeWidth = (1.5f * dp).toInt()
                v.setTextColor(ctx.getColor(R.color.np_text))
                v.textSize = STEP_SP
                v.minWidth = px(92)
                v.minimumWidth = px(92)
                v.setPadding(px(22), 0, px(22), 0)
            }
            v.layoutParams = lp(if (v is MaterialButton) -2 else px(MAP_BUTTON), px(MAP_BUTTON))
            v
        }
        into.setButtons(actions.mapIndexed { i, a ->
            val looks = listOf(a.type, a.title?.toString(), CarModel.looks(a.icon), a.isEnabled, a.flags,
                a.backgroundColor?.toString())
            FadingStrip.Button(buttons[i], looks) { actionClick(a) }
        })
    }

    private fun panelColor(): Int {
        val value = TypedValue()
        ctx.theme.resolveAttribute(R.attr.carPanelColor, value, true)
        return value.data
    }

    private fun cardRows(card: PlaceCard, list: ItemList): LinearLayout {
        val col = card.rows()
        val rows = list.items.filterIsInstance<Row>()
        if (rows.isEmpty()) {
            col.addView(emptyText(CarModel.text(ctx, list.noItemsMessage)))
            return col
        }
        val numbers = PlaceMapView.numbers(rows)
        addProgressively(col, rows, FIRST_ROWS) { i, r -> cardRow(card, r, list, i, numbers[i]) }
        notifyVisible(list, rows.size)
        return col
    }

    private fun cardRow(card: PlaceCard, r: Row, list: ItemList, index: Int, number: Int?): View {
        val selectable = list.onSelectedDelegate != null
        val choice = list.onSelectedDelegate?.let { choice(it, list.selectedIndex) }
        val radio = choice?.radio(index)
        val toggle = r.toggle?.let(::switch)
        val trailing = buildList<View> {
            if (r.numericDecoration != Row.NO_DECORATION) add(countBadge(r.numericDecoration))
            r.actions.forEach { add(actionView(it, toolbar = true)) }
            r.endImage?.let { image ->
                add(ImageView(ctx).apply { CarModel.icon(this, image, appIcon); layoutParams = lp(px(32), px(32)) })
            }
            toggle?.let { add(it) }
        }
        val v = card.row(r, appIcon, trailing, leading = radio, number = number)
        val click = r.onClickDelegate
        when {
            selectable -> v.setOnClickListener {
                choice!!.select(index)
                sendToApp { list.onSelectedDelegate!!.sendSelected(index, callbacks.done()) }
            }
            click != null -> v.setOnClickListener { sendToApp { click.sendClick(callbacks.done()) } }
            toggle != null -> v.setOnClickListener { toggle.toggle() }
        }
        if (!r.isEnabled) { v.alpha = 0.4f; v.isEnabled = false; v.setOnClickListener(null) }
        if (!v.hasOnClickListeners()) v.background = null
        return v
    }

    private fun radioButton(checked: Boolean) = RadioButton(ctx).apply {
        isChecked = checked
        isClickable = false
        buttonTintList = ColorStateList.valueOf(ctx.getColor(R.color.car_accent))
    }

    /**
     * What is picked in one group of radio rows. The host moves the dot itself: apps are only told
     * of the pick, and need not send the screen again.
     */
    private inner class Choice(private var selected: Int) {
        private val buttons = WeakHashMap<RadioButton, Int>()

        fun radio(index: Int) = radioButton(index == selected).also { buttons[it] = index }

        fun select(index: Int) {
            selected = index
            buttons.forEach { (button, i) -> button.isChecked = i == index }
        }
    }

    /** By what tells the group apart, so that the pick lasts when the same screen is drawn anew. */
    private val choices = WeakHashMap<Any, Choice>()

    private fun choice(group: Any, initial: Int) = choices.getOrPut(group) { Choice(initial) }

    private fun switch(toggle: Toggle) = SwitchCompat(ctx).apply {
        isChecked = toggle.isChecked
        isEnabled = toggle.isEnabled
        setOnCheckedChangeListener { _, checked ->
            sendToApp { toggle.onCheckedChangeDelegate.sendCheckedChange(checked, callbacks.done()) }
        }
    }

    private fun countBadge(count: Int) = textView(count.toString(), 14f, 0xFF202124.toInt()).apply {
        background = ctx.getDrawable(R.drawable.bg_badge_count)
        gravity = Gravity.CENTER
        minWidth = px(28)
        setPadding(px(8), px(2), px(8), px(2))
        layoutParams = lp(-2, -2)
    }

    private fun grid(t: GridTemplate): View = page(header(t.header, t.title, t.headerAction, t.actionStrip)) {
        if (t.isLoading) return@page spinner()
        val list = t.singleList ?: return@page spinner()
        val items = list.items.filterIsInstance<GridItem>()
        if (items.isEmpty()) return@page centeredText(CarModel.text(ctx, list.noItemsMessage))
        val rows = LazyRows()
        rows.add(tileEntries(items, t.itemSize, t.itemImageShape == 2))
        notifyVisible(list, items.size)
        withFabs(lazyList(rows), t.actions)
    }

    private fun pane(t: PaneTemplate): View = page(header(t.header, t.title, t.headerAction, t.actionStrip)) {
        // As the content of a card over a map, it has only that card's room.
        paneBody(t.pane, compact = compactHeaders)
    }

    private fun paneBody(p: Pane, compact: Boolean): View {
        if (p.isLoading) return spinner()
        if (compact) return cardPane(p)
        // Full-width pane (measured on AA 18): large rows, the image top end, wide buttons below.
        val portrait = isPortrait()
        val rows = column().apply { setPadding(px(18), 0, px(16), px(8)) }
        // Beside a picture, or held upright, there is no width to give away.
        val open = p.image == null && !portrait
        p.rows.forEach { rows.addView(paneRow(it, open)) }
        val content = LinearLayout(ctx).apply { orientation = if (portrait) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL }
        content.addView(scroll(rows, barInset = if (open) PANE_BAR_INSET else BAR_INSET),
            if (portrait) lp(-1, -2) else lp(0, -1, 1f))
        p.image?.let { image ->
            val view = ImageView(ctx).apply {
                scaleType = if (portrait) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.FIT_START
                adjustViewBounds = true
                CarModel.icon(this, image, appIcon)
            }
            if (portrait) {
                val inset = ((CarScale.widthPx(ctx) - railWidth()) * PANE_IMAGE_INSET).toInt()
                content.addView(view, lp(-1, 0, 1f).apply { setMargins(inset, px(8), inset, px(16)) })
            } else {
                // As tall as the space above the buttons, up to this share of the width.
                val size = ((CarScale.widthPx(ctx) - railWidth()) * PANE_IMAGE_SHARE).toInt()
                view.maxWidth = size
                view.maxHeight = size
                content.addView(view, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(16); bottomMargin = px(16) })
            }
        }
        return column().apply {
            addView(content, lp(-1, 0, 1f))
            if (p.actions.isNotEmpty()) addView(paneButtons(p.actions), lp(-1, -2))
        }
    }

    /** A pane in a card over a map: the picture, then the rows, scrolling above the buttons. */
    private fun cardPane(p: Pane): View {
        val entries = column().apply { setPadding(px(16), 0, px(16), px(8)) }
        p.image?.let { image ->
            // A set height: the picture arrives later and mustn't move the rows then.
            val height = if (isPortrait()) CARD_PANE_IMAGE_UPRIGHT else CARD_PANE_IMAGE
            entries.addView(ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                CarModel.icon(this, image, appIcon)
            }, lp(-1, px(height)).apply { bottomMargin = px(8) })
        }
        p.rows.forEach { entries.addView(row(it, null, -1)) }
        return column().apply {
            addView(scroll(entries), lp(-1, 0, 1f))
            if (p.actions.isNotEmpty()) addView(paneButtons(p.actions, inCard = true), lp(-1, -2))
        }
    }

    /**
     * A row of a full-width pane, as Android Auto 18 has it: a small picture whose top is the title's,
     * and, where the pane is [open] to its end, texts that wrap well before it.
     */
    private fun paneRow(r: Row, open: Boolean): View {
        val v = row(r, null, -1) as LinearLayout
        val picture = if (r.image != null) v.getChildAt(0) else null
        val texts = v.getChildAt(if (picture != null) 1 else 0) as LinearLayout
        if (open) (texts.layoutParams as LinearLayout.LayoutParams).marginEnd = px(PANE_TEXT_ROOM)
        if (picture == null) return v
        (picture.layoutParams as LinearLayout.LayoutParams).apply {
            // The texts start where they did, whatever the picture's size.
            val textStart = width + marginEnd
            width = px(PANE_ICON)
            height = px(PANE_ICON)
            marginEnd = px(PANE_ICON_GAP)
            marginStart = (textStart - width - marginEnd).coerceAtLeast(0)
        }
        // Moved up or down it must not lose an edge where it enters the row's padding.
        v.clipToPadding = false
        v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val title = texts.getChildAt(0) as TextView
            // The top of the letters, which is below the top of the line.
            val letters = android.graphics.Rect().also { title.paint.getTextBounds("H", 0, 1, it) }
            picture.translationY = (texts.top + title.top + title.baseline + letters.top - picture.top).toFloat()
        }
        return v
    }

    /**
     * Pane actions: centred, each half the width; a single one spans the width in portrait, as
     * it does [inCard], where they are smaller too.
     */
    private fun paneButtons(actions: List<Action>, inCard: Boolean = false) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(px(16), 0, px(16), px(16))
        val fill = inCard || actions.size > 1 || isPortrait()
        if (!fill) weightSum = 2f
        actions.forEachIndexed { i, a ->
            val v = actionView(a, toolbar = false, iconSize = PANE_BUTTON_ICON)
            if (v is MaterialButton) {
                // The icon in the label's colour, unless the app gave it one of its own.
                v.iconTint = a.icon?.tint?.let { ColorStateList.valueOf(CarModel.color(it)) } ?: v.textColors
                v.iconPadding = px(PANE_BUTTON_ICON_GAP)
                v.minimumHeight = px(if (inCard) 56 else 64)
                v.maxLines = 1
                v.ellipsize = android.text.TextUtils.TruncateAt.END
                v.textSize = if (inCard || isPortrait() && actions.size > 1) 18f else 25f
                v.setPadding(px(16), 0, px(16), 0)
                v.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            }
            addView(v, lp(0, -2, 1f).apply { if (i > 0) marginStart = px(8) })
        }
    }

    private fun message(t: MessageTemplate): View = page(header(t.header, t.title, t.headerAction, t.actionStrip)) {
        if (t.isLoading) return@page spinner()
        column().apply {
            gravity = Gravity.CENTER
            setPadding(px(32), px(8), px(32), px(24))
            t.icon?.let { icon ->
                addView(ImageView(ctx).apply { CarModel.icon(this, icon, appIcon) }, lp(px(72), px(72)).apply { bottomMargin = px(20) })
            }
            addView(textView(CarModel.text(ctx, t.message), 22f, white).apply { gravity = Gravity.CENTER; maxWidth = px(640) })
            CarModel.text(ctx, t.debugMessage)?.let {
                addView(textView(it, 14f, text2).apply { gravity = Gravity.CENTER; maxLines = 4 }, lp(-2, -2).apply { topMargin = px(8) })
            }
            if (t.actions.isNotEmpty()) addView(actionButtons(t.actions, center = true), lp(-1, -2).apply { topMargin = px(16) })
        }
    }

    private fun longMessage(t: LongMessageTemplate): View = page(header(null, t.title, t.headerAction, t.actionStrip)) {
        column().apply {
            addView(scroll(textView(CarModel.text(ctx, t.message), 20f, white).apply {
                setPadding(px(24), 0, px(24), px(16)); setLineSpacing(0f, 1.2f)
            }), lp(-1, 0, 1f))
            if (t.actions.isNotEmpty()) addView(actionButtons(t.actions, center = false), lp(-1, -2))
        }
    }

    /** How long the placeholder waits for an app's search results. */
    private val SEARCH_PATIENCE_MS = 8000L

    /** The media library's search bar over the app's results. */
    private fun search(t: SearchTemplate): View {
        val res = ctx.resources
        val top = toolbar().apply {
            layoutParams = lp(-1, res.getDimensionPixelSize(R.dimen.np_bar_height))
            setPaddingRelative(res.getDimensionPixelSize(R.dimen.app_bar_start), 0, res.getDimensionPixelSize(R.dimen.app_bar_end), 0)
            t.headerAction?.let { action ->
                val button = headerActionView(action)
                if (action.type == Action.TYPE_BACK) {
                    button.setPadding(px(11), px(11), px(11), px(11))
                    (button as? ImageButton)?.scaleType = ImageView.ScaleType.FIT_CENTER
                    val touch = res.getDimensionPixelSize(R.dimen.touch)
                    addView(button, lp(touch, touch).apply { marginStart = px(-8) })
                    (button as? ImageButton)?.let { BackArrow.shape(it, dragsDown, px(11)) }
                } else addView(button)
            }
        }
        val view = LayoutInflater.from(ctx).inflate(R.layout.view_search_bar, top, false)
        top.addView(view)
        t.actionStrip?.actions?.forEach { top.addView(actionView(it, toolbar = true)) }
        val bar = callbacks.search.bind(view)
        view.tag = bar
        t.searchHint?.let { bar.field.hint = it }
        // Before the bar is on screen: it is the app's own text, not typing.
        view.visibility = View.INVISIBLE
        bar.field.setText(t.initialSearchText)
        bar.field.setSelection(bar.field.text.length)
        view.visibility = View.VISIBLE
        bindSearch(bar, t)
        // Once the screen is in: a bar still on its way can't take the keyboard.
        if (t.isShowKeyboardByDefault) view.postDelayed({ if (view.isAttachedToWindow) bar.open() }, CarMotion.SWAP_MS)
        return page(top) { searchResults(t) }
    }

    private fun bindSearch(bar: CarSearch.Bar, t: SearchTemplate) {
        val delegate = t.searchCallbackDelegate
        bar.onType = {
            if (it.isNotBlank()) awaitResults(bar)
            sendToApp { delegate.sendSearchTextChanged(it, callbacks.done()) }
        }
        bar.onSubmit = {
            awaitResults(bar)
            sendToApp { delegate.sendSearchSubmitted(it, callbacks.done()) }
        }
    }

    /** Bodies of search screens that have nothing to show. */
    private val noResults = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())

    /**
     * With nothing under [bar] yet, the loading placeholder stands there until the app answers.
     * Results already there stay until new ones take their place.
     */
    private fun awaitResults(bar: CarSearch.Bar) {
        // The bar lies in the page's toolbar.
        val page = bar.view.parent?.parent as? LinearLayout ?: return
        val old = body(page)
        if (old === page || old !in noResults) return
        val position = page.indexOfChild(old)
        val waiting = spinner()
        page.removeViewAt(position)
        page.addView(waiting, position, lp(-1, 0, 1f))
        // Some apps don't answer where nothing changes.
        waiting.postDelayed({
            if (waiting.parent !== page) return@postDelayed
            val at = page.indexOfChild(waiting)
            page.removeViewAt(at)
            page.addView(old, at, lp(-1, 0, 1f))
        }, SEARCH_PATIENCE_MS)
    }

    private fun searchResults(t: SearchTemplate): View {
        val items = t.itemList
        return when {
            t.isLoading -> spinner()
            items != null -> lazyList(LazyRows().apply { add(listEntries(items)) })
                .also { if (items.items.isEmpty()) noResults += it }
            else -> View(ctx).also { noResults += it }
        }
    }

    /**
     * Puts [t]'s results into [page], a search screen already showing: the bar stays, with what
     * is typed and the keyboard. False if [page] isn't one, or can't take [t].
     */
    fun updateSearch(page: View, t: SearchTemplate): Boolean = try {
        replaceResults(page, t)
    } catch (e: Exception) {
        android.util.Log.w("TemplateRenderer", "can't update the search results", e)
        false
    }

    private fun replaceResults(page: View, t: SearchTemplate): Boolean {
        val bar = findSearchBar(page) ?: return false
        bindSearch(bar, t)
        val old = body(page)
        val parent = old.parent as? LinearLayout ?: return false
        // While the app is still looking, what is there stays.
        if (t.isLoading && !isLoading(old) && old !in noResults) return true
        // The first results come in softly; later ones, as the user types, just replace them.
        val arriving = !t.isLoading && (isLoading(old) || old in noResults)
        val position = parent.indexOfChild(old)
        val scrolled = scrollState(page)
        val fresh = whenBuilt { searchResults(t) }
        parent.removeViewAt(position)
        parent.addView(fresh, position, lp(-1, 0, 1f))
        if (arriving) {
            fresh.alpha = 0f
            fresh.animate().alpha(1f).setDuration(CarMotion.IN_MS * 2).start()
        }
        if (scrolled != null) restoreScroll(page, scrolled)
        return true
    }

    private fun findSearchBar(v: View): CarSearch.Bar? = (v.tag as? CarSearch.Bar)
        ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { findSearchBar(g.getChildAt(it)) } }

    /** The bars around a tab screen's entries. */
    private class Bars(val above: List<View>, val below: List<View>)

    /**
     * [t]'s bars. In a folder opened from it ([inFolder]), any tab leads out of the folder, the
     * selected one too.
     */
    @androidx.annotation.OptIn(ExperimentalCarApi::class)
    private fun tabBars(t: TabTemplate, inFolder: Boolean): Bars {
        val res = ctx.resources
        val bottom = CarRail.Settings.tabsAtBottom(ctx)
        val bar = toolbar().apply {
            layoutParams = lp(-1, res.getDimensionPixelSize(R.dimen.app_bar_height))
            setPaddingRelative(res.getDimensionPixelSize(R.dimen.app_bar_start), 0, res.getDimensionPixelSize(R.dimen.app_bar_end), 0)
            // Newer apps may leave the header action out; the getter then throws.
            val start = runCatching { t.headerAction }.getOrNull() ?: Action.APP_ICON
            // A bottom bar is for the tabs: no app icon among them.
            if (start.type == Action.TYPE_APP_ICON) {
                if (!bottom) addView(appButton(res.getDimensionPixelSize(R.dimen.app_header_icon)), lp(px(56), px(56)))
            } else addView(headerActionView(start))
            val strip = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val own = TabStrip()
            strip.tag = own
            val iconsOnly = CarRail.Settings.tabsIconsOnly(ctx)
            for (tab in t.tabs) {
                val selected = tab.contentId == t.activeTabContentId
                lateinit var added: View
                added = CarTabs.add(strip, CarModel.text(ctx, tab.title), selected, showIcon = true, showLabel = !iconsOnly,
                    bindIcon = {
                        tab.icon.tint?.let { tint -> it.imageTintList = ColorStateList.valueOf(CarModel.color(tint)) }
                        CarModel.icon(it, tab.icon, appIcon)
                    }) {
                    val tell: () -> Unit = {
                        sendToApp { t.tabCallbackDelegate.sendTabSelected(tab.contentId, callbacks.done()) }
                    }
                    if (inFolder) callbacks.leaveFolder(tab.contentId) { tell() }
                    else if (!added.isSelected) {
                        CarTabs.select(strip, added)
                        callbacks.selectTab(tab.contentId) { tell() }
                    }
                }
                if (selected) own.tab = added
            }
            addView(strip, lp(0, -1, 1f).apply { marginStart = res.getDimensionPixelSize(R.dimen.tabs_margin) })
            // Car API 9: a button of the app's own at the end of the tab bar.
            t.endAction?.let { action ->
                // Beside the tabs, a button with an icon does without its label.
                val button = if (action.icon != null && action.type == Action.TYPE_CUSTOM) iconButton(0, action.icon) { actionClick(action) }
                    else actionView(action, toolbar = true)
                button.contentDescription = CarModel.text(ctx, action.title)
                if (!action.isEnabled) { button.isEnabled = false; button.alpha = 0.4f }
                addView(button, (button.layoutParams as? LinearLayout.LayoutParams ?: lp(-2, -2))
                    .apply { marginStart = px(4) })
            }
        }
        if (!bottom) return Bars(listOf(bar), emptyList())
        // The tab bar has no room for the app's icon, which is the way to the switcher.
        val start = runCatching { t.headerAction }.getOrNull() ?: Action.APP_ICON
        val banner = if (start.type != Action.TYPE_APP_ICON || !CarRail.Settings.switcherHere(ctx)) null
        else toolbar().apply {
            layoutParams = lp(-1, res.getDimensionPixelSize(R.dimen.np_bar_height))
            setPaddingRelative(res.getDimensionPixelSize(R.dimen.app_bar_start), 0, res.getDimensionPixelSize(R.dimen.app_bar_end), 0)
            addView(appButton(res.getDimensionPixelSize(R.dimen.app_header_icon)), lp(px(56), px(56)))
            addView(textView(if (CarRail.Settings.showAppTitle(ctx)) callbacks.appLabel else "", 0f, white).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.np_title_text))
                maxLines = 1
                setOnClickListener { callbacks.openSwitcher() }
            }, lp(0, -2, 1f).apply { marginStart = res.getDimensionPixelSize(R.dimen.np_source_margin) })
        }
        val barHeight = bar.layoutParams.height
        val barWithDivider = column().apply {
            addView(View(ctx).apply { setBackgroundColor(ctx.getColor(R.color.car_divider)) }, lp(-1, px(1)))
            addView(bar, lp(-1, barHeight))
            layoutParams = lp(-1, barHeight + px(1))
        }
        return Bars(listOfNotNull(banner), listOf(barWithDivider))
    }

    private fun tabs(t: TabTemplate): View {
        val bars = tabBars(t, inFolder = false)
        val content = body@{
            if (t.isLoading) return@body spinner()
            // Tab content templates carry no header of their own; render their body only.
            when (val inner = t.tabContents.template) {
                is ListTemplate -> (list(inner) as ViewGroup).let { stripHeader(it) }
                is GridTemplate -> (grid(inner) as ViewGroup).let { stripHeader(it) }
                is MessageTemplate -> (message(inner) as ViewGroup).let { stripHeader(it) }
                is PaneTemplate -> (pane(inner) as ViewGroup).let { stripHeader(it) }
                else -> render(inner)
            }
        }
        val entries = content()
        // With nothing above them, the entries keep a little off the top edge.
        if (bars.above.isEmpty()) entries.setPadding(entries.paddingLeft, px(12), entries.paddingRight, entries.paddingBottom)
        return framed(column().apply { addView(entries, lp(-1, 0, 1f)) }, bars)
    }

    private fun framed(page: LinearLayout, bars: Bars): LinearLayout {
        bars.above.asReversed().forEach { it.tag = HEADER_TAG; page.addView(it, 0, lp(-1, it.layoutParams.height)) }
        bars.below.forEach { it.tag = HEADER_TAG; page.addView(it, lp(-1, it.layoutParams.height)) }
        return page
    }

    /**
     * [page], a folder drawn for [t], between the bars of the tab screen [within]: the app's icon
     * and the tabs stay where they are, with the folder's own back button and title under them.
     */
    private fun inFolder(page: View, t: Template, within: TabTemplate): View {
        val framed = (page as? LinearLayout)?.takeIf { headersOf(it).isNotEmpty() }
            ?: column().apply { addView(page, lp(-1, 0, 1f)) }
        // A folder still loading often doesn't say its name yet: its place is held.
        if (isLoading(page) && titleOf(t) == null) {
            headersOf(framed).forEach(framed::removeView)
            val height = ctx.resources.getDimensionPixelSize(R.dimen.np_bar_height)
            framed.addView(LoadingRows(ctx).apply { header = true; tag = HEADER_TAG }, 0, lp(-1, height))
        }
        return framed(framed, tabBars(within, inFolder = true))
    }

    private fun titleOf(t: Template): CarText? = when (t) {
        is ListTemplate -> t.header?.title ?: t.title
        is GridTemplate -> t.header?.title ?: t.title
        is PaneTemplate -> t.header?.title ?: t.title
        is MessageTemplate -> t.header?.title ?: t.title
        is SectionedItemTemplate -> t.header?.title
        else -> null
    }?.takeUnless { it.isEmpty }

    /** A page's tab strip, which knows the tab that page is. */
    private class TabStrip {
        var tab: View? = null
    }

    /**
     * Selects [page]'s own tab again. A tap selects the tapped one at once, on the page that is
     * showing, which is still the other tab's: kept and shown again, it must not claim to be that.
     */
    fun resetTabSelection(page: View) {
        val own = page.tag as? TabStrip
        if (own != null && page is ViewGroup) own.tab?.let { CarTabs.select(page, it) }
        else if (page is ViewGroup) for (i in 0 until page.childCount) resetTabSelection(page.getChildAt(i))
    }

    /** The app's icon, [size] pixels wide. With the app switcher on, it opens it and says so. */
    private fun appButton(size: Int) = FrameLayout(ctx).apply {
        addView(SquareImageView(ctx).apply { circle = true; setImageBitmap(appIcon) }, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        CarRail.bindAppButton(this, size) { callbacks.openSwitcher() }
    }

    private fun signIn(t: SignInTemplate): View = page(header(null, t.title, t.headerAction, t.actionStrip)) {
        if (t.isLoading) return@page spinner()
        val body = column().apply { setPadding(px(32), px(8), px(32), px(16)) }
        CarModel.text(ctx, t.instructions)?.let { body.addView(textView(it, 20f, white)) }
        when (val m = t.signInMethod) {
            is PinSignInMethod -> body.addView(textView(m.pinCode.toString(), 40f, white).apply {
                typeface = Typeface.MONOSPACE
                letterSpacing = 0.2f
                background = ctx.getDrawable(R.drawable.bg_banner)
                setPadding(px(28), px(12), px(28), px(12))
            }, lp(-2, -2).apply { topMargin = px(20) })
            is QRCodeSignInMethod -> {
                // The QR code, as Android Auto shows it, for signing in with another device…
                body.addView(ImageView(ctx).apply {
                    setImageBitmap(qrCode(m.uri.toString(), px(200)))
                    background = ctx.getDrawable(R.drawable.bg_qr)
                    setPadding(px(10), px(10), px(10), px(10))
                }, lp(px(220), px(220)).apply { topMargin = px(16) })
                // …and, since this phone is the car screen here, a direct link too.
                body.addView(pill(ctx.getString(R.string.cal_open_link), primary = false) { callbacks.openUrl(m.uri.toString()) },
                    lp(-2, -2).apply { topMargin = px(12) })
            }
            is InputSignInMethod -> {
                val field = EditText(ctx).apply {
                    background = ctx.getDrawable(R.drawable.bg_pill)
                    setPadding(px(20), 0, px(20), 0)
                    hint = CarModel.text(ctx, m.hint)
                    setText(CarModel.text(ctx, m.defaultValue))
                    setTextColor(white); setHintTextColor(text2); textSize = 18f; isSingleLine = true
                    inputType = when (m.inputType) {
                        InputSignInMethod.INPUT_TYPE_PASSWORD -> android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                        else -> android.text.InputType.TYPE_CLASS_TEXT
                    }
                    imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                        override fun afterTextChanged(s: Editable?) {
                            sendToApp { m.inputCallbackDelegate.sendInputTextChanged(s.toString(), callbacks.done()) }
                        }
                    })
                    setOnEditorActionListener { v, _, _ ->
                        sendToApp { m.inputCallbackDelegate.sendInputSubmitted(v.text.toString(), callbacks.done()) }
                        hideKeyboard(v)
                        true
                    }
                }
                body.addView(field, lp(-1, px(56)).apply { topMargin = px(16) })
                CarModel.text(ctx, m.errorMessage)?.let { body.addView(textView(it, 15f, 0xFFF28B82.toInt()), lp(-2, -2).apply { topMargin = px(6) }) }
                if (m.isShowKeyboardByDefault) field.post { field.requestFocus(); showKeyboard(field) }
            }
            is ProviderSignInMethod -> body.addView(actionButtons(listOf(m.action), center = false))
        }
        CarModel.text(ctx, t.additionalText)?.let { body.addView(textView(it, 15f, text2), lp(-2, -2).apply { topMargin = px(16) }) }
        column().apply {
            addView(scroll(body), lp(-1, 0, 1f))
            if (t.actions.isNotEmpty()) addView(actionButtons(t.actions, center = false), lp(-1, -2))
        }
    }

    /** Sections (of rows, grid items, banners, chips…) whose contents the app streams in on request. */
    private fun sectioned(t: SectionedItemTemplate): View = page(header(t.header, null, null, null)) {
        if (t.isLoading) return@page spinner()
        val rows = LazyRows()
        for (section in t.sections) {
            addSectionHeader(section, rows)
            loadSection(section, rows)
        }
        withFabs(lazyList(rows), t.actions)
    }

    /** Car API 9's header takes the place of a section's plain title. */
    @androidx.annotation.OptIn(ExperimentalCarApi::class)
    private fun addSectionHeader(section: Section<*>, rows: LazyRows) {
        // Apps of an older level don't send the field.
        val rich = runCatching { section.sectionHeader }.getOrNull()
        if (rich != null) rows.add(listOf(entry { sectionViews.header(rich) }))
        else CarModel.text(ctx, section.title)?.let { title -> rows.add(listOf(entry { sectionHeader(title) })) }
    }

    private fun loadSection(section: Section<*>, rows: LazyRows) {
        val delegate = section.itemsDelegate
        val size = delegate.size
        if (size == 0) {
            rows.add(listOf(entry { emptyText(CarModel.text(ctx, section.noItemsMessage)) }))
            return
        }
        val place = rows.add(listOf(entry { spinner().apply { layoutParams = lp(-1, px(96)) } }))
        val screen = building?.also { it.waiting++ }
        val compact = compactHeaders
        // Puts the items where the spinner is, or says that they couldn't be loaded (null).
        val fill = SectionFill { items ->
            val outer = compactHeaders
            compactHeaders = compact
            try {
                val entries = items?.let {
                    try {
                        sectionEntries(section, it)
                    } catch (e: Exception) {
                        android.util.Log.w("TemplateRenderer", "can't render a section", e)
                        null
                    }
                }
                rows.replace(place, entries ?: listOf(entry { emptyText(ctx.getString(R.string.load_failed)) }))
                if (entries != null) sendToApp {
                    section.onItemVisibilityChangedDelegate?.sendItemVisibilityChanged(0, size - 1, callbacks.done())
                }
            } finally {
                compactHeaders = outer
            }
            screen?.arrived()
        }
        rows.awaited += fill
        val answer = SectionAnswer(fill)
        if (!sendToApp { delegate.requestItemRange(0, size - 1, answer) }) fill.run(null)
    }

    private fun interface SectionFill {
        fun run(items: List<*>?)
    }

    /** The app's end of a section on request. It must not keep the screen: see [LazyRows.awaited]. */
    private class SectionAnswer(fill: SectionFill) : OnDoneCallback {
        private val waiting = java.lang.ref.WeakReference(fill)

        // Called on a binder thread.
        override fun onSuccess(response: Bundleable?) =
            deliver(try { response?.get() as? List<*> } catch (_: Exception) { null })

        override fun onFailure(response: Bundleable) = deliver(null)

        private fun deliver(items: List<*>?) {
            val fill = waiting.get() ?: return
            val main = android.os.Looper.getMainLooper()
            if (main.isCurrentThread) fill.run(items) else android.os.Handler(main).post { fill.run(items) }
        }
    }

    @androidx.annotation.OptIn(ExperimentalCarApi::class)
    private fun sectionEntries(section: Section<*>, items: List<*>): List<() -> View> {
        when (section) {
            is BannerSection -> return items.filterIsInstance<Banner>().map { b ->
                entry { column().apply { setPadding(0, px(6), 0, px(6)); addView(banner(b), lp(-1, -2)) } }
            }
            is ChipSection -> {
                val chips = items.filterIsInstance<Chip>()
                val style = section.style
                return listOf(entry { sectionViews.chips(chips, style) })
            }
            is CondensedSection -> return condensedEntries(section, items.filterIsInstance<CondensedItem>())
            is SpotlightSection -> {
                val shown = items.filterIsInstance<CondensedItem>()
                val image = section.image
                val truncate = section.incompleteLastColumnStrategy == SpotlightSection.INCOMPLETE_LAST_COLUMN_TRUNCATE
                return listOf(entry { sectionViews.spotlight(image, shown, listWidthDp(), truncate) })
            }
        }
        if (section is GridSection) return gridEntries(items.filterIsInstance<GridItem>(), gridCell(section.itemSize),
            section.itemImageShape == GridSection.ITEM_IMAGE_SHAPE_CIRCLE)
        val choice = (section as? RowSection)?.takeIf { it.isSelectionGroup }?.let { choice(it, it.initialSelectedIndex) }
        return items.mapIndexed { i, item ->
            entry {
                when (item) {
                    is Row -> row(item, null, i, group = choice)
                    is ConversationItem -> conversation(item)
                    is GridItem -> gridItem(item, false)
                    else -> View(ctx)
                }
            }
        }
    }

    /** Condensed items, as many beside each other as there is room for. */
    @androidx.annotation.OptIn(ExperimentalCarApi::class)
    private fun condensedEntries(section: CondensedSection, items: List<CondensedItem>): List<() -> View> {
        val columns = max(1, (listWidthDp() / SectionViews.CELL_DP).toInt())
        // A last line that isn't full is left out if the app wants that, unless it is the only one.
        val extra = items.size % columns
        val shown = if (section.incompleteLastRowStrategy == CondensedSection.INCOMPLETE_LAST_ROW_TRUNCATE &&
            items.size > columns
        ) items.dropLast(extra) else items
        return shown.chunked(columns).map { line -> entry { sectionViews.condensedRow(line, columns) } }
    }

    /** What builds an entry of a list, later, the way this screen is being drawn. */
    private fun entry(make: () -> View): () -> View {
        val compact = compactHeaders
        return {
            val outer = compactHeaders
            compactHeaders = compact
            try {
                make()
            } catch (e: Exception) {
                android.util.Log.w("TemplateRenderer", "can't render an entry", e)
                View(ctx)
            } finally {
                compactHeaders = outer
            }
        }
    }

    /** [list]'s entries, or its message where it has none. */
    private fun listEntries(list: ItemList?): List<() -> View> {
        if (list == null) return emptyList()
        val items = list.items
        if (items.isEmpty()) return listOf(entry { emptyText(CarModel.text(ctx, list.noItemsMessage)) })
        notifyVisible(list, items.size)
        return items.mapIndexed { i, item ->
            entry {
                when (item) {
                    is Row -> row(item, list, i)
                    is ConversationItem -> conversation(item)
                    is GridItem -> gridItem(item, false)
                    else -> textView(item.toString(), 14f, text2)
                }
            }
        }
    }

    /** The media library's list (its look and scrollbar), showing [rows]. */
    private fun lazyList(rows: LazyRows) =
        (LayoutInflater.from(ctx).inflate(R.layout.view_browse_list, null, false) as RecyclerView).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = rows
            itemAnimator = null
            setPadding(px(16), 0, px(16), px(16))
            // Entries just scrolled past stay built.
            setItemViewCacheSize(8)
            tag = SCROLL_TAG
        }

    /** Where [page] is scrolled to, for [restoreScroll]; null at the top. */
    fun scrollState(page: View): android.os.Parcelable? = when (val list = page.findViewWithTag<View>(SCROLL_TAG)) {
        is RecyclerView -> list.layoutManager?.takeIf { list.canScrollVertically(-1) }?.onSaveInstanceState()
        is ScrollView -> list.scrollY.takeIf { it > 0 }?.let { y -> android.os.Bundle().apply { putInt("y", y) } }
        else -> null
    }

    /** Puts a newer version of a page where [state] says, before it is first drawn. */
    fun restoreScroll(page: View, state: android.os.Parcelable) {
        when (val list = page.findViewWithTag<View>(SCROLL_TAG)) {
            is RecyclerView -> list.layoutManager?.onRestoreInstanceState(state)
            is ScrollView -> (state as? android.os.Bundle)?.let { b -> list.doOnPreDraw { list.scrollTo(0, b.getInt("y")) } }
        }
    }

    /**
     * Templated media apps: Android Auto's playback view with the template's title and header
     * actions in its top bar, in the style the app asks for.
     */
    @androidx.annotation.OptIn(ExperimentalCarApi::class)
    private fun mediaPlayback(t: MediaPlaybackTemplate): View {
        val style = t.style
        val actions = t.header?.endHeaderActions.orEmpty().map { headerAction(it) }
        val panel = callbacks.playbackView(PlaybackPanel.TemplateSpec(
            title = CarModel.text(ctx, t.header?.title),
            actions = actions,
            banner = t.banner?.let { banner(it) },
            accent = style?.mediaAccentColor?.let { CarModel.color(it) },
            cap = when (style?.progressBarStrokeCap) {
                StrokeCap.ROUND -> MediaProgressDrawable.Cap.ROUND
                StrokeCap.SQUARE -> MediaProgressDrawable.Cap.SQUARE
                else -> MediaProgressDrawable.Cap.DEFAULT
            },
        )) ?: return spinner()
        (panel.parent as? ViewGroup)?.removeView(panel)
        panel.visibility = View.VISIBLE
        return FrameLayout(ctx).apply { addView(panel, FrameLayout.LayoutParams(-1, -1)) }
    }

    /** Car API 9's banner: a card with a title, and images or buttons around and below it. */
    @androidx.annotation.OptIn(ExperimentalCarApi::class)
    private fun banner(b: Banner): View {
        fun element(e: BannerElement): View? = if (e.type == BannerElement.TYPE_ACTION) e.action?.let { actionView(it, toolbar = true) }
        else e.image?.let { image ->
            SquareImageView(ctx).apply {
                cornerRadius = px(8).toFloat()
                scaleType = ImageView.ScaleType.CENTER_CROP
                CarModel.icon(this, image, appIcon)
                layoutParams = lp(px(48), px(48))
            }
        }
        val look = runCatching { b.style }.getOrNull()
        val card = column().apply {
            background = ctx.getDrawable(R.drawable.bg_card_panel)
            if (look != null) background = android.graphics.drawable.GradientDrawable().apply {
                val usual = ctx.getColor(R.color.car_surface)
                setColor(if (look.background == androidx.car.app.model.Background.TRANSPARENT) 0
                    else CarModel.color(look.background?.color, usual))
                cornerRadius = SectionViews.cornerRadius(look.shape, 24) * dp
            }
            setPadding(px(16), px(10), px(12), px(10))
        }
        val line = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(56)
        }
        b.leadingElement?.let { e -> element(e)?.let { v ->
            line.addView(v, (v.layoutParams as? LinearLayout.LayoutParams ?: lp(-2, -2)).apply { marginEnd = px(14) })
        } }
        val texts = column()
        CarModel.text(ctx, b.title)?.let { texts.addView(textView(it, 19f, white).apply { maxLines = 2 }) }
        CarModel.text(ctx, b.subtitle)?.let { texts.addView(textView(it, 15f, text2).apply { maxLines = 2 }) }
        line.addView(texts, lp(0, -2, 1f))
        b.trailingElements.forEach { e -> element(e)?.let { v ->
            line.addView(v, (v.layoutParams as? LinearLayout.LayoutParams ?: lp(-2, -2)).apply { marginStart = px(10) })
        } }
        card.addView(line, lp(-1, -2))
        if (b.belowActions.isNotEmpty()) card.addView(actionButtons(b.belowActions, center = false).apply { setPadding(0, px(8), 0, 0) })
        b.onClickDelegate?.let { click -> card.setOnClickListener { sendToApp { click.sendClick(callbacks.done()) } } }
        return card
    }

    private fun qrCode(text: String, size: Int): Bitmap {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    private fun navigationContent(t: NavigationTemplate): CardContent {
        val info = t.navigationInfo ?: return CardContent(null, null)
        val color = navigationColor(t.backgroundColor)
        val card = column().apply {
            setBackgroundColor(color)
            foreground = ctx.getDrawable(R.drawable.bg_card_edge)
            when (info) {
                is RoutingInfo -> if (info.isLoading) addView(spinner(), lp(-1, px(PLACE_LOADING_HEIGHT))) else {
                    addView(currentStep(info), lp(-1, -2))
                    info.nextStep?.let { addView(nextStep(it, color), lp(-1, -2)) }
                }
                is MessageInfo -> addView(column().apply {
                    setPadding(px(15), px(16), px(15), px(16))
                    info.image?.let { addView(ImageView(ctx).apply { CarModel.icon(this, it, appIcon) }, lp(px(48), px(48))) }
                    addView(textView(CarModel.text(ctx, info.title), 24f, white))
                    CarModel.text(ctx, info.text)?.let { addView(textView(it, 18f, white)) }
                }, lp(-1, -2))
            }
        }
        // Directions change by the second: only another kind of them is worth a fade.
        return CardContent(card, info.javaClass, atTop = true, width = NAV_CARD_WIDTH)
    }

    /**
     * The direction card's colour: the app's own, in its shade for the dark, else Android Auto
     * 18's blue. It is content, and stays as it is with the black panels.
     */
    private fun navigationColor(c: CarColor?): Int = when (c?.type) {
        CarColor.TYPE_CUSTOM -> c.colorDark
        CarColor.TYPE_RED -> 0xFF8C1D18.toInt()
        CarColor.TYPE_GREEN -> 0xFF0D652D.toInt()
        CarColor.TYPE_YELLOW -> 0xFF7A4F01.toInt()
        else -> NAV_BLUE
    }

    /** The turn to take: its sign and how far it is, with where it leads below. */
    private fun currentStep(info: RoutingInfo) = column().apply {
        setPadding(px(14), px(10), px(14), px(11))
        val step = info.currentStep
        val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        line.addView(maneuver(step), lp(px(42), px(42)).apply { marginStart = px(3) })
        line.addView(textView(CarModel.distance(info.currentDistance), 32f, white).apply { includeFontPadding = false },
            lp(-2, -2).apply { marginStart = px(8) })
        addView(line, lp(-1, -2))
        (CarModel.text(ctx, step?.cue) ?: CarModel.text(ctx, step?.road))?.let {
            addView(stepText(it, maxLines = 2), lp(-1, -2))
        }
    }

    /** The turn after it, on a darker strip. */
    private fun nextStep(step: Step, card: Int) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(50)
        setBackgroundColor(ColorUtils.blendARGB(card, 0xFF000000.toInt(), NEXT_STEP_SHADE))
        setPadding(px(16), px(6), px(14), px(6))
        addView(maneuver(step), lp(px(34), px(34)))
        CarModel.text(ctx, step.cue ?: step.road)?.let {
            addView(stepText(it, maxLines = 1), lp(0, -2, 1f).apply { marginStart = px(5) })
        }
    }

    private fun maneuver(step: Step?) = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        val icon = step?.maneuver?.icon
        if (icon != null) CarModel.icon(this, icon, appIcon) else setImageResource(R.drawable.ic_turn)
    }

    /** A direction's text, which may carry pictures of road signs. */
    private fun stepText(value: CharSequence, maxLines: Int) = textView(value, STEP_SP, white).also { view ->
        view.maxLines = maxLines
        view.ellipsize = android.text.TextUtils.TruncateAt.END
        CarModel.whenIconsArrive(value) { if (view.text.toString() == value.toString()) view.text = value }
    }

    /**
     * The arrival card. It stays as it is while its figures change: drawn anew each second, its
     * button would lose taps.
     */
    private class EstimateCard(val view: LinearLayout, val stop: View, val time: TextView, val rest: TextView)

    private fun showEstimate(into: FrameLayout, e: TravelEstimate?) {
        if (e == null) {
            into.removeAllViews()
            into.tag = null
            return
        }
        val card = into.tag as? EstimateCard ?: estimateCard().also {
            into.tag = it
            into.addView(it.view, FrameLayout.LayoutParams(-1, -2))
        }
        val arrival = CarModel.time(ctx, e.arrivalTimeAtDestination)
        val distance = CarModel.distance(e.remainingDistance)
        val known = e.remainingTimeSeconds >= 0
        card.time.text = if (known) CarModel.duration(e.remainingTimeSeconds) else arrival
        card.time.setTextColor(CarModel.color(e.remainingTimeColor, white))
        card.rest.text = SpannableStringBuilder().apply {
            if (known) append(arrival).append(" \u2022 ")
            val start = length
            append(distance)
            setSpan(ForegroundColorSpan(CarModel.color(e.remainingDistanceColor, text2)), start, length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val navigating = callbacks.isNavigating()
        card.stop.isVisible = navigating
        (card.time.parent as View).let { texts ->
            (texts.layoutParams as LinearLayout.LayoutParams).marginStart = px(if (navigating) 16 else 6)
            texts.requestLayout()
        }
    }

    private fun estimateCard(): EstimateCard {
        val stop = ImageButton(ctx).apply {
            background = ctx.getDrawable(R.drawable.bg_estimate_stop)
            setImageResource(R.drawable.ic_close)
            imageTintList = ColorStateList.valueOf(ctx.getColor(R.color.car_fab_icon))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(px(16), px(16), px(16), px(16))
            contentDescription = ctx.getString(R.string.cal_stop_navigation)
            setOnClickListener { callbacks.stopNavigation() }
        }
        val time = textView("", STEP_SP, white).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
        val rest = textView("", STEP_SP, white).apply { maxLines = 1 }
        val view = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(77)
            background = ctx.getDrawable(R.drawable.bg_place_card)
            setPadding(px(13), px(8), px(13), px(8))
            addView(stop, lp(px(58), px(58)))
            addView(column().apply {
                addView(time)
                addView(rest)
            }, lp(0, -2, 1f))
        }
        return EstimateCard(view, stop, time, rest)
    }

    /**
     * A place list's page: [content] in a card at the start side over our map, only as tall as
     * what it holds.
     */
    private fun placeOverlay(content: View): FrameLayout {
        val overlay = FrameLayout(ctx)
        content.background = ctx.getDrawable(R.drawable.bg_place_card)
        content.clipToOutline = true
        // Landscape: a card on the left; portrait: a card along the bottom half.
        val portrait = isPortrait()
        val margin = px(CARD_MARGIN)
        val place = if (portrait)
            FrameLayout.LayoutParams(-1, (CarScale.heightPx(ctx) * 0.45f).toInt(), Gravity.BOTTOM).apply { setMargins(margin, 0, margin, margin) }
        else FrameLayout.LayoutParams(px(400), -2, Gravity.START or Gravity.TOP).apply { setMargins(margin, margin, 0, margin) }
        // Upright, the card rests on the bottom of the room it may take.
        overlay.addView(if (portrait) FrameLayout(ctx).apply {
            addView(content, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        } else content, place)
        return overlay
    }

    /**
     * The places for the buttons over a map: one along the top, one down the end side. Both fade
     * away when the screen is left alone.
     */
    private fun addStrips(overlay: FrameLayout): Pair<FadingStrip, FadingStrip> {
        val top = FadingStrip(ctx, mapButtons).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        overlay.addView(top, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END)
            .apply { setMargins(0, px(MAP_BUTTON_EDGE), px(MAP_BUTTON_EDGE), 0) })
        val side = FadingStrip(ctx, mapButtons).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        // Held low, which leaves the top buttons their room.
        overlay.addView(side, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END)
            .apply { setMargins(0, 0, px(MAP_BUTTON_EDGE), px(MAP_BUTTON_EDGE)) })
        // The map is told which part of it the buttons leave free, as they come and go.
        for (strip in listOf(top, side)) {
            strip.onCoverChanged = { callbacks.mapCoverChanged(overlay) }
            strip.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                if (l != ol || t != ot || r != or || b != ob) callbacks.mapCoverChanged(overlay)
            }
        }
        return top to side
    }

    private fun unsupported(t: Template): View = centeredText(ctx.getString(R.string.cal_unsupported, t.javaClass.simpleName))

    // ---------------------------------------------------------------- items

    private fun itemList(list: ItemList?): LinearLayout {
        val col = column()
        if (list == null) return col
        val items = list.items
        if (items.isEmpty()) {
            col.addView(emptyText(CarModel.text(ctx, list.noItemsMessage)))
            return col
        }
        addProgressively(col, items, FIRST_ROWS) { i, item ->
            when (item) {
                is Row -> row(item, list, i)
                is ConversationItem -> conversation(item)
                is GridItem -> gridItem(item, false)
                else -> textView(item.toString(), 14f, text2)
            }
        }
        notifyVisible(list, items.size)
        return col
    }

    private fun notifyVisible(list: ItemList, count: Int) {
        if (count > 0) sendToApp { list.onItemVisibilityChangedDelegate?.sendItemVisibilityChanged(0, count - 1, callbacks.done()) }
    }

    private fun row(r: Row, list: ItemList?, index: Int, group: Choice? = null): View {
        val large = !compactHeaders
        val res = ctx.resources
        val v = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(76)
            setPadding(px(12), px(8), px(12), px(8))
            background = ctx.getDrawable(R.drawable.bg_list_row)
        }
        val selectable = list?.onSelectedDelegate != null
        val choice = group ?: list?.onSelectedDelegate?.let { choice(it, list.selectedIndex) }
        choice?.let { v.addView(it.radio(index), lp(-2, -2).apply { marginEnd = px(8) }) }
        r.image?.let { image ->
            val size = when {
                r.rowImageType and Row.IMAGE_TYPE_LARGE != 0 -> px(72)
                r.rowImageType and Row.IMAGE_TYPE_ICON != 0 -> px(36)
                r.rowImageType and Row.IMAGE_TYPE_EXTRA_SMALL != 0 -> px(28)
                else -> px(48)
            }
            v.addView(SquareImageView(ctx).apply {
                cornerRadius = if (r.rowImageType and Row.IMAGE_TYPE_ICON != 0) 0f else px(8).toFloat()
                scaleType = if (r.rowImageType and Row.IMAGE_TYPE_ICON != 0) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
                CarModel.icon(this, image, appIcon)
            }, lp(size, size).apply { marginEnd = px(20) })
        }
        val texts = column()
        texts.addView(textView(CarModel.text(ctx, r.title), 19f, white).apply {
            if (large) setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.list_title_text))
            maxLines = 2
        })
        r.texts.take(2).forEach { t ->
            CarModel.text(ctx, t)?.let {
                texts.addView(textView(it, 15f, if (large) ctx.getColor(R.color.np_text2) else text2).apply {
                    maxLines = if (large) 4 else 2
                    if (large) {
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.list_text))
                        setLineSpacing(px(2).toFloat(), 1f)
                    }
                }, lp(-1, -2).apply { topMargin = if (large) 0 else px(2) })
            }
        }
        v.addView(texts, lp(0, -2, 1f))
        if (r.numericDecoration != Row.NO_DECORATION) {
            v.addView(countBadge(r.numericDecoration), lp(-2, -2).apply { marginStart = px(12) })
        }
        r.actions.forEach { v.addView(actionView(it, toolbar = true), lp(-2, -2).apply { marginStart = px(4) }) }
        r.endImage?.let { v.addView(ImageView(ctx).apply { CarModel.icon(this, it, appIcon) }, lp(px(32), px(32)).apply { marginStart = px(12) }) }
        r.toggle?.let { toggle ->
            v.addView(switch(toggle), lp(-2, -2).apply { marginStart = px(12) })
            if (r.onClickDelegate == null) v.setOnClickListener { (v.getChildAt(v.childCount - 1) as SwitchCompat).toggle() }
        }
        if (r.isBrowsable) {
            v.addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_chevron); imageTintList = ColorStateList.valueOf(if (large) white else text2)
            }, if (large) lp(px(38), px(38)) else lp(px(28), px(28)).apply { marginStart = px(8) })
        }
        val click = r.onClickDelegate
        when {
            selectable -> v.setOnClickListener {
                choice!!.select(index)
                sendToApp { list!!.onSelectedDelegate!!.sendSelected(index, callbacks.done()) }
            }
            // A section's selection group has no listener of its own: the rows may have one.
            group != null -> v.setOnClickListener {
                group.select(index)
                click?.let { sendToApp { it.sendClick(callbacks.done()) } }
            }
            click != null -> v.setOnClickListener { sendToApp { click.sendClick(callbacks.done()) } }
        }
        if (!r.isEnabled) { v.alpha = 0.4f; v.isEnabled = false; v.setOnClickListener(null) }
        if (!v.hasOnClickListeners()) v.background = null
        return v
    }

    private fun conversation(c: ConversationItem): View {
        val unread = c.messages.count { !it.isRead }
        val last = c.messages.lastOrNull()
        val v = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(80)
            setPadding(px(12), px(8), px(12), px(8))
            background = ctx.getDrawable(R.drawable.bg_list_row)
            setOnClickListener { callbacks.openConversation(c) }
        }
        v.addView(SquareImageView(ctx).apply {
            circle = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(ctx.getColor(R.color.car_surface2))
            if (c.icon != null) CarModel.icon(this, c.icon, appIcon) else { setImageResource(R.drawable.ic_person); setPadding(px(10), px(10), px(10), px(10)) }
        }, lp(px(56), px(56)).apply { marginEnd = px(20) })
        val texts = column()
        texts.addView(textView(CarModel.text(ctx, c.title), 19f, white).apply { if (unread > 0) typeface = Typeface.DEFAULT_BOLD })
        last?.let { m ->
            val sender = if (c.isGroupConversation) m.sender?.name?.let { "$it: " } ?: "" else ""
            texts.addView(textView(sender + (CarModel.text(ctx, m.body) ?: ""), 15f, if (unread > 0) white else text2))
        }
        v.addView(texts, lp(0, -2, 1f))
        if (unread > 0) {
            v.addView(textView(unread.toString(), 14f, 0xFF202124.toInt()).apply {
                background = ctx.getDrawable(R.drawable.bg_badge_count)
                gravity = Gravity.CENTER; minWidth = px(28); setPadding(px(8), px(2), px(8), px(2))
            }, lp(-2, -2).apply { marginStart = px(12) })
        }
        return v
    }

    private fun isPortrait() = ctx.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    /** Width the side rail takes from the screen, in px. */
    private fun railWidth() =
        if (!isPortrait() && CarRail.Settings.showRail(ctx)) ctx.resources.getDimensionPixelSize(R.dimen.rail_width) else 0

    private fun gridEntries(items: List<GridItem>, minCell: Int, circle: Boolean) =
        gridRows(items, minCell) { gridItem(it, circle) }

    /** The width a full-width list has for its entries, in dp. */
    private fun listWidthDp() = (CarScale.widthPx(ctx) - railWidth()) / dp - 32

    /** Rows of as many cells at least [minCell] dp wide as fit, two at the least. */
    private fun gridRows(items: List<GridItem>, minCell: Int, cell: (GridItem) -> View): List<() -> View> {
        val availDp = listWidthDp()
        val cols = max(2, (availDp / minCell).toInt())
        return items.chunked(cols).map { rowItems ->
            entry {
                LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    rowItems.forEach { addView(cell(it), lp(0, -2, 1f)) }
                    repeat(cols - rowItems.size) { addView(View(ctx), lp(0, 0, 1f)) }
                }
            }
        }
    }

    /** A grid template's rows: as Android Auto 18 has them, small pictures over centred texts. */
    private fun tileEntries(items: List<GridItem>, itemSize: Int, circle: Boolean): List<() -> View> {
        val image = when (itemSize) {
            GridTemplate.ITEM_SIZE_LARGE -> TILE_IMAGE_LARGE
            GridTemplate.ITEM_SIZE_MEDIUM -> TILE_IMAGE_MEDIUM
            else -> TILE_IMAGE
        }
        val minCell = if (isPortrait()) TILE_CELL_PORTRAIT else TILE_CELL
        return gridRows(items, minCell) { tile(it, image, circle) }
    }

    private fun tile(g: GridItem, imageDp: Int, circle: Boolean): View {
        val v = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(8), 0, px(8), px(14))
            g.onClickDelegate?.let { click ->
                setOnClickListener { sendToApp { click.sendClick(callbacks.done()) } }
                foreground = ctx.getDrawable(R.drawable.bg_list_row)
            }
        }
        val color = ctx.getColor(R.color.car_tile_text)
        val box = FrameLayout(ctx)
        if (g.isLoading) {
            box.addView(spinner(), FrameLayout.LayoutParams(-1, -1))
        } else {
            box.addView(SquareImageView(ctx).apply {
                this.circle = circle
                scaleType = ImageView.ScaleType.FIT_CENTER
                // Android Auto's colour is for icons the app asks to have tinted. The others are
                // drawn without any tint, even one their file has (Fuelio's red record dot is white).
                val tint = g.image?.tint
                CarModel.icon(this, g.image, appIcon, tint?.let { color }) { d ->
                    if (tint == null) d?.mutate()?.setTintList(null)
                }
            }, FrameLayout.LayoutParams(-1, -1))
            g.badge?.let { b -> badgeDot(box, b, inset = 0) }
        }
        v.addView(box, lp(px(imageDp), px(imageDp)))
        val size = ctx.resources.getDimension(R.dimen.car_tile_text)
        fun line(text: CharSequence?, color: Int) = textView(text, 0f, color).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            gravity = Gravity.CENTER_HORIZONTAL
            maxLines = 1
        }
        v.addView(line(CarModel.text(ctx, g.title), color), lp(-1, -2).apply { topMargin = px(8) })
        CarModel.text(ctx, g.text)?.let {
            v.addView(line(it, ctx.getColor(R.color.np_text2)), lp(-1, -2).apply { topMargin = px(5) })
        }
        return v
    }

    private fun badgeDot(box: FrameLayout, b: Badge, inset: Int) {
        if (b.hasDot()) box.addView(View(ctx).apply {
            background = ctx.getDrawable(R.drawable.bg_badge_count)?.mutate()?.apply { setTint(CarModel.color(b.dotColor, 0xFFF28B82.toInt())) }
        }, FrameLayout.LayoutParams(px(14), px(14), Gravity.TOP or Gravity.END).apply { setMargins(0, px(inset), px(inset), 0) })
    }

    /** Build whole lists at once: wanted when a scroll position is about to be restored. */
    var complete = false

    /**
     * Fills [parent] with a view per item. Only the first [first] are built right away, so that a
     * long list (a queue) shows without delay; the rest follow, a few at a time, once it is in.
     */
    private fun <T> addProgressively(parent: LinearLayout, items: List<T>, first: Int, view: (Int, T) -> View) {
        var next = 0
        fun add(count: Int) {
            val end = minOf(items.size, next + count)
            while (next < end) {
                parent.addView(try {
                    view(next, items[next])
                } catch (e: Exception) {
                    android.util.Log.w("TemplateRenderer", "can't render a row", e)
                    // Holds the row's place: rows are told apart by their position.
                    View(ctx).apply { layoutParams = lp(-1, 0) }
                })
                next++
            }
        }
        add(if (complete) items.size else first)
        if (next == items.size) return
        val compact = compactHeaders
        val portion = max(1, first / 4)
        parent.postDelayed(object : Runnable {
            override fun run() {
                val outer = compactHeaders
                compactHeaders = compact
                try { add(portion) } finally { compactHeaders = outer }
                if (next < items.size) parent.postOnAnimation(this)
            }
        }, REST_DELAY_MS)
    }

    /**
     * Narrowest cell (dp, gap included) per item size; as many as fit make a row. AA 18 shows four
     * extra-large section items per row on an 812dp wide panel.
     */
    private fun gridCell(size: Int) = if (isPortrait()) when (size) { GridTemplate.ITEM_SIZE_SMALL -> 110; else -> 160 } else when (size) {
        GridTemplate.ITEM_SIZE_SMALL -> 120
        GridTemplate.ITEM_SIZE_LARGE -> 190
        8 -> 280
        else -> 168
    }

    private fun gridItem(g: GridItem, circle: Boolean): View {
        // Cells carry 8dp of padding: 16dp gaps, and 24dp from the panel's edge to the art.
        val v = column().apply {
            setPadding(px(8), 0, px(8), px(16))
            g.onClickDelegate?.let { click -> setOnClickListener { sendToApp { click.sendClick(callbacks.done()) } } }
        }
        val box = FrameLayout(ctx)
        if (g.isLoading) {
            box.addView(spinner(), FrameLayout.LayoutParams(-1, px(120)))
        } else {
            val icon = g.imageType == GridItem.IMAGE_TYPE_ICON
            box.addView(SquareImageView(ctx).apply {
                this.circle = circle
                cornerRadius = ctx.resources.getDimension(R.dimen.car_grid_art_radius)
                scaleType = if (icon) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
                if (icon) { background = ctx.getDrawable(R.drawable.bg_category_tile); setPadding(px(28), px(28), px(28), px(28)) }
                CarModel.icon(this, g.image, appIcon)
            }, FrameLayout.LayoutParams(-1, -2))
            g.badge?.let { b -> badgeDot(box, b, inset = 6) }
        }
        box.foreground = ctx.getDrawable(R.drawable.bg_list_row)
        v.addView(box)
        val size = ctx.resources.getDimension(R.dimen.grid_title_text)
        fun line(text: CharSequence?, color: Int) = textView(text, 0f, color).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            maxLines = 1
        }
        v.addView(line(CarModel.text(ctx, g.title), white), lp(-1, -2).apply { topMargin = px(4) })
        CarModel.text(ctx, g.text)?.let { v.addView(line(it, ctx.getColor(R.color.np_text2))) }
        return v
    }

    // ---------------------------------------------------------------- header & actions

    private fun header(h: Header?, title: CarText?, headerAction: Action?, strip: ActionStrip?): View? {
        val start = h?.startHeaderAction ?: headerAction
        val t = CarModel.text(ctx, h?.title ?: title)
        val end = (h?.endHeaderActions ?: strip?.actions.orEmpty()).filterNot(::isPlayerAction)
        if (start == null && t == null && end.isEmpty()) return null
        if (compactHeaders) return toolbar().apply {
            if (start != null) addView(headerActionView(start).also {
                if (start.type == Action.TYPE_BACK && it is ImageButton) BackArrow.shape(it, dragsDown, px(14))
            })
            addView(textView(t, 22f, white).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                maxLines = 1
            }, lp(0, -2, 1f).apply { marginStart = px(12); marginEnd = px(12) })
            end.forEach { addView(actionView(it, toolbar = true)) }
        }
        // Android Auto 18's header: large title, outlined actions.
        val res = ctx.resources
        val portrait = isPortrait()
        val heading = textView(t, 0f, white).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.np_title_text))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            t?.let { callbacks.titleClick(it) }?.let { click -> setOnClickListener { click() } }
        }
        val barHeight = res.getDimensionPixelSize(R.dimen.np_bar_height)
        // Held upright, buttons beside the title can leave too little of it.
        return TitleHeader(ctx, heading, barHeight, wraps = portrait && end.isNotEmpty() && !t.isNullOrEmpty()).apply {
            layoutParams = lp(-1, barHeight)
            setPaddingRelative(px(12), 0, res.getDimensionPixelSize(R.dimen.np_bar_end), 0)
            if (start != null) addView(headerActionView(start).apply {
                if (start.type == Action.TYPE_BACK) {
                    setPadding(px(11), px(11), px(11), px(11))
                    (this as? ImageButton)?.let { BackArrow.shape(it, dragsDown, px(11)) }
                }
            })
            addView(heading, lp(0, -2, 1f).apply { marginStart = px(if (portrait) 8 else if (start == null) 18 else 30); marginEnd = px(16) })
            end.forEachIndexed { i, a ->
                val v = if (a.type == Action.TYPE_CUSTOM) {
                    val label = CarModel.text(ctx, a.title)
                    headerAction(a).createView(ctx, iconOnly = (portrait && end.size > 1) || (label?.length ?: 0) > 14)
                } else actionView(a, toolbar = true)
                if (i > 0) (v.layoutParams as? LinearLayout.LayoutParams)?.marginStart = px(if (portrait) 8 else 16)
                addView(v)
            }
        }
    }

    private fun headerAction(a: Action) = HeaderAction(
        title = CarModel.text(ctx, a.title),
        bindIcon = a.icon?.let { icon -> { v: ImageView -> CarModel.icon(v, icon, appIcon, ctx.getColor(R.color.np_text)) } },
        enabled = a.isEnabled,
        onClick = { actionClick(a) },
    )

    private fun headerActionView(a: Action): View = when (a.type) {
        Action.TYPE_APP_ICON -> appButton(px(36)).also { it.layoutParams = lp(px(56), px(56)) }
        Action.TYPE_BACK -> iconButton(R.drawable.ic_back) {
            val delegate = a.onClickDelegate
            if (delegate != null) sendToApp { delegate.sendClick(callbacks.done()) } else callbacks.onBack()
        }
        else -> actionView(a, toolbar = true)
    }

    private fun actionClick(a: Action) {
        when {
            a.type == Action.TYPE_MEDIA_PLAYBACK && a.onClickDelegate == null -> callbacks.showPlayback()
            a.type == Action.TYPE_BACK && a.onClickDelegate == null -> callbacks.onBack()
            else -> sendToApp { a.onClickDelegate?.sendClick(callbacks.done()) }
        }
    }

    private fun actionView(a: Action, toolbar: Boolean, floating: Boolean = false, iconSize: Int = 24): View {
        val title = CarModel.text(ctx, a.title)
        val click: () -> Unit = { actionClick(a) }
        val v: View = if (a.type == Action.TYPE_MEDIA_PLAYBACK) {
            // Android Auto's "now playing" button: animated bars.
            FrameLayout(ctx).apply {
                background = ctx.getDrawable(R.drawable.bg_round_button)
                addView(EqualizerView(ctx).apply { playing = callbacks.isPlaying() }, FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER))
                layoutParams = lp(px(56), px(56))
                setOnClickListener { click() }
            }
        } else if (title == null || (toolbar && a.icon != null && title.length > 14)) {
            iconButton(0, a.icon, floating, click)
        } else {
            pill(title, primary = a.flags and Action.FLAG_PRIMARY != 0, icon = a.icon, bg = a.backgroundColor?.takeIf { it.type != CarColor.TYPE_DEFAULT }?.let { CarModel.color(it) }, iconDp = iconSize, onClick = click)
        }
        if (!a.isEnabled) { v.isEnabled = false; v.alpha = 0.4f }
        return v
    }

    private fun actionButtons(actions: List<Action>, center: Boolean) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = if (center) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(px(24), px(8), px(24), px(16))
        actions.forEachIndexed { i, a ->
            addView(actionView(a, toolbar = false), lp(-2, -2).apply { if (i > 0) marginStart = px(12) })
        }
    }

    /** Android Auto's floating buttons, bottom end. Now-playing shows only while there is media. */
    /**
     * Notes [content]'s floating buttons with it, for the screen to show over the pages
     * ([fabsOf]): inside the page they would move with it in every transition.
     */
    private fun withFabs(content: View, actions: List<Action>): View {
        val shown = actions.filter { it.type != Action.TYPE_MEDIA_PLAYBACK || callbacks.hasMedia() }
        if (shown.isEmpty()) return content
        content.setTag(R.id.fabs, LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val size = ctx.resources.getDimensionPixelSize(R.dimen.fab_size)
            // The now-playing button sits below the others.
            shown.sortedBy { it.type == Action.TYPE_MEDIA_PLAYBACK }.forEachIndexed { i, a ->
                addView(fab(a), lp(size, size).apply { if (i > 0) topMargin = px(17) })
            }
        })
        return content
    }

    /** The floating buttons of [page], if it has any. */
    fun fabsOf(page: View): View? = (page.getTag(R.id.fabs) as? View)
        // Not into lists: their entries have none, and may be many.
        ?: (page as? ViewGroup)?.takeIf { it !is RecyclerView }?.let { g ->
            (0 until g.childCount).firstNotNullOfOrNull { fabsOf(g.getChildAt(it)) }
        }

    /** The height of the bars above [page]'s entries. */
    fun topBarHeight(page: View): Int {
        val bars = headersOf(page)
        if (bars.isEmpty()) return 0
        val group = page as ViewGroup
        val content = group.indexOfChild(body(page))
        return bars.filter { group.indexOfChild(it) < content }.sumOf { max(0, it.layoutParams.height) }
    }

    /** The height of the bars along [page]'s bottom edge. */
    fun bottomBarHeight(page: View): Int {
        val bars = headersOf(page)
        if (bars.isEmpty()) return 0
        val group = page as ViewGroup
        val content = group.indexOfChild(body(page))
        return bars.filter { group.indexOfChild(it) > content }.sumOf { max(0, it.layoutParams.height) }
    }

    private fun fab(a: Action): View {
        val fill = CarModel.color(a.backgroundColor, ctx.getColor(R.color.car_accent))
        val glyph = MediaAccent.fixed(fill).onLight
        if (a.type == Action.TYPE_MEDIA_PLAYBACK) return FrameLayout(ctx).apply {
            background = ctx.getDrawable(R.drawable.bg_fab_now_playing)?.mutate()
            backgroundTintList = ColorStateList.valueOf(fill)
            contentDescription = ctx.getString(R.string.now_playing)
            addView(EqualizerView(ctx).apply { color = glyph; playing = callbacks.isPlaying() }, FrameLayout.LayoutParams(px(20), px(14), Gravity.CENTER))
            setOnClickListener { actionClick(a) }
        }
        return ImageButton(ctx).apply {
            background = ctx.getDrawable(R.drawable.bg_play_button)?.mutate()?.apply { setTint(fill) }
            contentDescription = CarModel.text(ctx, a.title)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(px(16), px(16), px(16), px(16))
            a.icon?.let { CarModel.icon(this, it, appIcon) }
            imageTintList = ColorStateList.valueOf(glyph)
            setOnClickListener { actionClick(a) }
        }
    }

    private fun pill(
        text: CharSequence, primary: Boolean, icon: CarIcon? = null, bg: Int? = null, iconDp: Int = 24,
        onClick: () -> Unit,
    ) =
        MaterialButton(ctx).apply {
            this.text = text
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isAllCaps = false
            letterSpacing = 0f
            textSize = 18f
            minHeight = px(56)
            insetTop = 0; insetBottom = 0
            cornerRadius = px(999)
            setPadding(px(28), 0, px(28), 0)
            val fill = bg ?: ctx.getColor(if (primary) R.color.car_accent else R.color.car_fab_secondary)
            backgroundTintList = ColorStateList.valueOf(fill)
            setTextColor(if (primary || bg != null) 0xFF202124.toInt() else ctx.getColor(R.color.np_text))
            if (icon != null) {
                CarModel.icon(ImageView(ctx), icon, appIcon) { d -> this.icon = d; iconSize = px(iconDp) }
            }
            setOnClickListener { onClick() }
        }

    private fun iconButton(res: Int, icon: CarIcon? = null, floating: Boolean = false, onClick: () -> Unit) = ImageButton(ctx).apply {
        background = ctx.getDrawable(if (floating) R.drawable.bg_rail_button else R.drawable.bg_round_button)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(px(14), px(14), px(14), px(14))
        if (icon != null) CarModel.icon(this, icon, appIcon, white) else { setImageResource(res); imageTintList = ColorStateList.valueOf(white) }
        setOnClickListener { onClick() }
        val touch = ctx.resources.getDimensionPixelSize(R.dimen.touch)
        layoutParams = lp(touch, touch)
    }

    // ---------------------------------------------------------------- small view helpers

    /** A screen: its [header] (or bottom tab bar, with [atBottom]) and the [body] taking the rest. */
    private fun page(header: View?, atBottom: Boolean = false, body: () -> View) = column().apply {
        header?.let { it.tag = HEADER_TAG; addView(it, lp(-1, it.layoutParams.height)) }
        addView(body(), if (atBottom) 0 else childCount, lp(-1, 0, 1f))
    }

    /** A page without its header or tab bar (the whole view if it has neither): the part that fades. */
    fun body(v: View): View {
        val bars = headersOf(v)
        if (bars.isEmpty()) return v
        val page = v as ViewGroup
        return (0 until page.childCount).map(page::getChildAt).filter { it !in bars }.singleOrNull() ?: v
    }

    /** The page's header and tab bar. */
    fun headersOf(v: View): List<View> =
        (v as? ViewGroup)?.let { page -> (0 until page.childCount).map(page::getChildAt).filter { it.tag == HEADER_TAG } }.orEmpty()

    fun isLoading(v: View) = v.findViewWithTag<View>(LOADING_TAG) != null

    private fun stripHeader(v: ViewGroup): View {
        if (v.childCount > 1 && v.getChildAt(0).tag == HEADER_TAG) v.removeViewAt(0)
        return v
    }

    private fun toolbar() = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(8), 0, px(8), 0)
        layoutParams = lp(-1, px(64))
    }

    private fun sectionHeader(text: CharSequence?) = textView(text, 20f, white).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (compactHeaders) setPadding(px(12), px(24), px(12), px(8)) else {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, ctx.resources.getDimension(R.dimen.section_text))
            setPadding(px(16), px(9), px(16), px(8))
        }
        isVisible = text != null
    }

    /** An empty list's or section's message. */
    private fun emptyText(text: CharSequence?) = textView(text, 18f, text2).apply {
        if (compactHeaders) setPadding(px(12), px(16), px(12), px(16)) else {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, ctx.resources.getDimension(R.dimen.section_text))
            setTextColor(ctx.getColor(R.color.car_empty_text))
            setPadding(px(24), px(13), px(24), px(16))
        }
    }

    private fun scroll(child: View, barInset: Int = BAR_INSET) = ScrollView(ctx).apply {
        isVerticalScrollBarEnabled = true
        // Android Auto's thin, always visible bar, a little off the panel's edge.
        isScrollbarFadingEnabled = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            verticalScrollbarThumbDrawable = InsetDrawable(ctx.getDrawable(R.drawable.scrollbar_thumb), 0, 0, px(barInset), 0)
            scrollBarSize = px(barInset + 4)
        }
        scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
        isFillViewport = true
        clipToPadding = false
        tag = SCROLL_TAG
        addView(child)
    }

    private fun spinner() = FrameLayout(ctx).apply {
        tag = LOADING_TAG
        addView(LoadingRows(ctx), FrameLayout.LayoutParams(-1, -1))
    }

    private fun centeredText(text: CharSequence?) = FrameLayout(ctx).apply {
        addView(textView(text, 20f, white).apply { gravity = Gravity.CENTER; setPadding(px(32), px(32), px(32), px(32)) },
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    }

    private fun column() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private fun textView(text: CharSequence?, sp: Float, color: Int) = TextView(ctx).apply {
        this.text = text
        // Set again, which redraws it, once pictures within it have been read.
        CarModel.whenIconsArrive(text) { if (this.text.toString() == text.toString()) this.text = text }
        textSize = sp
        setTextColor(color)
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)

    private fun showKeyboard(v: View) =
        ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(v, 0)

    private fun hideKeyboard(v: View) =
        ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0)

    companion object {
        const val SCROLL_TAG = "car_scroll"
        private const val HEADER_TAG = "car_header"
        private const val LOADING_TAG = "car_loading"
        private const val FIRST_ROWS = 8
        private const val PLACE_LOADING_HEIGHT = 300
        /** Between a card over a map and the edges. */
        private const val CARD_MARGIN = 12
        private const val LIST_CARD_WIDTH = 400
        /** Android Auto 18's direction and arrival cards. */
        private const val NAV_CARD_WIDTH = 288
        private val NAV_BLUE = 0xFF1553A8.toInt()
        private const val NEXT_STEP_SHADE = 0.34f
        private const val STEP_SP = 21f
        /** The buttons over a map: their size, and how far they keep from the edges. */
        private const val MAP_BUTTON = 56
        private const val MAP_BUTTON_EDGE = 12
        /** As long as the buttons over a map take to fade. */
        private const val CARD_FADE_MS = 300L
        /** The thin scrollbar's distance from the edge. */
        private const val BAR_INSET = 8
        private const val PANE_BAR_INSET = 25
        // A grid template's pictures and narrowest cells in dp. AA 18: 64dp pictures, four cells
        // on an 811dp panel. The two larger sizes are not measured.
        private const val TILE_IMAGE = 64
        private const val TILE_IMAGE_MEDIUM = 96
        private const val TILE_IMAGE_LARGE = 128
        private const val TILE_CELL = 190
        private const val TILE_CELL_PORTRAIT = 150
        private const val PANE_ICON = 37
        /** The height of a pane's picture in a card over a map. Not measured on AA. */
        private const val CARD_PANE_IMAGE = 160
        private const val CARD_PANE_IMAGE_UPRIGHT = 120
        /** Between a pane row's picture and its texts. */
        private const val PANE_ICON_GAP = 24
        /** Added to the padding at the end, to leave some 76 dp free of text. */
        private const val PANE_TEXT_ROOM = 48
        private const val PANE_BUTTON_ICON = 32
        private const val PANE_BUTTON_ICON_GAP = 14
        private const val ROW_SEEN_SHARE = 0.4f
        private const val ROWS_SCROLL_MS = 120L
        private const val ROWS_SETTLE_MS = 150L
        /** A pane's picture: its largest share of the width, or (upright) the room left beside it. */
        private const val PANE_IMAGE_SHARE = 0.26f
        private const val PANE_IMAGE_INSET = 0.17f
        /** After the screen's entrance. */
        private const val REST_DELAY_MS = 260L
    }
}
