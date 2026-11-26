@file:SuppressLint("RestrictedApi")

package de.marcely.testauto.carapp

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.car.app.OnDoneCallback
import androidx.car.app.media.model.MediaPlaybackTemplate
import androidx.car.app.model.GridSection
import androidx.car.app.model.RowSection
import androidx.car.app.model.Section
import androidx.car.app.model.SectionedItemTemplate
import androidx.car.app.serialization.Bundleable
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import de.marcely.testauto.EqualizerView
import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.Header
import androidx.car.app.model.Item
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.LongMessageTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.PlaceListMapTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.TabTemplate
import androidx.car.app.model.Template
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
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.TravelEstimate
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import androidx.appcompat.widget.SwitchCompat
import de.marcely.testauto.R
import de.marcely.testauto.SquareImageView
import kotlin.math.max

/**
 * Turns Car App Library templates into Android Auto-looking views: header bar with back / app
 * icon, title and action strip; rows with image, texts, toggles and decorations; grids; panes;
 * centered messages; search; tabs; sign-in; and map templates as cards over the app's surface.
 */
class TemplateRenderer(
    private val activity: AppCompatActivity,
    private val appIcon: Bitmap?,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        /** Standard back: the host asks the app to pop its screen. */
        fun onBack()
        fun done(): OnDoneCallback
        fun openConversation(item: ConversationItem)
        fun openUrl(url: String)
        /** Android Auto's playback view for templated media apps (null if none yet). */
        fun playbackView(): View?
        /** The standard "now playing" action: show the playback view. */
        fun showPlayback()
    }

    private val ctx = activity
    private val dp = ctx.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val text2 = ctx.getColor(R.color.car_text2)

    /** Map-style templates draw the app's own surface behind their cards. */
    fun usesSurface(t: Template) = t is NavigationTemplate || t is MapTemplate || t is MapWithContentTemplate ||
        t is PlaceListNavigationTemplate || t is RoutePreviewNavigationTemplate

    fun isMapTemplate(t: Template) = usesSurface(t) || t is PlaceListMapTemplate

    /** Renders [t]; a screen this host can't draw shows a message instead of crashing. */
    fun render(t: Template): View = try {
        renderOrThrow(t)
    } catch (e: Exception) {
        android.util.Log.w("TemplateRenderer", "can't render ${t.javaClass.simpleName}", e)
        centeredText(ctx.getString(R.string.cal_render_failed, t.javaClass.simpleName, e.javaClass.simpleName))
    }

    private fun renderOrThrow(t: Template): View = when (t) {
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
        is NavigationTemplate -> navigation(t)
        is MapWithContentTemplate -> mapOverlay(t.contentTemplate.let { content ->
            if (content is NavigationTemplate) null else render(content)
        }, t.actionStrip, t.mapController?.mapActionStrip)
        is MapTemplate -> mapOverlay(column().apply {
            header(t.header, null, null, null)?.let { addView(it) }
            t.pane?.let { addView(paneBody(it, compact = true)) }
            t.itemList?.let { addView(itemList(it), lp(-1, -2)) }
        }, t.actionStrip, t.mapController?.mapActionStrip)
        is PlaceListMapTemplate -> mapOverlay(column().apply {
            header(null, t.title, t.headerAction, null)?.let { addView(it) }
            addView(if (t.isLoading) spinner() else scroll(itemList(t.itemList)), lp(-1, 0, 1f))
        }, t.actionStrip, null)
        is PlaceListNavigationTemplate -> mapOverlay(column().apply {
            header(t.header, t.title, t.headerAction, null)?.let { addView(it) }
            addView(if (t.isLoading) spinner() else scroll(itemList(t.itemList)), lp(-1, 0, 1f))
        }, t.actionStrip, t.mapActionStrip)
        is RoutePreviewNavigationTemplate -> mapOverlay(column().apply {
            header(t.header, t.title, t.headerAction, null)?.let { addView(it) }
            addView(if (t.isLoading) spinner() else scroll(itemList(t.itemList)), lp(-1, 0, 1f))
            t.navigateAction?.let { addView(actionButtons(listOf(it), center = false), lp(-1, -2)) }
        }, t.actionStrip, t.mapActionStrip)
        else -> unsupported(t)
    }

    // ---------------------------------------------------------------- templates

    private fun list(t: ListTemplate): View = page(header(t.header, t.title, t.headerAction, t.actionStrip)) {
        if (t.isLoading) return@page spinner()
        val body = column().apply { setPadding(px(16), 0, px(16), px(16)) }
        val single = t.singleList
        if (single != null) {
            body.addView(itemList(single))
        } else {
            for (section in t.sectionedLists) {
                body.addView(sectionHeader(CarModel.text(ctx, section.header)))
                body.addView(itemList(section.itemList))
            }
        }
        withFabs(scroll(body), t.actions)
    }

    private fun grid(t: GridTemplate): View = page(header(t.header, t.title, t.headerAction, t.actionStrip)) {
        if (t.isLoading) return@page spinner()
        val list = t.singleList ?: return@page spinner()
        val items = list.items.filterIsInstance<GridItem>()
        if (items.isEmpty()) return@page centeredText(CarModel.text(ctx, list.noItemsMessage))
        val body = column().apply { setPadding(px(16), 0, px(16), px(16)) }
        body.addView(gridRows(items, t.itemSize, t.itemImageShape == 2))
        notifyVisible(list, items.size)
        withFabs(scroll(body), t.actions)
    }

    private fun pane(t: PaneTemplate): View = page(header(t.header, t.title, t.headerAction, t.actionStrip)) {
        paneBody(t.pane, compact = false)
    }

    private fun paneBody(p: Pane, compact: Boolean): View {
        if (p.isLoading) return spinner()
        val rows = column().apply { setPadding(px(16), 0, px(16), px(8)) }
        p.rows.forEach { rows.addView(row(it, null, -1)) }
        val content = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        content.addView(scroll(rows), lp(0, -1, 1f))
        val image = p.image
        if (image != null && !compact) {
            content.addView(SquareImageView(ctx).apply {
                cornerRadius = px(16).toFloat()
                scaleType = ImageView.ScaleType.CENTER_CROP
                CarModel.icon(this, image, appIcon)
            }, LinearLayout.LayoutParams(-2, -1).apply { setMargins(px(8), px(8), px(24), px(24)) })
        }
        return column().apply {
            addView(content, lp(-1, 0, 1f))
            if (p.actions.isNotEmpty()) addView(actionButtons(p.actions, center = false), lp(-1, -2))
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

    private fun search(t: SearchTemplate): View {
        val field = EditText(ctx).apply {
            background = ctx.getDrawable(R.drawable.bg_pill)
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            compoundDrawablePadding = px(12)
            compoundDrawableTintList = ColorStateList.valueOf(text2)
            setPadding(px(18), 0, px(18), 0)
            hint = t.searchHint
            setText(t.initialSearchText)
            setTextColor(white)
            setHintTextColor(text2)
            textSize = 18f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            val cb = t.searchCallbackDelegate
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { cb.sendSearchTextChanged(s.toString(), callbacks.done()) }
            })
            setOnEditorActionListener { v, id, _ ->
                if (id == EditorInfo.IME_ACTION_SEARCH) { cb.sendSearchSubmitted(v.text.toString(), callbacks.done()); hideKeyboard(v); true } else false
            }
        }
        val bar = toolbar().apply {
            t.headerAction?.let { addView(headerActionView(it)) }
            addView(field, lp(0, px(48), 1f).apply { marginStart = px(8); marginEnd = px(8) })
            t.actionStrip?.actions?.forEach { addView(actionView(it, toolbar = true)) }
        }
        if (t.isShowKeyboardByDefault) field.post { field.requestFocus(); showKeyboard(field) }
        return page(bar) {
            when {
                t.isLoading -> spinner()
                t.itemList != null -> scroll(itemList(t.itemList!!).apply { setPadding(px(16), 0, px(16), px(16)) })
                else -> View(ctx)
            }
        }
    }

    private fun tabs(t: TabTemplate): View {
        val bar = toolbar().apply {
            // Newer apps may leave the header action out; the getter then throws.
            (runCatching { t.headerAction }.getOrNull() ?: Action.APP_ICON).let { addView(headerActionView(it)) }
            val strip = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            for (tab in t.tabs) {
                val v = activity.layoutInflater.inflate(R.layout.item_tab, strip, false)
                v.findViewById<TextView>(R.id.tab_label).text = CarModel.text(ctx, tab.title)
                CarModel.icon(v.findViewById(R.id.tab_icon), tab.icon, appIcon)
                val selected = tab.contentId == t.activeTabContentId
                v.isSelected = selected
                v.alpha = if (selected) 1f else 0.7f
                v.setOnClickListener { if (!selected) t.tabCallbackDelegate.sendTabSelected(tab.contentId, callbacks.done()) }
                strip.addView(v)
            }
            addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(strip) }, lp(0, -1, 1f).apply { marginStart = px(8) })
        }
        return page(bar) {
            if (t.isLoading) return@page spinner()
            // Tab content templates carry no header of their own; render their body only.
            when (val inner = t.tabContents.template) {
                is ListTemplate -> (list(inner) as ViewGroup).let { stripHeader(it) }
                is GridTemplate -> (grid(inner) as ViewGroup).let { stripHeader(it) }
                is MessageTemplate -> (message(inner) as ViewGroup).let { stripHeader(it) }
                is PaneTemplate -> (pane(inner) as ViewGroup).let { stripHeader(it) }
                else -> render(inner)
            }
        }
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
                        override fun afterTextChanged(s: Editable?) { m.inputCallbackDelegate.sendInputTextChanged(s.toString(), callbacks.done()) }
                    })
                    setOnEditorActionListener { v, _, _ -> m.inputCallbackDelegate.sendInputSubmitted(v.text.toString(), callbacks.done()); hideKeyboard(v); true }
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

    /** Sections of rows or grid items whose contents the app streams in on request. */
    private fun sectioned(t: SectionedItemTemplate): View = page(header(t.header, null, null, null)) {
        if (t.isLoading) return@page spinner()
        val body = column().apply { setPadding(px(16), 0, px(16), px(16)) }
        for (section in t.sections) {
            CarModel.text(ctx, section.title)?.let { body.addView(sectionHeader(it)) }
            val holder = column()
            body.addView(holder)
            loadSection(section, holder)
        }
        withFabs(scroll(body), t.actions)
    }

    private fun loadSection(section: Section<*>, holder: LinearLayout) {
        val delegate = section.itemsDelegate
        val size = delegate.size
        if (size == 0) {
            holder.addView(textView(CarModel.text(ctx, section.noItemsMessage), 18f, text2).apply { setPadding(px(12), px(16), px(12), px(16)) })
            return
        }
        holder.addView(spinner(), lp(-1, px(96)))
        delegate.requestItemRange(0, size - 1, object : OnDoneCallback {
            override fun onSuccess(response: Bundleable?) {
                val items = try { response?.get() as? List<*> } catch (_: Exception) { null } ?: return
                activity.runOnUiThread {
                    holder.removeAllViews()
                    when (section) {
                        is GridSection -> holder.addView(gridRows(items.filterIsInstance<GridItem>(), section.itemSize,
                            section.itemImageShape == GridSection.ITEM_IMAGE_SHAPE_CIRCLE))
                        else -> {
                            val selectable = (section as? RowSection)?.isSelectionGroup == true
                            val initial = (section as? RowSection)?.initialSelectedIndex ?: -1
                            items.forEachIndexed { i, item ->
                                holder.addView(when (item) {
                                    is Row -> row(item, null, i, radio = if (selectable) i == initial else null)
                                    is ConversationItem -> conversation(item)
                                    is GridItem -> gridItem(item, false)
                                    else -> View(ctx)
                                })
                            }
                        }
                    }
                    section.onItemVisibilityChangedDelegate?.sendItemVisibilityChanged(0, size - 1, callbacks.done())
                }
            }
        })
    }

    /** Templated media apps: their header over Android Auto's playback view. */
    private fun mediaPlayback(t: MediaPlaybackTemplate): View {
        val panel = callbacks.playbackView() ?: return spinner()
        (panel.parent as? ViewGroup)?.removeView(panel)
        panel.visibility = View.VISIBLE
        val headerView = header(t.header, null, null, null)
        return FrameLayout(ctx).apply {
            addView(panel, FrameLayout.LayoutParams(-1, -1))
            headerView?.let { addView(it, FrameLayout.LayoutParams(-1, px(64))) }
        }
    }

    private fun qrCode(text: String, size: Int): Bitmap {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    private fun navigation(t: NavigationTemplate): View {
        val card = column().apply {
            background = ctx.getDrawable(R.drawable.bg_card_panel)
            setPadding(px(20), px(16), px(20), px(16))
            when (val info = t.navigationInfo) {
                is RoutingInfo -> if (info.isLoading) addView(spinner()) else {
                    val step = info.currentStep
                    val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    top.addView(ImageView(ctx).apply {
                        val icon = step?.maneuver?.icon
                        if (icon != null) CarModel.icon(this, icon, appIcon) else setImageResource(R.drawable.ic_turn)
                    }, lp(px(56), px(56)))
                    top.addView(textView(CarModel.distance(info.currentDistance), 30f, white).apply { typeface = Typeface.DEFAULT_BOLD },
                        lp(-2, -2).apply { marginStart = px(16) })
                    addView(top)
                    (CarModel.text(ctx, step?.cue) ?: CarModel.text(ctx, step?.road))?.let {
                        addView(textView(it, 20f, white).apply { maxLines = 2 }, lp(-1, -2).apply { topMargin = px(8) })
                    }
                    info.nextStep?.let { next ->
                        addView(textView(ctx.getString(R.string.cal_then, CarModel.text(ctx, next.cue) ?: ""), 15f, text2), lp(-1, -2).apply { topMargin = px(6) })
                    }
                }
                is MessageInfo -> {
                    info.image?.let { addView(ImageView(ctx).apply { CarModel.icon(this, it, appIcon) }, lp(px(48), px(48))) }
                    addView(textView(CarModel.text(ctx, info.title), 22f, white))
                    CarModel.text(ctx, info.text)?.let { addView(textView(it, 16f, text2)) }
                }
            }
        }
        val overlay = FrameLayout(ctx)
        if (t.navigationInfo != null) overlay.addView(card, FrameLayout.LayoutParams(px(360), -2, Gravity.TOP or Gravity.START).apply { setMargins(px(16), px(16), 0, 0) })
        t.destinationTravelEstimate?.let { overlay.addView(estimate(it), FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(px(16), 0, 0, px(16)) }) }
        addStrips(overlay, t.actionStrip, t.mapActionStrip)
        return overlay
    }

    private fun estimate(e: TravelEstimate) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = ctx.getDrawable(R.drawable.bg_card_panel)
        setPadding(px(20), px(12), px(20), px(12))
        addView(textView(CarModel.time(ctx, e.arrivalTimeAtDestination), 22f, white).apply { typeface = Typeface.DEFAULT_BOLD })
        if (e.remainingTimeSeconds >= 0) {
            addView(textView(CarModel.duration(e.remainingTimeSeconds), 18f, CarModel.color(e.remainingTimeColor, 0xFF81C995.toInt())), lp(-2, -2).apply { marginStart = px(16) })
        }
        addView(textView(CarModel.distance(e.remainingDistance), 18f, CarModel.color(e.remainingDistanceColor, text2)), lp(-2, -2).apply { marginStart = px(16) })
    }

    /** A content card on the left over the map, with strips at the right like Android Auto. */
    private fun mapOverlay(content: View?, strip: ActionStrip?, mapStrip: ActionStrip?): View {
        val overlay = FrameLayout(ctx)
        if (content != null) {
            content.background = ctx.getDrawable(R.drawable.bg_card_panel)
            content.clipToOutline = true
            // Landscape: a card on the left; portrait: a card along the bottom half.
            val portrait = ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
            overlay.addView(content, if (portrait)
                FrameLayout.LayoutParams(-1, (ctx.resources.displayMetrics.heightPixels * 0.45f).toInt(), Gravity.BOTTOM).apply { setMargins(px(16), 0, px(16), px(16)) }
            else FrameLayout.LayoutParams(px(400), -1, Gravity.START).apply { setMargins(px(16), px(16), 0, px(16)) })
        }
        addStrips(overlay, strip, mapStrip)
        return overlay
    }

    private fun addStrips(overlay: FrameLayout, strip: ActionStrip?, mapStrip: ActionStrip?) {
        strip?.let {
            overlay.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                it.actions.forEach { a -> addView(actionView(a, toolbar = true, floating = true)) }
            }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, px(16), px(16), 0) })
        }
        mapStrip?.let {
            overlay.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                it.actions.forEach { a -> addView(actionView(a, toolbar = true, floating = true), lp(-2, -2).apply { topMargin = px(8) }) }
            }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = px(16) })
        }
    }

    private fun unsupported(t: Template): View = centeredText(ctx.getString(R.string.cal_unsupported, t.javaClass.simpleName))

    // ---------------------------------------------------------------- items

    private fun itemList(list: ItemList?): LinearLayout {
        val col = column()
        if (list == null) return col
        val items = list.items
        if (items.isEmpty()) {
            col.addView(textView(CarModel.text(ctx, list.noItemsMessage), 18f, text2).apply { setPadding(px(12), px(24), px(12), px(24)) })
            return col
        }
        items.forEachIndexed { i, item ->
            col.addView(when (item) {
                is Row -> row(item, list, i)
                is ConversationItem -> conversation(item)
                is GridItem -> gridItem(item, false)
                else -> textView(item.toString(), 14f, text2)
            })
        }
        notifyVisible(list, items.size)
        return col
    }

    private fun notifyVisible(list: ItemList, count: Int) {
        if (count > 0) list.onItemVisibilityChangedDelegate?.sendItemVisibilityChanged(0, count - 1, callbacks.done())
    }

    private fun row(r: Row, list: ItemList?, index: Int, radio: Boolean? = null): View {
        val v = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(76)
            setPadding(px(12), px(8), px(12), px(8))
            background = ctx.getDrawable(R.drawable.bg_list_row)
        }
        val selectable = list?.onSelectedDelegate != null
        if (selectable || radio != null) {
            v.addView(RadioButton(ctx).apply {
                isChecked = radio ?: (list!!.selectedIndex == index)
                isClickable = false
                buttonTintList = ColorStateList.valueOf(ctx.getColor(R.color.car_accent))
            }, lp(-2, -2).apply { marginEnd = px(8) })
        }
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
        texts.addView(textView(CarModel.text(ctx, r.title), 19f, white).apply { maxLines = 2 })
        r.texts.take(2).forEach { t ->
            CarModel.text(ctx, t)?.let { texts.addView(textView(it, 15f, text2).apply { maxLines = 2 }, lp(-1, -2).apply { topMargin = px(2) }) }
        }
        v.addView(texts, lp(0, -2, 1f))
        if (r.numericDecoration != Row.NO_DECORATION) {
            v.addView(textView(r.numericDecoration.toString(), 14f, 0xFF202124.toInt()).apply {
                background = ctx.getDrawable(R.drawable.bg_badge_count)
                gravity = Gravity.CENTER
                minWidth = px(28)
                setPadding(px(8), px(2), px(8), px(2))
            }, lp(-2, -2).apply { marginStart = px(12) })
        }
        r.actions.forEach { v.addView(actionView(it, toolbar = true), lp(-2, -2).apply { marginStart = px(4) }) }
        r.endImage?.let { v.addView(ImageView(ctx).apply { CarModel.icon(this, it, appIcon) }, lp(px(32), px(32)).apply { marginStart = px(12) }) }
        r.toggle?.let { toggle ->
            v.addView(SwitchCompat(ctx).apply {
                isChecked = toggle.isChecked
                isEnabled = toggle.isEnabled
                setOnCheckedChangeListener { _, checked -> toggle.onCheckedChangeDelegate.sendCheckedChange(checked, callbacks.done()) }
            }, lp(-2, -2).apply { marginStart = px(12) })
            if (r.onClickDelegate == null) v.setOnClickListener { (v.getChildAt(v.childCount - 1) as SwitchCompat).toggle() }
        }
        if (r.isBrowsable) {
            v.addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_chevron); imageTintList = ColorStateList.valueOf(text2)
            }, lp(px(28), px(28)).apply { marginStart = px(8) })
        }
        val click = r.onClickDelegate
        when {
            selectable -> v.setOnClickListener { list!!.onSelectedDelegate!!.sendSelected(index, callbacks.done()) }
            click != null -> v.setOnClickListener { click.sendClick(callbacks.done()) }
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

    private fun gridRows(items: List<GridItem>, itemSize: Int, circle: Boolean): View {
        val cfg = ctx.resources.configuration
        val railDp = if (cfg.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE && de.marcely.testauto.CarRail.Settings.showRail(ctx))
            ctx.resources.getDimension(R.dimen.rail_width) / dp else 0f
        val availDp = cfg.screenWidthDp - railDp - 32
        val minCell = when (itemSize) { GridTemplate.ITEM_SIZE_SMALL -> 120; GridTemplate.ITEM_SIZE_LARGE -> 220; 8 -> 280; else -> 168 }
        val cols = max(2, (availDp / minCell).toInt())
        val body = column()
        items.chunked(cols).forEach { rowItems ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            rowItems.forEach { row.addView(gridItem(it, circle), lp(0, -2, 1f)) }
            repeat(cols - rowItems.size) { row.addView(View(ctx), lp(0, 0, 1f)) }
            body.addView(row)
        }
        return body
    }

    private fun gridItem(g: GridItem, circle: Boolean): View {
        val v = column().apply {
            setPadding(px(10), px(10), px(10), px(10))
            background = ctx.getDrawable(R.drawable.bg_list_row)
            g.onClickDelegate?.let { click -> setOnClickListener { click.sendClick(callbacks.done()) } }
        }
        val box = FrameLayout(ctx)
        if (g.isLoading) {
            box.addView(spinner(), FrameLayout.LayoutParams(-1, px(120)))
        } else {
            val icon = g.imageType == GridItem.IMAGE_TYPE_ICON
            box.addView(SquareImageView(ctx).apply {
                this.circle = circle
                cornerRadius = px(12).toFloat()
                scaleType = if (icon) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
                if (icon) { background = ctx.getDrawable(R.drawable.bg_category_tile); setPadding(px(28), px(28), px(28), px(28)) }
                CarModel.icon(this, g.image, appIcon)
            }, FrameLayout.LayoutParams(-1, -2))
            g.badge?.let { b ->
                if (b.hasDot()) box.addView(View(ctx).apply {
                    background = ctx.getDrawable(R.drawable.bg_badge_count)?.mutate()?.apply { setTint(CarModel.color(b.dotColor, 0xFFF28B82.toInt())) }
                }, FrameLayout.LayoutParams(px(14), px(14), Gravity.TOP or Gravity.END).apply { setMargins(0, px(6), px(6), 0) })
            }
        }
        v.addView(box)
        v.addView(textView(CarModel.text(ctx, g.title), 17f, white).apply { gravity = Gravity.CENTER_HORIZONTAL }, lp(-1, -2).apply { topMargin = px(8) })
        CarModel.text(ctx, g.text)?.let { v.addView(textView(it, 14f, text2).apply { gravity = Gravity.CENTER_HORIZONTAL }) }
        return v
    }

    // ---------------------------------------------------------------- header & actions

    private fun header(h: Header?, title: CarText?, headerAction: Action?, strip: ActionStrip?): View? {
        val start = h?.startHeaderAction ?: headerAction
        val t = CarModel.text(ctx, h?.title ?: title)
        val end = h?.endHeaderActions ?: strip?.actions.orEmpty()
        if (start == null && t == null && end.isEmpty()) return null
        return toolbar().apply {
            if (start != null) addView(headerActionView(start))
            addView(textView(t, 22f, white).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, lp(0, -2, 1f).apply { marginStart = px(12); marginEnd = px(12) })
            end.forEach { addView(actionView(it, toolbar = true)) }
        }
    }

    private fun headerActionView(a: Action): View = when (a.type) {
        Action.TYPE_APP_ICON -> FrameLayout(ctx).apply {
            addView(SquareImageView(ctx).apply { circle = true; setImageBitmap(appIcon) }, FrameLayout.LayoutParams(px(36), px(36), Gravity.CENTER))
        }.also { it.layoutParams = lp(px(56), px(56)) }
        Action.TYPE_BACK -> iconButton(R.drawable.ic_back) { a.onClickDelegate?.sendClick(callbacks.done()) ?: callbacks.onBack() }
        else -> actionView(a, toolbar = true)
    }

    private fun actionView(a: Action, toolbar: Boolean, floating: Boolean = false): View {
        val title = CarModel.text(ctx, a.title)
        val click: () -> Unit = {
            when {
                a.type == Action.TYPE_MEDIA_PLAYBACK -> callbacks.showPlayback()
                a.type == Action.TYPE_BACK && a.onClickDelegate == null -> callbacks.onBack()
                else -> a.onClickDelegate?.sendClick(callbacks.done())
            }
        }
        val v: View = if (a.type == Action.TYPE_MEDIA_PLAYBACK) {
            // Android Auto's "now playing" button: animated bars.
            FrameLayout(ctx).apply {
                background = ctx.getDrawable(R.drawable.bg_round_button)
                addView(EqualizerView(ctx).apply { playing = true }, FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER))
                layoutParams = lp(px(56), px(56))
                setOnClickListener { click() }
            }
        } else if (title == null || (toolbar && a.icon != null && title.length > 14)) {
            iconButton(0, a.icon, floating, click)
        } else {
            pill(title, primary = a.flags and Action.FLAG_PRIMARY != 0, icon = a.icon, bg = a.backgroundColor?.let { CarModel.color(it) }, onClick = click)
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

    private fun withFabs(content: View, actions: List<Action>): View {
        if (actions.isEmpty()) return content
        return FrameLayout(ctx).apply {
            addView(content)
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                actions.forEach { a ->
                    addView(iconButton(0, a.icon, floating = true) { a.onClickDelegate?.sendClick(callbacks.done()) }.apply {
                        background = ctx.getDrawable(R.drawable.bg_play_button)?.mutate()?.apply {
                            setTint(CarModel.color(a.backgroundColor, ctx.getColor(R.color.car_accent)))
                        }
                        (this as ImageButton).imageTintList = ColorStateList.valueOf(0xFF202124.toInt())
                    }, lp(px(64), px(64)).apply { topMargin = px(12) })
                }
            }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(24), px(24)) })
        }
    }

    private fun pill(text: CharSequence, primary: Boolean, icon: CarIcon? = null, bg: Int? = null, onClick: () -> Unit) =
        MaterialButton(ctx).apply {
            this.text = text
            isAllCaps = false
            letterSpacing = 0f
            textSize = 18f
            minHeight = px(56)
            insetTop = 0; insetBottom = 0
            cornerRadius = px(999)
            setPadding(px(28), 0, px(28), 0)
            val fill = bg ?: if (primary) ctx.getColor(R.color.car_accent) else ctx.getColor(R.color.car_surface2)
            backgroundTintList = ColorStateList.valueOf(fill)
            setTextColor(if (primary || bg != null) 0xFF202124.toInt() else white)
            if (icon != null) {
                val iv = ImageView(ctx)
                CarModel.icon(iv, icon, appIcon)
                iv.drawable?.let { this.icon = it; iconSize = px(24) }
            }
            setOnClickListener { onClick() }
        }

    private fun iconButton(res: Int, icon: CarIcon? = null, floating: Boolean = false, onClick: () -> Unit) = ImageButton(ctx).apply {
        background = ctx.getDrawable(if (floating) R.drawable.bg_rail_button else R.drawable.bg_round_button)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(px(14), px(14), px(14), px(14))
        if (icon != null) CarModel.icon(this, icon, appIcon, white) else { setImageResource(res); imageTintList = ColorStateList.valueOf(white) }
        setOnClickListener { onClick() }
        layoutParams = lp(px(56), px(56))
    }

    // ---------------------------------------------------------------- small view helpers

    private fun page(header: View?, body: () -> View) = column().apply {
        header?.let { addView(it, lp(-1, px(64))) }
        addView(body(), lp(-1, 0, 1f))
    }

    private fun stripHeader(v: ViewGroup): View {
        if (v.childCount > 1 && v.getChildAt(0).layoutParams.height == px(64)) v.removeViewAt(0)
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
        setPadding(px(12), px(24), px(12), px(8))
        isVisible = text != null
    }

    private fun scroll(child: View) = ScrollView(ctx).apply {
        isVerticalScrollBarEnabled = true
        isFillViewport = true
        clipToPadding = false
        tag = SCROLL_TAG
        addView(child)
    }

    private fun spinner() = FrameLayout(ctx).apply {
        addView(ProgressBar(ctx).apply { indeterminateTintList = ColorStateList.valueOf(white) }, FrameLayout.LayoutParams(px(56), px(56), Gravity.CENTER))
    }

    private fun centeredText(text: CharSequence?) = FrameLayout(ctx).apply {
        addView(textView(text, 20f, white).apply { gravity = Gravity.CENTER; setPadding(px(32), px(32), px(32), px(32)) },
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    }

    private fun column() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private fun textView(text: CharSequence?, sp: Float, color: Int) = TextView(ctx).apply {
        this.text = text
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
    }
}
