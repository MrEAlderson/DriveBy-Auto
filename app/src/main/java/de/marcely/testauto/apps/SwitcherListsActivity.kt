package de.marcely.testauto.apps

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import com.google.android.material.tabs.TabLayout
import de.marcely.testauto.R
import de.marcely.testauto.headunit.FytMedia
import de.marcely.testauto.ui.ArtLoader
import de.marcely.testauto.ui.CarRail

/**
 * The app switcher's lists ([SwitcherLists]): one card per list with its apps, and one with the
 * apps that are in none. This is also where ordinary Android apps are added to the switcher.
 * Without lists there is just the card of those. Every change is saved at once.
 */
class SwitcherListsActivity : AppCompatActivity() {

    private lateinit var cards: ViewGroup
    private lateinit var scroll: NestedScrollView
    private var lists: List<SwitcherLists.AppList> = emptyList()
    /** The car apps, and every app of the phone that is not one of them; null while looked up. */
    private var installed: Pair<List<MediaApp>, List<MediaApp>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_switcher_lists)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.lists_root)) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsetsCompat.CONSUMED
        }
        // On wide screens the cards keep a readable width.
        val widest = (680 * resources.displayMetrics.density).toInt()
        val least = resources.getDimensionPixelSize(R.dimen.ui_page_side)
        findViewById<View>(R.id.lists_content).addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
            val side = maxOf(least, (right - left - widest) / 2)
            if (v.paddingLeft != side) v.post { v.setPadding(side, v.paddingTop, side, v.paddingBottom) }
        }
        findViewById<View>(R.id.lists_back).setOnClickListener { finish() }
        findViewById<View>(R.id.lists_new).setOnClickListener { newList() }
        findViewById<View>(R.id.lists_create_first).setOnClickListener { newList() }
        cards = findViewById(R.id.lists_cards)
        scroll = findViewById(R.id.lists_scroll)
    }

    override fun onStart() {
        super.onStart()
        lists = SwitcherLists.load(this)
        show()
        val context = applicationContext
        ArtLoader.background {
            val car = MediaApp.discover(context).sortedBy { it.label.lowercase() }
            val ids = car.mapTo(HashSet()) { it.shortcutId }
            val phone = MediaApp.launchableApps(context).filter { it.shortcutId !in ids }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                installed = car to phone
                show()
            }
        }
    }

    /** What the switcher can offer: the car apps and the added Android apps. */
    private fun offered(): List<MediaApp>? {
        val (car, phone) = installed ?: return null
        val added = CarRail.Settings.androidApps(this)
        return (car + phone.filter { it.packageName in added }).sortedBy { it.label.lowercase() }
    }

    /** An Android app the user added, as opposed to one that is listed anyway, as a game is. */
    private fun isAdded(app: MediaApp) = app.android && installed?.first?.none { it.shortcutId == app.shortcutId } == true

    private fun setAdded(packages: Collection<String>, added: Boolean) {
        if (packages.isEmpty()) return
        val now = CarRail.Settings.androidApps(this)
        CarRail.Settings.setAndroidApps(this, if (added) now + packages else now - packages.toSet())
    }

    private fun change(new: List<SwitcherLists.AppList>) {
        lists = new
        SwitcherLists.save(this, new)
        show()
    }

    private fun show() {
        findViewById<View>(R.id.lists_off).isVisible = !CarRail.Settings.appSwitcher(this)
        val found = offered()
        findViewById<View>(R.id.lists_loading).isVisible = found == null
        cards.removeAllViews()
        findViewById<View>(R.id.lists_empty).isVisible = found != null && lists.isEmpty()
        findViewById<View>(R.id.lists_new).isVisible = found != null && lists.isNotEmpty()
        if (found == null) return
        if (lists.isEmpty()) {
            cards.addView(androidCard(found.filter(::isAdded)))
            return
        }
        lists.forEachIndexed { index, list -> cards.addView(listCard(index, list, found)) }
        val unlisted = found.filter { SwitcherLists.indexOf(lists, it) < 0 }
        if (unlisted.isNotEmpty()) cards.addView(unlistedCard(unlisted))
    }

    /** Without lists, the car apps are all there anyway: only Android apps are to be chosen. */
    private fun androidCard(added: List<MediaApp>): View {
        val card = card()
        card.findViewById<View>(R.id.list_badge).isVisible = false
        card.findViewById<TextView>(R.id.list_name).setText(R.string.switcher_android_title)
        card.findViewById<TextView>(R.id.list_summary).text =
            if (added.isEmpty()) getString(R.string.switcher_android_none)
            else resources.getQuantityString(R.plurals.switcher_app_count, added.size, added.size)
        card.findViewById<View>(R.id.list_more).isVisible = false
        val rows = card.findViewById<ViewGroup>(R.id.list_apps)
        for (app in added) rows.addView(appRow(rows, app, null))
        card.findViewById<Button>(R.id.list_add).apply {
            setText(R.string.switcher_android_add)
            setOnClickListener { pickApps(null) }
        }
        return card
    }

    private fun card(): View = layoutInflater.inflate(R.layout.item_switcher_list, cards, false)

    private fun listCard(index: Int, list: SwitcherLists.AppList, found: List<MediaApp>): View {
        val card = card()
        val mine = SwitcherLists.arrange(list, found.filter { SwitcherLists.indexOf(lists, it) == index })
        card.findViewById<TextView>(R.id.list_badge).text = (index + 1).toString()
        card.findViewById<TextView>(R.id.list_name).text = list.name
        card.findViewById<TextView>(R.id.list_summary).text =
            if (mine.isEmpty()) getString(R.string.switcher_list_no_apps)
            else resources.getQuantityString(R.plurals.switcher_app_count, mine.size, mine.size)
        card.findViewById<View>(R.id.list_header).setOnClickListener { rename(index) }
        card.findViewById<View>(R.id.list_more).setOnClickListener { anchor ->
            menu(anchor, listOf(
                getString(R.string.switcher_list_rename) to { rename(index) },
                getString(R.string.switcher_list_delete) to { delete(index) },
            ))
        }
        val rows = card.findViewById<ViewGroup>(R.id.list_apps)
        for (app in mine) rows.addView(appRow(rows, app, index))
        if (mine.size > 1) makeSortable(rows, index, mine)
        card.findViewById<View>(R.id.list_add).setOnClickListener { pickApps(index) }
        return card
    }

    /** [rows] show [mine], the apps of the list at [index]: their handles drag them into order. */
    private fun makeSortable(rows: ViewGroup, index: Int, mine: List<MediaApp>) {
        fun moved(from: Int, to: Int) {
            val order = mine.toMutableList().apply { add(to, removeAt(from)) }
            change(lists.mapIndexed { i, it -> if (i == index) SwitcherLists.reorder(it, order) else it })
        }
        val drag = RowDrag(scroll, rows, ::moved)
        mine.indices.forEach { i ->
            val row = rows.getChildAt(i)
            val handle = row.findViewById<View>(R.id.app_handle)
            handle.isVisible = true
            drag.attach(handle, row)
            // Dragging is out of reach of a screen reader: the same moves as actions.
            fun action(label: Int, to: Int) {
                if (to !in mine.indices) return
                ViewCompat.addAccessibilityAction(row, getString(label)) { _, _ ->
                    moved(i, to)
                    true
                }
            }
            action(R.string.maps_button_up, i - 1)
            action(R.string.maps_button_down, i + 1)
        }
    }

    private fun unlistedCard(unlisted: List<MediaApp>): View {
        val card = card()
        card.findViewById<View>(R.id.list_badge).isVisible = false
        card.findViewById<TextView>(R.id.list_name).setText(R.string.switcher_unlisted_title)
        // With only empty lists nothing is divided yet, and everything is still offered.
        card.findViewById<TextView>(R.id.list_summary).setText(
            if (lists.all { it.ids.isEmpty() }) R.string.switcher_list_no_apps else R.string.switcher_unlisted_body)
        card.findViewById<View>(R.id.list_more).isVisible = false
        card.findViewById<View>(R.id.list_add).isVisible = false
        val rows = card.findViewById<ViewGroup>(R.id.list_apps)
        for (app in unlisted) rows.addView(appRow(rows, app, null))
        return card
    }

    /** [app] in the list at [index], or in none. A tap offers where else it can go. */
    private fun appRow(parent: ViewGroup, app: MediaApp, index: Int?): View {
        val row = layoutInflater.inflate(R.layout.item_switcher_app, parent, false)
        ArtLoader.appIcon(row.findViewById(R.id.app_icon), app.packageName, iconSize())
        row.findViewById<TextView>(R.id.app_label).text = app.label
        row.findViewById<TextView>(R.id.app_kind).text = kind(app)
        val more = row.findViewById<View>(R.id.btn_more)
        more.contentDescription = getString(R.string.switcher_app_options, app.label)
        val offer = View.OnClickListener {
            val actions = ArrayList<Pair<String, () -> Unit>>()
            if (lists.isNotEmpty()) {
                lists.forEachIndexed { i, other ->
                    if (i == index) return@forEachIndexed
                    val text = if (index == null) R.string.switcher_list_add_to else R.string.switcher_list_move
                    actions += getString(text, other.name) to { change(SwitcherLists.move(lists, app, i)) }
                }
                val new = if (index == null) R.string.switcher_list_to_new else R.string.switcher_list_move_new
                actions += getString(new) to {
                    change(SwitcherLists.move(lists + SwitcherLists.AppList(freeName(), emptySet()), app, lists.size))
                }
            }
            if (isAdded(app) && !FytMedia.shows(this, app.packageName)) {
                actions += getString(R.string.switcher_android_dpi) to {
                    chooseDensity(app, CarRail.Settings.androidAppDensity(this, app.packageName)) {
                        CarRail.Settings.setAndroidAppDensity(this, app.packageName, it)
                    }
                }
            }
            if (index != null) {
                actions += getString(R.string.switcher_list_remove) to {
                    // An Android app is only in the switcher for being put there: it goes altogether.
                    if (isAdded(app)) setAdded(listOf(app.packageName), false)
                    change(SwitcherLists.move(lists, app, null))
                }
            } else if (isAdded(app)) {
                actions += getString(R.string.switcher_android_remove) to {
                    setAdded(listOf(app.packageName), false)
                    show()
                }
            }
            menu(more, actions)
        }
        more.setOnClickListener(offer)
        row.setOnClickListener(offer)
        return row
    }

    private fun menu(anchor: View, actions: List<Pair<String, () -> Unit>>) {
        val menu = PopupMenu(this, anchor, Gravity.END)
        actions.forEachIndexed { i, action -> menu.menu.add(0, i, i, action.first) }
        menu.setOnMenuItemClickListener {
            actions[it.itemId].second()
            true
        }
        menu.show()
    }

    private fun iconSize() = (36 * resources.displayMetrics.density).toInt()

    private fun kind(app: MediaApp): String = getString(when {
        app.android -> R.string.switcher_kind_android
        app.isNav -> R.string.switcher_kind_navigation
        app.messaging -> R.string.switcher_kind_messaging
        app.carAppCategory == null || app.carAppCategory == MediaApp.CATEGORY_MEDIA -> R.string.switcher_kind_media
        else -> R.string.switcher_kind_car
    })

    /** The first "List n" no list is called yet. */
    private fun freeName(): String = generateSequence(1) { it + 1 }
        .map { getString(R.string.switcher_list_default_name, it) }
        .first { name -> lists.none { it.name == name } }

    /** A new list, and right away the question what goes into it. */
    private fun newList() {
        if (installed == null) return
        change(lists + SwitcherLists.AppList(freeName(), emptySet()))
        pickApps(lists.lastIndex)
    }

    /**
     * Ticks for the apps of the list at [index], the car apps and the phone's other apps on a
     * tab each; ticking one of another list moves it here. Without [index] (there are no lists)
     * the Android apps to add to the switcher.
     */
    private fun pickApps(index: Int?) {
        val (car, phone) = installed ?: return
        val list = index?.let { lists.getOrNull(it) ?: return }
        val all = car + phone
        val added = CarRail.Settings.androidApps(this)
        val from = all.map { SwitcherLists.indexOf(lists, it) }
        fun wasChecked(i: Int) =
            if (index == null) all[i].packageName in added && isAdded(all[i])
            // An Android app that is no longer added is not shown in its list either.
            else from[i] == index && (!isAdded(all[i]) || all[i].packageName in added)
        val checked = BooleanArray(all.size, ::wasChecked)
        val densities = Array(all.size) { CarRail.Settings.androidAppDensity(this, all[it].packageName) }
        // This list's apps first, then those in none, then those of other lists.
        fun tab(range: IntRange) = range.sortedWith(
            compareBy<Int> { if (checked[it]) 0 else if (from[it] < 0) 1 else 2 }.thenBy { all[it].label.lowercase() })
        val carRows = tab(car.indices)
        val phoneRows = tab(car.size until all.size)
        val rows = ArrayList(if (index == null) phoneRows else carRows)

        val adapter = object : ArrayAdapter<Int>(this, R.layout.item_switcher_pick, R.id.pick_label, rows) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView ?: layoutInflater.inflate(R.layout.item_switcher_pick, parent, false)
                val i = rows[position]
                val app = all[i]
                ArtLoader.appIcon(row.findViewById(R.id.pick_icon), app.packageName, iconSize())
                row.findViewById<TextView>(R.id.pick_label).text = app.label
                val other = lists.getOrNull(from[i])?.takeIf { from[i] != index }
                val detail = row.findViewById<TextView>(R.id.pick_detail)
                detail.text = if (other == null) kind(app)
                else getString(if (checked[i]) R.string.switcher_app_moves else R.string.switcher_app_in,
                    kind(app), other.name)
                // On the Android apps' tab every row is one: only another list is worth saying.
                detail.isVisible = !isAdded(app) || other != null
                row.findViewById<CheckBox>(R.id.pick_check).isChecked = checked[i]
                val dpi = row.findViewById<Button>(R.id.pick_dpi)
                // Only a ticked Android app has a size to choose, and only one that follows it.
                dpi.isVisible = checked[i] && isAdded(app) && !FytMedia.shows(context, app.packageName)
                dpi.text = densities[i].label(context)
                dpi.contentDescription = getString(R.string.app_dpi_button, app.label, dpi.text)
                dpi.setOnClickListener {
                    chooseDensity(app, densities[i]) {
                        densities[i] = it
                        notifyDataSetChanged()
                    }
                }
                ViewCompat.setStateDescription(row,
                    getString(if (checked[i]) R.string.state_added else R.string.state_not_added))
                return row
            }
        }
        val view = ListView(this).apply {
            divider = null
            this.adapter = adapter
            setOnItemClickListener { _, _, position, _ ->
                checked[rows[position]] = !checked[rows[position]]
                adapter.notifyDataSetChanged()
            }
        }
        val density = resources.displayMetrics.density
        val note = TextView(this, null, 0, R.style.Ui_Body).apply {
            setText(R.string.switcher_android_root)
            setPadding((20 * density).toInt(), (8 * density).toInt(), (20 * density).toInt(), (4 * density).toInt())
            isVisible = index == null
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (index != null) {
            val tabs = TabLayout(this)
            tabs.addTab(tabs.newTab().setText(R.string.switcher_tab_car))
            tabs.addTab(tabs.newTab().setText(R.string.switcher_tab_android))
            tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) {
                    val android = tab.position == 1
                    note.isVisible = android
                    rows.clear()
                    rows.addAll(if (android) phoneRows else carRows)
                    adapter.notifyDataSetChanged()
                    view.setSelection(0)
                }
                override fun onTabUnselected(tab: TabLayout.Tab) {}
                override fun onTabReselected(tab: TabLayout.Tab) = view.setSelection(0)
            })
            content.addView(tabs)
        }
        content.addView(note)
        // The same height on both tabs, so the dialog doesn't jump between them.
        content.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            (resources.displayMetrics.heightPixels * 0.55f).toInt(), 1f))

        AlertDialog.Builder(this)
            .setTitle(if (list == null) getString(R.string.switcher_android_title)
                else getString(R.string.switcher_list_pick_title, list.name))
            .setView(content)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // Only what was ticked or unticked: apps not shown here stay where they are.
                val changed = all.indices.filter { checked[it] != wasChecked(it) }
                val android = changed.filter { isAdded(all[it]) }
                setAdded(android.filter { checked[it] }.map { all[it].packageName }, true)
                setAdded(android.filterNot { checked[it] }.map { all[it].packageName }, false)
                all.indices.filter { checked[it] && isAdded(all[it]) }
                    .forEach { CarRail.Settings.setAndroidAppDensity(this, all[it].packageName, densities[it]) }
                if (index == null) show()
                else change(changed.fold(lists) { new, i ->
                    SwitcherLists.move(new, all[i], if (checked[i]) index else null)
                })
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun rename(index: Int) {
        val list = lists.getOrNull(index) ?: return
        val input = EditText(this).apply {
            setText(list.name)
            setSingleLine()
            selectAll()
        }
        val side = (20 * resources.displayMetrics.density).toInt()
        val box = FrameLayout(this).apply {
            setPadding(side, 0, side, 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.switcher_list_rename)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) change(lists.mapIndexed { i, it -> if (i == index) it.copy(name = name) else it })
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun delete(index: Int) {
        val list = lists.getOrNull(index) ?: return
        val remove = {
            val left = lists.filterIndexed { i, _ -> i != index }
            // While other lists divide the switcher its Android apps would be in none: they go.
            // With nothing divided any more they stay, with all the rest.
            if (left.any { it.ids.isNotEmpty() }) {
                setAdded(offered().orEmpty().filter { isAdded(it) && SwitcherLists.indexOf(lists, it) == index }
                    .map { it.packageName }, false)
            }
            change(left)
        }
        // Nothing is lost with an empty one.
        if (list.ids.isEmpty()) return remove()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.switcher_list_delete_title, list.name))
            .setMessage(if (lists.size == 1) R.string.switcher_list_delete_last_body else R.string.switcher_list_delete_body)
            .setPositiveButton(R.string.switcher_list_delete) { _, _ -> remove() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
