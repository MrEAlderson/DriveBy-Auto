package de.marcely.testauto.media.quickbuttons

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import android.graphics.drawable.Drawable
import org.json.JSONArray
import org.json.JSONObject

/**
 * The user's order of a media app's quick buttons (its session's custom actions) in the playback
 * view, kept per app. Only apps whose buttons were moved have one.
 */
object QuickButtons {
    /**
     * One place in the user's order.
     *
     * @param ids the actions seen as this button. Many apps give a button another action when it
     * is toggled (shuffle on, shuffle off), which must stay where the user put it.
     * @param home where the app itself last listed it: what tells which button such a new action
     * belongs to.
     * @param name as last seen, like [icon] and [iconName]: to show it in the settings.
     */
    data class Button(val ids: List<String>, val home: Int, val name: String, val icon: Int, val iconName: String?)

    /** An action as the app offers it now. */
    data class Offered(val id: String, val name: String, val icon: Int, val iconName: String?)

    /**
     * @param buttons the saved order brought up to date.
     * @param offered for each place on screen, in order: which of the offered actions goes there.
     * @param places likewise: which of [buttons] it is.
     */
    class Arrangement(val buttons: List<Button>, val offered: List<Int>, val places: List<Int>)

    /** A button remembers no more actions than this: some apps make up a new one every time. */
    private const val MOST_IDS = 12

    private class Slot(var button: Button, var taken: Boolean = false)

    /** Puts what the app [offers] into the order of [saved]. */
    fun arrange(saved: List<Button>, offers: List<Offered>): Arrangement {
        val slots = saved.mapTo(ArrayList()) { Slot(it) }
        val matched = arrayOfNulls<Slot>(offers.size)
        offers.forEachIndexed { i, offer ->
            matched[i] = slots.firstOrNull { !it.taken && offer.id in it.button.ids }?.also { it.taken = true }
        }
        offers.forEachIndexed { i, offer ->
            if (matched[i] != null) return@forEachIndexed
            // The action belongs to one button only. One that had it is on screen as another now.
            for (slot in slots) {
                // (Not its last one while on screen: an app may offer the same action twice.)
                if (offer.id in slot.button.ids && (!slot.taken || slot.button.ids.size > 1)) {
                    slot.button = slot.button.copy(ids = slot.button.ids - offer.id)
                }
            }
            // A new action where a button that is missing used to be: that button, toggled.
            val toggled = slots.firstOrNull { !it.taken && it.button.home == i }
            val slot = if (toggled != null) {
                toggled.button = toggled.button.copy(ids = (toggled.button.ids + offer.id).takeLast(MOST_IDS))
                toggled
            } else {
                // New altogether: after the one the app lists before it.
                val after = if (i == 0) -1 else slots.indexOf(matched[i - 1])
                Slot(Button(listOf(offer.id), i, offer.name, offer.icon, offer.iconName))
                    .also { slots.add(after + 1, it) }
            }
            slot.taken = true
            matched[i] = slot
        }
        offers.forEachIndexed { i, offer ->
            val slot = matched[i]!!
            slot.button = slot.button.copy(home = i, name = offer.name, icon = offer.icon, iconName = offer.iconName)
        }
        val order = offers.indices.sortedBy { slots.indexOf(matched[it]) }
        return Arrangement(
            // One that lost all its actions to others is no button anymore.
            slots.map { it.button }.filter { it.ids.isNotEmpty() },
            order,
            order.map { i -> slots.filter { it.button.ids.isNotEmpty() }.indexOf(matched[i]) },
        )
    }

    /** The button at [from] goes to [to]; those in between make room. */
    fun <T> move(list: List<T>, from: Int, to: Int): List<T> =
        list.toMutableList().apply { add(to, removeAt(from)) }

    /** Whether this is the app's own order, which needn't be kept. */
    fun isAppOrder(buttons: List<Button>): Boolean = buttons.zipWithNext().all { (a, b) -> a.home < b.home }

    // ---------------------------------------------------------------- storage, by package name

    fun preferences(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("quick_buttons", Context.MODE_PRIVATE)

    /** The packages whose buttons the user has moved. */
    fun changedApps(ctx: Context): Set<String> = preferences(ctx).all.keys

    fun load(ctx: Context, pkg: String): List<Button>? {
        val json = preferences(ctx).getString(pkg, null) ?: return null
        return try {
            val array = JSONArray(json)
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                val ids = o.getJSONArray("ids")
                Button((0 until ids.length()).map(ids::getString), o.getInt("home"), o.getString("name"),
                    o.getInt("icon"), o.optString("iconName").ifEmpty { null })
            }
        } catch (_: org.json.JSONException) {
            null
        }
    }

    fun save(ctx: Context, pkg: String, buttons: List<Button>) {
        val array = JSONArray()
        for (b in buttons) {
            array.put(JSONObject().put("ids", JSONArray(b.ids)).put("home", b.home).put("name", b.name)
                .put("icon", b.icon).put("iconName", b.iconName.orEmpty()))
        }
        preferences(ctx).edit().putString(pkg, array.toString()).apply()
    }

    /** Back to the app's own order. */
    fun reset(ctx: Context, pkg: String) = preferences(ctx).edit().remove(pkg).apply()

    /**
     * A button's icon, which is one of the media app's own resources: found by [name] where it
     * has one, as an update of the app may number its resources anew.
     */
    @android.annotation.SuppressLint("DiscouragedApi")
    fun icon(resources: Resources, id: Int, name: String?): Drawable? = try {
        val named = name?.let { resources.getIdentifier(it, null, null) } ?: 0
        resources.getDrawable(if (named != 0) named else id, null)?.mutate()
    } catch (_: Resources.NotFoundException) {
        null
    }
}
