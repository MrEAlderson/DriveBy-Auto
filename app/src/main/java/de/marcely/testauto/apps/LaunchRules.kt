package de.marcely.testauto.apps

import de.marcely.testauto.session.Navigation

/**
 * What other apps may have started for them. We can start more than they can, as an app on screen
 * and above all as root ([de.marcely.testauto.virtualdisplay.RootHelper]): that must never be at their disposal.
 */
object LaunchRules {
    enum class CarAppStart {
        /** To the navigation app's car screen ([Navigation]). */
        NAVIGATE,
        /** The dialer, with the number filled in: calling is left to the user. */
        DIAL,
        /** One of the car app's own screens. */
        OWN_APP,
        REFUSED,
    }

    /**
     * What a car app of [appPackage] gets when it asks to start an intent: what Android Auto
     * allows, which is navigating, dialing and its own app.
     */
    fun carAppStart(
        action: String?, data: String?, componentPackage: String?, intentPackage: String?, appPackage: String,
    ): CarAppStart = when {
        Navigation.isRequest(action, data) ->
            if (data == null || Navigation.isDestination(data)) CarAppStart.NAVIGATE else CarAppStart.REFUSED
        action == ACTION_DIAL || action == ACTION_CALL ->
            if (data == null || data.startsWith("tel:", ignoreCase = true)) CarAppStart.DIAL else CarAppStart.REFUSED
        // A component says where the intent goes, whatever package it names besides.
        (componentPackage ?: intentPackage) == appPackage -> CarAppStart.OWN_APP
        else -> CarAppStart.REFUSED
    }

    /**
     * Whether root may start what is inside a PendingIntent. Sent as it is meant to be, it acts
     * as the app that made it; taken apart and started by root it would not, so it has to stay
     * within that app. A selector would decide the target in the intent's place.
     */
    fun rootMayStart(
        componentPackage: String?, intentPackage: String?, hasSelector: Boolean, creatorPackage: String?,
    ): Boolean = creatorPackage != null && !hasSelector && (componentPackage ?: intentPackage) == creatorPackage

    // As in Intent, spelled out so that this runs in plain unit tests.
    private const val ACTION_DIAL = "android.intent.action.DIAL"
    private const val ACTION_CALL = "android.intent.action.CALL"
}
