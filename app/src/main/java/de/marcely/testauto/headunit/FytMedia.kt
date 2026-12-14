package de.marcely.testauto.headunit

import android.content.Context
import android.content.Intent

/**
 * The media screen of FYT head units (DuduOS): local music, Bluetooth music and the radio in one
 * app, with a menu of the three at its top left. The radio and Bluetooth music apps only pass on
 * to it.
 *
 * It is laid out for a wide screen, and the system keeps it at one density whatever its display
 * has. So its display gets [WIDTH] pixels across and is shown smaller, and the car's banner lies
 * over the app's menu instead of taking room above it. The places below are in that display's
 * pixels.
 */
object FytMedia {
    private const val MEDIA_PACKAGE = "com.syu.music"
    /** The head unit's Bluetooth music, one of [SOURCES]. */
    const val BLUETOOTH_PACKAGE = "com.dudu.btmusic"

    /** The apps which only pass on to the media app, with the action by which each names its source. */
    private val SOURCES = mapOf(
        "com.syu.radio" to "com.syu.radio",
        BLUETOOTH_PACKAGE to "com.syu.bt",
    )
    private val PACKAGES = SOURCES.keys + MEDIA_PACKAGE
    /** Where the media app takes the choice of a source. */
    private const val CHOOSER = "com.wow.fyt7862.duduos_media.activity.TransparentActivity"
    /** Other head units have other apps under the same package. */
    private const val SCREEN = "duduos_media"

    /** The fewest pixels across at which everything fits: twice a portrait pane's 795. */
    const val WIDTH = 1590

    /** The middle of the app's menu button, down from the top. */
    const val MENU_Y = 108

    /** How far down the button takes touches: further than it shows. The banner takes them all. */
    const val MENU_BOTTOM = 218
    /** Where the banner's shade ends: below what the button shows, above what the app has next. */
    const val SHADE_BOTTOM = 188
    /** As wide as the button takes touches, with its longest name. */
    const val BANNER_MIN_WIDTH = 480

    /** The app's background, for the banner to blend into. */
    const val BACKGROUND = 0xFF0E1012.toInt()

    /**
     * The head unit's popup with the paired Bluetooth devices, to connect or remove them: the
     * phone app's activity passes on to it.
     */
    fun bluetoothDevices(): Intent = Intent("com.syu.bt.act.ActBtPairDevices")
        .setClassName("com.syu.bt", "com.syu.bt.act.ActBtPairDevices")

    /** Whether this is a FYT head unit, i.e. the settings for its apps mean anything. */
    fun present(ctx: Context): Boolean = screen(ctx) != null

    /** Whether the Android app [pkg] is shown by this media screen. */
    fun shows(ctx: Context, pkg: String): Boolean = pkg in PACKAGES &&
        screen(ctx)?.component?.className?.contains(SCREEN) == true

    /** What opens the media screen, in place of [pkg] itself. */
    fun screen(ctx: Context): Intent? = ctx.packageManager.getLaunchIntentForPackage(MEDIA_PACKAGE)

    /**
     * What then has the open screen show [pkg]'s source; null where it keeps its last one. The
     * app of a source does no more than send this. Started itself, it does so from the car's
     * display, which that isn't let onto: the screen would open on the default display first.
     */
    fun sourceChoice(pkg: String): Intent? =
        SOURCES[pkg]?.let { Intent(it).setClassName(MEDIA_PACKAGE, CHOOSER) }
}
