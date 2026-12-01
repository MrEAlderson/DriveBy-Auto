package de.marcely.testauto.carapp

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView

/**
 * The entries of a templated app's list, built as they come on screen, as the media library builds
 * its own: a queue or a long playlist then opens as quickly as a short one.
 *
 * It is made of sections, which can be filled in later (apps hand some over on request). An entry
 * is whatever builds its view: a header, a row, a row of grid tiles.
 */
class LazyRows : RecyclerView.Adapter<LazyRows.Holder>() {
    class Section internal constructor(internal var entries: List<() -> View>)

    private val sections = ArrayList<Section>()

    /**
     * What waits for an app's answer to fill a section. Held here, and so only for as long as
     * the list is: the app, which keeps its end for as long as it likes, only holds it weakly.
     */
    val awaited = HashSet<Any>()

    class Holder(val box: FrameLayout) : RecyclerView.ViewHolder(box)

    fun add(entries: List<() -> View>): Section {
        val start = itemCount
        val section = Section(entries)
        sections += section
        if (entries.isNotEmpty()) notifyItemRangeInserted(start, entries.size)
        return section
    }

    fun replace(section: Section, entries: List<() -> View>) {
        val start = sections.takeWhile { it !== section }.sumOf { it.entries.size }
        val before = section.entries.size
        section.entries = emptyList()
        if (before > 0) notifyItemRangeRemoved(start, before)
        section.entries = entries
        if (entries.isNotEmpty()) notifyItemRangeInserted(start, entries.size)
    }

    override fun getItemCount() = sections.sumOf { it.entries.size }

    private fun entry(position: Int): () -> View {
        var left = position
        for (section in sections) {
            if (left < section.entries.size) return section.entries[left]
            left -= section.entries.size
        }
        throw IndexOutOfBoundsException("entry $position")
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(FrameLayout(parent.context).apply {
        layoutParams = RecyclerView.LayoutParams(-1, -2)
    })

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val view = entry(position)()
        (view.parent as? ViewGroup)?.removeView(view)
        holder.box.removeAllViews()
        // An entry's own height (a spinner's room) is kept.
        val height = view.layoutParams?.height ?: -2
        holder.box.addView(view, FrameLayout.LayoutParams(-1, height))
    }
}
