package de.marcely.testauto.media

import android.content.res.ColorStateList
import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat.MediaItem
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import de.marcely.testauto.R
import de.marcely.testauto.ui.ArtLoader
import de.marcely.testauto.ui.SquareImageView

/**
 * Renders browse/search results the way Android Auto does, honouring the public media content
 * style hints (list / grid / category list / category grid, group titles) and the item
 * indicators (explicit, downloaded, playback completion).
 */
class BrowseAdapter(
    private val onClick: (MediaItem) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    enum class Kind { LIST, GRID, CATEGORY_LIST, CATEGORY_GRID }

    sealed class Row {
        data class Header(val title: String) : Row()
        data class Item(val item: MediaItem, val kind: Kind, val active: Boolean = false) : Row()
    }

    var rows: List<Row> = emptyList()
        private set

    /** Whether playback runs, so the active queue item's bars move. */
    var playing = false

    /** What each row looked like when it was last handed over. */
    private var looks: List<Look> = emptyList()

    private data class Look(val key: String, val content: List<Any?>)

    private fun look(row: Row) = when (row) {
        is Row.Header -> Look("header:${row.title}", emptyList())
        is Row.Item -> {
            val d = row.item.description
            val extras = d.extras
            // Bitmaps arrive as new objects every time: their size is all that is compared.
            Look("item:${row.item.mediaId}", listOf(row.kind, row.active, row.active && playing, row.item.flags,
                d.title?.toString(), d.subtitle?.toString(), d.description?.toString(), d.iconUri,
                d.iconBitmap?.width, d.iconBitmap?.height, extras.number(KEY_EXPLICIT), extras.number(KEY_DOWNLOAD_STATUS),
                extras.number(KEY_PLAYBACK_STATUS), extras?.let {
                    @Suppress("DEPRECATION")
                    it.get(KEY_COMPLETION_PERCENTAGE)
                }))
        }
    }

    /** Shows [newRows], leaving the rows that look as before alone. False if all of them do. */
    fun submit(newRows: List<Row>): Boolean {
        val before = looks
        val after = newRows.map(::look)
        rows = newRows
        looks = after
        if (before == after) return false
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = before.size
            override fun getNewListSize() = after.size
            override fun areItemsTheSame(o: Int, n: Int) = before[o].key == after[n].key
            override fun areContentsTheSame(o: Int, n: Int) = before[o] == after[n]
        }, false).dispatchUpdatesTo(this)
        return true
    }

    fun isFullWidth(position: Int) = rows.getOrNull(position).let {
        it !is Row.Item || (it.kind != Kind.GRID && it.kind != Kind.CATEGORY_GRID)
    }

    override fun getItemCount() = rows.size

    override fun getItemViewType(position: Int) = when (val r = rows[position]) {
        is Row.Header -> TYPE_HEADER
        is Row.Item -> if (r.kind == Kind.GRID || r.kind == Kind.CATEGORY_GRID) TYPE_GRID else TYPE_LIST
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> object : RecyclerView.ViewHolder(inf.inflate(R.layout.item_header, parent, false)) {}
            TYPE_GRID -> ItemHolder(inf.inflate(R.layout.item_media_grid, parent, false), grid = true)
            else -> ItemHolder(inf.inflate(R.layout.item_media_list, parent, false), grid = false)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val r = rows[position]) {
            is Row.Header -> holder.itemView.findViewById<TextView>(R.id.header_text).text = r.title
            is Row.Item -> (holder as ItemHolder).bind(r)
        }
    }

    private inner class ItemHolder(v: View, private val grid: Boolean) : RecyclerView.ViewHolder(v) {
        private val art: SquareImageView = v.findViewById(R.id.art)
        private val artBox: View = v.findViewById(R.id.art_box)
        private val title: TextView = v.findViewById(R.id.title)
        private val subtitle: TextView = v.findViewById(R.id.subtitle)
        private val explicit: View = v.findViewById(R.id.explicit)
        private val downloaded: View = v.findViewById(R.id.downloaded)
        private val progress: ProgressBar = v.findViewById(R.id.progress)
        private val chevron: View? = v.findViewById(R.id.chevron)
        // Measured on AA 18.1 (paused): bars 13px with 8px gaps, heights 27/55/38 of 55.
        private val nowPlaying: EqualizerView? = v.findViewById<EqualizerView>(R.id.queue_playing)?.apply {
            idle = floatArrayOf(.49f, 1f, .69f)
            gapFraction = 8f / 55f
            color = v.resources.getColor(R.color.car_text, null)
        }
        private val res = v.resources
        private val artSize = res.getDimensionPixelSize(if (grid) R.dimen.grid_art else R.dimen.list_art)
        private val white = ColorStateList.valueOf(res.getColor(R.color.car_text, null))

        fun bind(row: Row.Item) {
            val item = row.item
            val d = item.description
            val extras = d.extras
            val category = row.kind == Kind.CATEGORY_LIST || row.kind == Kind.CATEGORY_GRID

            title.text = d.title
            // Android Auto sets grid subtitles as large as titles, list subtitles smaller.
            if (grid) subtitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.grid_title_text))
            // The current queue item keeps a plain title; trailing bars mark it (static while paused).
            nowPlaying?.let {
                it.isVisible = row.active
                it.playing = row.active && playing
            }
            val sub = d.subtitle ?: d.description
            subtitle.text = sub
            explicit.isVisible = !category && extras.number(KEY_EXPLICIT) == 1L
            downloaded.isVisible = !category && extras.number(KEY_DOWNLOAD_STATUS) == STATUS_DOWNLOADED
            (subtitle.parent as View).isVisible = !sub.isNullOrBlank() || explicit.isVisible || downloaded.isVisible

            // Partially played items get a completion bar over the artwork.
            val status = extras.number(KEY_PLAYBACK_STATUS)
            progress.isVisible = !category && status == STATUS_PARTIALLY_PLAYED
            if (progress.isVisible) {
                val pct = extras?.getDouble(KEY_COMPLETION_PERCENTAGE, -1.0) ?: -1.0
                progress.progress = if (pct >= 0) (pct * 100).toInt().coerceIn(2, 100) else 50
            }

            // Category items show a small tinted icon instead of artwork.
            if (category) {
                art.cornerRadius = 0f
                art.scaleType = ImageView.ScaleType.FIT_CENTER
                art.imageTintList = white
                val pad = if (grid) artSize / 4 else artSize / 5
                artBox.setPadding(pad, pad, pad, pad)
                // Tiles are for folders. A playable one is an action among the songs ("Shuffle
                // play"): just its icon.
                artBox.background = if (grid && item.isBrowsable) res.getDrawable(R.drawable.bg_category_tile, null) else null
            } else {
                art.cornerRadius = res.getDimension(if (grid) R.dimen.grid_art_radius else R.dimen.list_art_radius)
                art.scaleType = ImageView.ScaleType.CENTER_CROP
                art.imageTintList = null
                artBox.setPadding(0, 0, 0, 0)
                artBox.background = null
            }
            // Images are drawn as they are: a transparent icon ("Shuffle play", AIMP's folder, our
            // Settings glyph) sits on the page itself. Loading ones show their skeleton.
            // Rows the app sends without any image are text-only, as in Android Auto (no placeholder).
            if (!grid) {
                val hasArt = d.iconBitmap != null || d.iconUri != null
                artBox.visibility = if (hasArt) View.VISIBLE else View.GONE
                (title.parent as View).layoutParams = (title.parent as View).layoutParams.let { lp ->
                    (lp as ViewGroup.MarginLayoutParams).apply { marginStart = if (hasArt) (20 * res.displayMetrics.density).toInt() else 0 }
                }
            }
            ArtLoader.load(art, d, artSize, if (item.isBrowsable) R.drawable.ic_library else R.drawable.ic_music_note)
            chevron?.isVisible = item.isBrowsable
            itemView.setOnClickListener {
                val latest = (rows.getOrNull(bindingAdapterPosition) as? Row.Item)?.item
                onClick(latest ?: item)
            }
        }
    }

    /** Android Auto draws a hairline between consecutive list rows (not before section headers). */
    inner class Divider(ctx: android.content.Context) : RecyclerView.ItemDecoration() {
        private val paint = android.graphics.Paint().apply { color = ctx.getColor(R.color.car_divider) }
        private val height = maxOf(1f, ctx.resources.displayMetrics.density)

        override fun onDraw(c: android.graphics.Canvas, parent: RecyclerView, state: RecyclerView.State) {
            for (i in 0 until parent.childCount) {
                val child = parent.getChildAt(i)
                val pos = parent.getChildAdapterPosition(child)
                if (pos == RecyclerView.NO_POSITION || !isList(pos) || !isList(pos + 1)) continue
                val y = child.bottom + child.translationY
                c.drawRect(parent.paddingLeft.toFloat() + child.translationX, y - height,
                    (parent.width - parent.paddingRight).toFloat() + child.translationX, y, paint)
            }
        }

        private fun isList(pos: Int) = (rows.getOrNull(pos) as? Row.Item)?.kind.let { it == Kind.LIST || it == Kind.CATEGORY_LIST }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_LIST = 1
        private const val TYPE_GRID = 2

        const val KEY_BROWSABLE_HINT = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        const val KEY_PLAYABLE_HINT = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        private const val KEY_SINGLE_ITEM_HINT = "android.media.browse.CONTENT_STYLE_SINGLE_ITEM_HINT"
        private const val KEY_GROUP_TITLE = "android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT"
        const val KEY_EXPLICIT = "android.media.IS_EXPLICIT"
        private const val KEY_DOWNLOAD_STATUS = "android.media.extra.DOWNLOAD_STATUS"
        private const val KEY_PLAYBACK_STATUS = "android.media.extra.PLAYBACK_STATUS"
        private const val KEY_COMPLETION_PERCENTAGE = "androidx.media.MediaItem.Extras.COMPLETION_PERCENTAGE"
        private const val STATUS_DOWNLOADED = 2L
        private const val STATUS_PARTIALLY_PLAYED = 1L

        private const val STYLE_LIST = 1
        private const val STYLE_GRID = 2
        private const val STYLE_CATEGORY_LIST = 3
        private const val STYLE_CATEGORY_GRID = 4

        /** Jump-to-letter sections in Android Auto's order: digits ("123"), A-Z, then everything else ("#"). */
        val ALPHA_SECTIONS: List<String> = listOf(DIGITS) + ('A'..'Z').map { it.toString() } + OTHER
        const val DIGITS = "123"
        const val OTHER = "#"

        /** The jump-to-letter section of a title: its first letter (accents folded), digits, or "#". */
        fun alphaSection(title: CharSequence?): String {
            val c = title?.toString()?.trim()?.firstOrNull() ?: return OTHER
            if (c.isDigit()) return DIGITS
            val base = java.text.Normalizer.normalize(c.toString(), java.text.Normalizer.Form.NFD)
                .firstOrNull()?.uppercaseChar() ?: return OTHER
            return if (base in 'A'..'Z') base.toString() else OTHER
        }

        /**
         * Android Auto's jump-to-letter view: every item of the page as a list row, sorted by
         * title, under one header per section.
         */
        fun alphabetical(rows: List<Row>): List<Row> {
            val collator = java.text.Collator.getInstance().apply { strength = java.text.Collator.PRIMARY }
            val items = rows.filterIsInstance<Row.Item>()
            val bySection = items.groupBy { alphaSection(it.item.description.title) }
            val out = ArrayList<Row>(items.size + bySection.size)
            for (section in ALPHA_SECTIONS) {
                val list = bySection[section] ?: continue
                out += Row.Header(section)
                list.sortedWith { a, b -> collator.compare(a.item.description.title?.toString().orEmpty(), b.item.description.title?.toString().orEmpty()) }
                    .forEach { out += it.copy(kind = if (it.kind == Kind.CATEGORY_GRID || it.kind == Kind.CATEGORY_LIST) Kind.CATEGORY_LIST else Kind.LIST) }
            }
            return out
        }

        /** Reads an int/long extra regardless of which width the app used. */
        fun Bundle?.number(key: String): Long? = (this?.let {
            @Suppress("DEPRECATION")
            it.get(key)
        } as? Number)?.toLong()

        /** Content style hints inherited from the root and the parent item, child extras win. */
        data class Style(val browsable: Int, val playable: Int) {
            fun overriddenBy(extras: Bundle?) = Style(
                extras.number(KEY_BROWSABLE_HINT)?.toInt() ?: browsable,
                extras.number(KEY_PLAYABLE_HINT)?.toInt() ?: playable,
            )
        }

        private fun kindOf(style: Int) = when (style) {
            STYLE_GRID -> Kind.GRID
            STYLE_CATEGORY_LIST -> Kind.CATEGORY_LIST
            STYLE_CATEGORY_GRID -> Kind.CATEGORY_GRID
            else -> Kind.LIST
        }

        /**
         * @param forceParent ignore per-item SINGLE_ITEM_HINTs, as Android Auto does for search
         *   results (gearhead FORCE_PARENT_HINT_STYLING): only the parent's hints apply.
         * @param groups whether group titles become section headers (not in live search results).
         */
        fun buildRows(items: List<MediaItem>, style: Style, forceParent: Boolean = false, groups: Boolean = true): List<Row> {
            val out = ArrayList<Row>(items.size + 4)
            var lastGroup: String? = null
            for (item in items) {
                val extras = item.description.extras
                val group = extras?.getString(KEY_GROUP_TITLE)
                if (groups && group != null && group != lastGroup) out.add(Row.Header(group))
                lastGroup = group
                val hint = extras.number(KEY_SINGLE_ITEM_HINT)?.toInt()?.takeIf { it != 0 && !forceParent }
                    ?: if (item.isBrowsable) style.browsable else style.playable
                out.add(Row.Item(item, kindOf(if (hint == 0) STYLE_LIST else hint)))
            }
            return out
        }
    }
}
