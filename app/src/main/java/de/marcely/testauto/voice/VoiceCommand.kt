package de.marcely.testauto.voice

import de.marcely.testauto.assistant.Wire
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/** What an assistant asked another app to do, as far as a car screen can do it instead. */
sealed class VoiceCommand {
    /** The app the request names; null if it leaves that open. */
    abstract val packageName: String?

    /** Play what [query] says; an empty one asks for anything. [extras] narrow it down. */
    data class Play(val query: String, val extras: Map<String, String>, override val packageName: String?) : VoiceCommand()

    /** Take me to [destination], a `geo:` or `google.navigation:` address. */
    data class Navigate(val destination: String, override val packageName: String?) : VoiceCommand()

    /**
     * Show the places [link] names (a `https://maps.google.com/` address) for the driver to choose
     * from. Only Maps knows how: it gets the link as it is.
     */
    data class Show(val link: String, override val packageName: String?) : VoiceCommand()

    /**
     * Do something with the guidance under way: [link] is a navigation app action such as
     * `geo.action:?act=mute` (or `exit_navigation`, `show_alternates`, `eta`, ...).
     */
    data class Control(val link: String, override val packageName: String?) : VoiceCommand()

    companion object {
        // As in Intent and MediaStore, spelled out so that this runs in plain unit tests.
        private const val ACTION_VIEW = "android.intent.action.VIEW"
        private const val ACTION_PLAY_FROM_SEARCH = "android.media.action.MEDIA_PLAY_FROM_SEARCH"
        private const val ACTION_NAVIGATE = "androidx.car.app.action.NAVIGATE"
        private const val EXTRA_QUERY = "query"
        const val CONTROL_SCHEME = "geo.action:"
        /** Gemini's way of saying the same, with a number for the action. */
        private const val MAPS_ACTION = "google.maps://maps.google.com/?"
        /** Those numbers, as far as they say something about the guidance under way. */
        private val MAPS_ACTIONS = mapOf(
            1 to "mute", 2 to "unmute", 3 to "show_traffic", 4 to "hide_traffic", 5 to "show_satellite",
            6 to "hide_satellite", 7 to "show_alternates", 8 to "route_overview", 9 to "exit_navigation",
            16 to "eta", 28 to "follow_mode", 35 to "avoid_tolls", 36 to "allow_tolls", 37 to "avoid_ferries",
            38 to "allow_ferries", 39 to "avoid_highways", 40 to "allow_highways", 47 to "resume_navigation",
            50 to "remove_next_stop",
        )

        /**
         * How many places a link of Gemini's to Maps names. "Any supermarkets nearby?" sends the ones
         * found, to be shown while Gemini asks which one; "take me to the station" the one meant. They
         * are in the link's `gmm`: a message whose 1.2.3 is repeated for each. 0 if it doesn't say.
         */
        fun placesIn(link: String): Int = try {
            val gmm = link.substringAfter('?', "").split('&').firstOrNull { it.startsWith("gmm=") }?.substringAfter('=')
            if (gmm.isNullOrEmpty()) 0 else {
                val bytes = Base64.getUrlDecoder().decode(gmm.replace("%3D", "").trimEnd('='))
                Wire.parse(bytes).message(1)?.message(2)?.messages(3)?.size ?: 0
            }
        } catch (_: RuntimeException) {
            // Another kind of link, or a newer way of saying it.
            0
        }

        /** Gemini also says where to go as a link to Maps' website: `https://maps.google.com/?q=Somewhere&...` */
        private val MAPS_LINK = Regex("""https://maps\.google\.com(?:/[^?#]*)?\?([^#]*).*""")

        /**
         * The command in such a link; null if it is none or names no place. Said by the assistant's
         * "navigate to", it starts guidance, as with its `google.navigation:` links; with several
         * places, the assistant is still asking which one it should be.
         */
        private fun mapsLink(link: String, packageName: String?): VoiceCommand? {
            val parameters = MAPS_LINK.matchEntire(link)?.groupValues?.get(1)?.split('&') ?: return null
            val value = listOf("q=", "daddr=").firstNotNullOfOrNull { name ->
                parameters.firstOrNull { it.startsWith(name) }?.substringAfter('=')
            } ?: return null
            val place = try {
                URLDecoder.decode(value, "UTF-8")
            } catch (_: IllegalArgumentException) {
                return null
            }
            return when {
                place.isBlank() -> null
                placesIn(link) > 1 -> Show(link, packageName)
                else -> Navigate("google.navigation:q=" + encode(place), packageName)
            }
        }

        /** Actions that ask the navigation app something: its spoken answer is the point of them. */
        private val QUESTIONS = Regex("eta|help|traffic_report|(query|time|distance)_.*")

        /**
         * [link] (a [Control]'s) for an assistant that says itself what it does: Maps then doesn't say
         * it once more (its `notts`). Questions are still answered aloud.
         */
        fun quietly(link: String): String {
            val parameters = link.substringAfter('?', "").split('&')
            val act = parameters.firstOrNull { it.startsWith("act=") }?.substringAfter('=') ?: return link
            if (QUESTIONS.matches(act) || parameters.any { it.startsWith("notts=") }) return link
            return "$link&notts=1"
        }

        /** `google.maps://maps.google.com/?act=9` as `geo.action:?act=exit_navigation`; null if it is none. */
        private fun mapsAction(data: String): String? {
            if (!data.startsWith(MAPS_ACTION)) return null
            val act = data.removePrefix(MAPS_ACTION).split('&').firstOrNull { it.startsWith("act=") }?.substringAfter('=')
            return MAPS_ACTIONS[act?.toIntOrNull()]?.let { "$CONTROL_SCHEME?act=$it" }
        }
        /** What a play request may say besides its query (MediaStore's extras). */
        val PLAY_EXTRAS = listOf(
            "android.intent.extra.focus", "android.intent.extra.artist", "android.intent.extra.album",
            "android.intent.extra.title", "android.intent.extra.genre", "android.intent.extra.playlist",
        )

        /**
         * The command in an intent with [action], [data] (its address as written), [extra]
         * (its text extras) and [packageName] (named or meant by its component).
         */
        fun of(action: String?, data: String?, packageName: String?, extra: (String) -> String?): VoiceCommand? = when {
            action == ACTION_PLAY_FROM_SEARCH -> Play(
                extra(EXTRA_QUERY).orEmpty().trim(),
                PLAY_EXTRAS.mapNotNull { key -> extra(key)?.let { key to it } }.toMap(),
                packageName,
            )
            action == ACTION_VIEW && data != null && data.startsWith(CONTROL_SCHEME) -> Control(data, packageName)
            action == ACTION_VIEW && data != null && mapsAction(data) != null -> Control(mapsAction(data)!!, packageName)
            (action == ACTION_VIEW || action == ACTION_NAVIGATE) && data != null ->
                destination(data)?.let { Navigate(it, packageName) } ?: mapsLink(data, packageName)
            else -> null
        }

        /**
         * [data] as a well-formed destination, or null if it is none. Assistants don't always
         * encode what they were told (Dicio writes `geo:0,0?q=Main Street 1` just so).
         */
        fun destination(data: String): String? {
            val scheme = data.substringBefore(':', "").lowercase()
            val rest = data.substringAfter(':', "")
            return when (scheme) {
                "geo" -> {
                    val point = rest.substringBefore('?').substringBefore(';')
                    val query = query(rest.substringAfter('?', ""))
                    when {
                        !query.isNullOrBlank() -> "geo:$point?q=$query"
                        point.isNotBlank() && point != "0,0" -> "geo:$point"
                        else -> null
                    }
                }
                "google.navigation" -> {
                    val parameters = rest.trimStart('/', '?')
                    val query = query(parameters)
                    if (query.isNullOrBlank()) null else "google.navigation:q=$query" + stops(parameters)
                }
                else -> null
            }
        }

        /** The stops to pass on the way, as another parameter of a `google.navigation:` address. */
        private fun stops(parameters: String): String {
            val value = parameters.split('&').firstOrNull { it.startsWith("waypoints=") }?.substringAfter('=')
            return if (value.isNullOrBlank() || value.any { it.code !in 33..126 }) "" else "&waypoints=$value"
        }

        /** The `q` of [parameters], encoded. */
        private fun query(parameters: String): String? {
            val at = if (parameters.startsWith("q=")) 0 else parameters.indexOf("&q=").takeIf { it >= 0 }?.plus(1)
            val value = parameters.substring((at ?: return null) + 2)
            // Written as spoken, an "&" belongs to the name; encoded, it ends the value.
            return if (value.any { it == ' ' }) encode(value) else value.substringBefore('&').let {
                if (it.all { c -> c.code in 33..126 }) it else encode(it)
            }
        }

        private fun encode(text: String) = URLEncoder.encode(text.trim(), "UTF-8").replace("+", "%20")
    }
}
