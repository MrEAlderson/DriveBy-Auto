package de.marcely.testauto.apps

import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import de.marcely.testauto.R
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.ui.LiveSettings
import java.util.Locale

/**
 * The lists the app switcher is divided into. From an app's screen it offers the apps of that
 * app's list; an app is in one list at most, and one that is in none is offered nowhere. Without
 * any list (or with only empty ones) every app is offered everywhere.
 */
object SwitcherLists {
    /** Kept with the car settings, so that running screens follow ([LiveSettings]). */
    const val KEY = "app_switcher_lists"
    /** The single choice of apps there was before the lists. */
    private const val KEY_OLD_CHOICE = "app_switcher_apps"

    /**
     * [ids] are the apps' [MediaApp.shortcutId]s. Their order only counts once the user chose
     * one ([ordered]); until then the apps are shown in the order they are found in.
     */
    data class AppList(val name: String, val ids: Set<String>, val ordered: Boolean = false)

    /** Every list, also the empty ones, which only the settings care about. */
    fun load(ctx: Context): List<AppList> {
        val prefs = CarRail.Settings.preferences(ctx)
        val stored = prefs.getString(KEY, null)
        if (stored == null) {
            // The one choice of before is one list. Added Android apps were always offered.
            val old = prefs.getStringSet(KEY_OLD_CHOICE, null) ?: return emptyList()
            val added = CarRail.Settings.androidApps(ctx).map { "app:$it" }
            return listOf(AppList(ctx.getString(R.string.switcher_list_default_name, 1), old + added))
        }
        return try {
            val array = JSONArray(stored)
            List(array.length()) { i ->
                val list = array.getJSONObject(i)
                val ids = list.getJSONArray("apps")
                AppList(inOurLanguage(ctx, list.getString("name")), List(ids.length()) { ids.getString(it) }.toSet(),
                    list.optBoolean("ordered"))
            }
        } catch (e: JSONException) {
            android.util.Log.w("SwitcherLists", "can't read the lists", e)
            emptyList()
        }
    }

    /**
     * The languages the app is translated to: a list keeps the name it was saved with, which is in
     * the language of back then.
     */
    private val LANGUAGES = listOf("en", "de", "es", "fr", "it", "ko", "pl", "ru", "tr", "uk", "vi")

    /** "List %1$d" in each of [LANGUAGES]. */
    private var defaultNames: List<String>? = null

    /** [name], or if it is "List n" in another language, what that is in the one of now. */
    private fun inOurLanguage(ctx: Context, name: String): String {
        val number = name.takeLastWhile { it.isDigit() }.toIntOrNull() ?: return name
        val patterns = defaultNames ?: LANGUAGES.map { language ->
            val config = Configuration(ctx.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
            ctx.createConfigurationContext(config).getString(R.string.switcher_list_default_name)
        }.also { defaultNames = it }
        return if (patterns.any { it.format(Locale.ROOT, number) == name })
            ctx.getString(R.string.switcher_list_default_name, number) else name
    }

    /** Whether [list] is still called "List n", as it was made: a name that says nothing. */
    fun hasDefaultName(ctx: Context, list: AppList): Boolean {
        val number = list.name.takeLastWhile { it.isDigit() }.toIntOrNull() ?: return false
        return list.name == ctx.getString(R.string.switcher_list_default_name, number)
    }

    /** The lists that divide the switcher; empty if nothing does. */
    fun inUse(ctx: Context): List<AppList> = load(ctx).filter { it.ids.isNotEmpty() }

    fun save(ctx: Context, lists: List<AppList>) {
        val edit = CarRail.Settings.preferences(ctx).edit().remove(KEY_OLD_CHOICE)
        if (lists.isEmpty()) edit.remove(KEY)
        else edit.putString(KEY, JSONArray(lists.map {
            JSONObject().put("name", it.name).put("apps", JSONArray(it.ids.toList())).put("ordered", it.ordered)
        }).toString())
        edit.apply()
    }

    /**
     * Whether [app] is among [ids]. A media app is, in whichever of its two forms it was chosen:
     * the settings and the app's updates change which one there is.
     */
    fun contains(ids: Set<String>, app: MediaApp): Boolean = app.shortcutId in ids ||
        isMediaForm(app) && ids.any { it == "car:${app.packageName}" || it.startsWith("cal:${app.packageName}/") }

    private fun isMediaForm(app: MediaApp) = !app.android && !app.messaging &&
        (app.carAppCategory ?: MediaApp.CATEGORY_MEDIA) == MediaApp.CATEGORY_MEDIA

    /** The list [app] is in, or -1. */
    fun indexOf(lists: List<AppList>, app: MediaApp): Int = lists.indexOfFirst { contains(it.ids, app) }

    /** [lists] with [app] in the one at [target] and nowhere else; null takes it out of all. */
    fun move(lists: List<AppList>, app: MediaApp, target: Int?): List<AppList> = lists.mapIndexed { i, list ->
        val without = list.ids.filterNotTo(LinkedHashSet()) { contains(setOf(it), app) }
        if (i == target) without += app.shortcutId
        list.copy(ids = without)
    }

    /** Those of [apps] that are in [list], in its order. */
    fun arrange(list: AppList, apps: List<MediaApp>): List<MediaApp> {
        val mine = apps.filter { contains(list.ids, it) }
        if (!list.ordered) return mine
        val ids = list.ids.toList()
        return mine.sortedBy { app ->
            ids.indexOf(app.shortcutId).takeIf { it >= 0 } ?: ids.indexOfFirst { contains(setOf(it), app) }
        }
    }

    /**
     * [list] with its apps in the order of [apps]. Ids of apps that are not among them, such as
     * one that is not installed right now, keep their place.
     */
    fun reorder(list: AppList, apps: List<MediaApp>): AppList {
        val next = apps.iterator()
        val ids = LinkedHashSet<String>()
        for (id in list.ids) {
            if (apps.none { contains(setOf(id), it) }) ids += id
            else if (next.hasNext()) ids += next.next().shortcutId
        }
        next.forEach { ids += it.shortcutId }
        return list.copy(ids = ids, ordered = true)
    }

    /**
     * The list a screen showing [app] belongs to. That also counts for a screen that is not
     * itself listed but is a part of a listed app, such as a media app's settings screen.
     */
    fun ofScreen(lists: List<AppList>, app: MediaApp): AppList? {
        lists.getOrNull(indexOf(lists, app))?.let { return it }
        if (app.android) return null
        return lists.firstOrNull { list ->
            list.ids.any { !it.startsWith("app:") && it.substringAfter(':').substringBefore('/') == app.packageName }
        }
    }

    /** [ofScreen] for the car screen's own address, which says which app it shows. */
    fun ofScreen(lists: List<AppList>, address: Uri): AppList? {
        val pkg = address.pathSegments.firstOrNull() ?: return null
        return ofScreen(lists, MediaApp(
            pkg, address.getQueryParameter("svc").orEmpty(), "",
            carAppCategory = address.getQueryParameter("cal"),
            messaging = address.getQueryParameter("msg") == "1",
            android = address.getQueryParameter("and") == "1",
        ))
    }
}
