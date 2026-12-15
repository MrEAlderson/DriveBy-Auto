package de.marcely.testauto.voice

import java.net.URLEncoder

/** What an assistant asked another app to do, as far as a car screen can do it instead. */
sealed class VoiceCommand {
    /** The app the request names; null if it leaves that open. */
    abstract val packageName: String?

    /** Play what [query] says; an empty one asks for anything. [extras] narrow it down. */
    data class Play(val query: String, val extras: Map<String, String>, override val packageName: String?) : VoiceCommand()

    /** Take me to [destination], a `geo:` or `google.navigation:` address. */
    data class Navigate(val destination: String, override val packageName: String?) : VoiceCommand()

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
            (action == ACTION_VIEW || action == ACTION_NAVIGATE) && data != null ->
                destination(data)?.let { Navigate(it, packageName) }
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
