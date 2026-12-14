package de.marcely.testauto.media.quickbuttons

import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import de.marcely.testauto.R
import de.marcely.testauto.apps.AppIdentity
import de.marcely.testauto.ui.ArtLoader

/**
 * The settings of the player's quick buttons: what moving them does and how it works, and every
 * app whose buttons were moved, with their order, which can be changed here too or given up.
 */
class QuickButtonsActivity : AppCompatActivity() {

    private lateinit var list: ViewGroup
    private lateinit var empty: View
    /** The orders as the cards show them, to tell changes made here from those made elsewhere. */
    private var shown: Map<String, List<QuickButtons.Button>> = emptyMap()
    /** A button is held: the cards must not be built anew under the finger. */
    private var dragging = false

    /** A running player can change an order while this is up. Held weakly by the preferences. */
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> list.post { refresh() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_quick_buttons)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.quick_root)) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsetsCompat.CONSUMED
        }
        // On wide screens the cards keep a readable width.
        val widest = (680 * resources.displayMetrics.density).toInt()
        val least = resources.getDimensionPixelSize(R.dimen.ui_page_side)
        findViewById<View>(R.id.quick_content).addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
            val side = maxOf(least, (right - left - widest) / 2)
            if (v.paddingLeft != side) v.post { v.setPadding(side, v.paddingTop, side, v.paddingBottom) }
        }
        findViewById<View>(R.id.quick_back).setOnClickListener { finish() }
        list = findViewById(R.id.quick_apps)
        empty = findViewById(R.id.quick_empty)
    }

    override fun onStart() {
        super.onStart()
        QuickButtons.preferences(this).registerOnSharedPreferenceChangeListener(listener)
        refresh()
    }

    override fun onStop() {
        QuickButtons.preferences(this).unregisterOnSharedPreferenceChangeListener(listener)
        super.onStop()
    }

    private fun refresh() {
        if (dragging) return
        val changed = QuickButtons.changedApps(this)
        // One at a time: going through every installed app would hold up the screen.
        val labels = changed.associateWith { AppIdentity.label(this, it) ?: it }
        val orders = changed.mapNotNull { pkg -> QuickButtons.load(this, pkg)?.let { pkg to it } }
            .sortedBy { labels.getValue(it.first).lowercase() }.toMap()
        empty.isVisible = orders.isEmpty()
        if (orders == shown && list.childCount == orders.size) return
        shown = orders
        list.removeAllViews()
        for ((pkg, buttons) in orders) list.addView(card(pkg, labels.getValue(pkg), buttons))
    }

    private fun card(pkg: String, label: String, buttons: List<QuickButtons.Button>): View {
        val card = layoutInflater.inflate(R.layout.item_quick_app, list, false)
        val icon = card.findViewById<ImageView>(R.id.quick_app_icon)
        ArtLoader.appIcon(icon, pkg, (40 * resources.displayMetrics.density).toInt())
        card.findViewById<TextView>(R.id.quick_app_label).text = label
        card.findViewById<View>(R.id.quick_reset).setOnClickListener {
            QuickButtons.reset(this, pkg)
            refresh()
        }
        // An app that was uninstalled can still be reset; its buttons have no pictures then.
        val appResources = try {
            packageManager.getResourcesForApplication(pkg)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        val grid = card.findViewById<RecyclerView>(R.id.quick_buttons)
        val adapter = ButtonAdapter(buttons.toMutableList(), appResources)
        val cell = 84 * resources.displayMetrics.density
        val columns = GridLayoutManager(this, 4)
        grid.layoutManager = columns
        grid.addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
            val fit = maxOf(3, ((right - left) / cell).toInt())
            if (fit != columns.spanCount) v.post { columns.spanCount = fit }
        }
        grid.adapter = adapter
        ItemTouchHelper(Reorder(pkg, adapter)).attachToRecyclerView(grid)
        return card
    }

    private inner class ButtonAdapter(
        val buttons: MutableList<QuickButtons.Button>,
        private val appResources: Resources?,
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = buttons.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(
            LayoutInflater.from(parent.context).inflate(R.layout.item_quick_button, parent, false)
        ) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val button = buttons[position]
            val picture = holder.itemView.findViewById<ImageView>(R.id.quick_button_icon)
            val own = appResources?.let { QuickButtons.icon(it, button.icon, button.iconName) }
            if (own == null) picture.setImageResource(R.drawable.ic_more)
            else picture.setImageDrawable(own.apply { setTint(getColor(R.color.ui_on_tonal)) })
            holder.itemView.findViewById<TextView>(R.id.quick_button_label).text = button.name
            showPlace(holder, position)
        }

        fun showPlace(holder: RecyclerView.ViewHolder, position: Int) {
            holder.itemView.findViewById<TextView>(R.id.quick_button_place).text = (position + 1).toString()
            holder.itemView.contentDescription = getString(R.string.quick_button_description,
                buttons[position].name, position + 1)
        }
    }

    /** Hold and drag, as in the player. The order is saved once the button is let go. */
    private inner class Reorder(private val pkg: String, private val adapter: ButtonAdapter) :
        ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.START or ItemTouchHelper.END, 0) {

        override fun onMove(grid: RecyclerView, held: RecyclerView.ViewHolder, over: RecyclerView.ViewHolder): Boolean {
            val from = held.bindingAdapterPosition
            val to = over.bindingAdapterPosition
            if (from < 0 || to < 0) return false
            adapter.buttons.add(to, adapter.buttons.removeAt(from))
            adapter.notifyItemMoved(from, to)
            // The numbers say the places they are in now.
            for (i in 0 until grid.childCount) {
                val holder = grid.getChildViewHolder(grid.getChildAt(i))
                val place = holder.bindingAdapterPosition
                if (place >= 0) adapter.showPlace(holder, place)
            }
            return true
        }

        override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) {}

        override fun onSelectedChanged(holder: RecyclerView.ViewHolder?, state: Int) {
            super.onSelectedChanged(holder, state)
            if (state == ItemTouchHelper.ACTION_STATE_DRAG) {
                dragging = true
                holder?.itemView?.run {
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    animate().scaleX(1.1f).scaleY(1.1f).setDuration(120).start()
                }
            }
        }

        override fun clearView(grid: RecyclerView, holder: RecyclerView.ViewHolder) {
            super.clearView(grid, holder)
            holder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            if (!dragging) return
            dragging = false
            // Reset meanwhile (a second finger): nothing to save.
            if (pkg !in QuickButtons.changedApps(this@QuickButtonsActivity)) {
                refresh()
                return
            }
            val order = adapter.buttons.toList()
            // Shown as it is already: no need to build the card again.
            shown = shown + (pkg to order)
            QuickButtons.save(this@QuickButtonsActivity, pkg, order)
        }
    }
}
