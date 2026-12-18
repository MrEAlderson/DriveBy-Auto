package de.marcely.testauto.projection

import android.content.Context

/**
 * A provider of projection turn-by-turn navigation state (e.g. Google Maps or Car App Library apps)
 * that subscribers via [NavigationService] can follow.
 */
internal interface ProjectionNavigationSource {
    val id: String
    val currentState: Map<String, Any>
    fun addListener(context: Context, key: Any, listener: (Map<String, Any>) -> Unit)
    fun removeListener(key: Any)
}
