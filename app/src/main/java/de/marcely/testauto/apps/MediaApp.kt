package de.marcely.testauto.apps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.SystemClock
import dalvik.system.PathClassLoader
import de.marcely.testauto.projection.CarProjection
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import de.marcely.testauto.AndroidAppActivity
import de.marcely.testauto.CarActivity
import de.marcely.testauto.install.AndroidAutoInstaller
import de.marcely.testauto.ui.CarRail

/**
 * An Android Auto-capable app on this phone, in one of the forms Android Auto supports:
 * - a media app exposing a [android.service.media.MediaBrowserService] ([CarActivity]);
 * - a Car App Library app exposing `androidx.car.app.CarAppService` (messaging, navigation, POI,
 *   charging, parking, IoT, weather…), hosted by [carapp.CarAppActivity];
 * - Google Maps, whose projected screen is hosted by [projection.CarProjectionActivity];
 * - a game made for parked cars, which runs as it is ([AndroidAppActivity]).
 * Besides these there are the ordinary apps the user put into the app switcher ([androidApps]),
 * which run on a virtual display ([AndroidAppActivity]).
 * There is no per-app code.
 */
data class MediaApp(
    val packageName: String,
    val serviceClass: String,
    val label: String,
    /** Set for apps with no media library whose car UI is projection-only (Google Maps). */
    val navDeepLink: String? = null,
    /** Maps renders its real Android Auto screen through [projection.CarProjectionActivity]. */
    val projection: Boolean = false,
    /** Car App Library category (e.g. `androidx.car.app.category.MESSAGING`) for templated apps. */
    val carAppCategory: String? = null,
    /** A media app's Car App Library settings screen, opened from its toolbar like Android Auto. */
    val settingsService: String? = null,
    /** A messenger supported through its MessagingStyle notifications ([messaging.MessagingActivity]). */
    val messaging: Boolean = false,
    /** Not a car app at all: an Android app shown as it is. */
    val android: Boolean = false,
) {
    val isCarApp: Boolean get() = carAppCategory != null
    val isNav: Boolean get() = navDeepLink != null || projection || carAppCategory == CATEGORY_NAVIGATION

    val component: ComponentName get() = ComponentName(packageName, serviceClass)

    /** Unique per app (without its name, which can change), so every app gets its own task / recents entry (documentLaunchMode). */
    val uri: Uri
        get() = Uri.Builder()
            .scheme(URI_SCHEME)
            .authority(URI_HOST)
            .appendPath(packageName)
            .appendQueryParameter("svc", serviceClass)
            .apply { if (carAppCategory != null) appendQueryParameter("cal", carAppCategory) }
            .apply { if (messaging) appendQueryParameter("msg", "1") }
            .apply { if (android) appendQueryParameter("and", "1") }
            .build()

    val shortcutId: String get() = when {
        isCarApp -> "cal:$packageName/$serviceClass"
        messaging -> "msg:$packageName"
        android -> "app:$packageName"
        else -> "car:$packageName"
    }

    companion object {
        const val ACTION_BROWSE = "android.media.browse.MediaBrowserService"
        const val ACTION_CAR_APP = "androidx.car.app.CarAppService"
        private const val URI_SCHEME = "testauto"
        private const val URI_HOST = "car"

        private const val CATEGORY_PREFIX = "androidx.car.app.category."
        const val CATEGORY_NAVIGATION = CATEGORY_PREFIX + "NAVIGATION"
        const val CATEGORY_MEDIA = CATEGORY_PREFIX + "MEDIA"
        private const val CATEGORY_SETTINGS = CATEGORY_PREFIX + "SETTINGS"
        private const val CATEGORY_FEATURE_CLUSTER = "androidx.car.app.category.FEATURE_CLUSTER"
        private const val CATEGORY_CAR_LAUNCHER = "android.intent.category.CAR_LAUNCHER"

        /** Apps the user asked for are sorted to the top; matching by label keeps patched builds working. */
        private val FEATURED = listOf("spotify", "youtube music", "soundcloud", "maps", "whatsapp")

        const val MAPS_PACKAGE = "com.google.android.apps.maps"

        /**
         * Android Auto itself and the system's car plumbing. They declare the services and entries
         * car apps do, but have no car screen that could be shown here: never listed.
         */
        private val HIDDEN = setOf(
            AndroidAutoInstaller.PACKAGE,           // Android Auto, or the stand-in for it
            "com.google.android.projection.bumblebee", // its variant for phone screens
            "com.google.android.gms",               // Google Play services
            "com.android.bluetooth",                // the media library of a Bluetooth source
        )

        /** Maps' driving mode, as a deep link. */
        private const val MAPS_DRIVE_LINK = "google.navigation:/?free_nav=1"

        /** By the name the app declares, so renaming it doesn't move it. */
        private fun featuredRank(pm: PackageManager, app: MediaApp): Int {
            val l = AppIdentity.appLabel(pm, app.packageName).orEmpty().lowercase()
            val i = FEATURED.indexOfFirst { l.contains(it) }
            return if (i < 0) FEATURED.size else i
        }

        /** A Car App Library service with its main category. */
        private data class CarService(val packageName: String, val name: String, val category: String)

        /** Whether a service's class is there, per installed APK: looking means opening it. */
        private val shipped = ConcurrentHashMap<String, Boolean>()
        /** The same, kept for the next start: by service, with the APKs it was looked for in. */
        private const val PREFS_SHIPPED = "car_services"

        /**
         * Whether [service] exists at all. Some builds declare a car service, switched off, whose
         * class they leave out (YouTube Music does): switched on and bound, it crashes the app.
         * One that is declared switched on is taken at its word.
         */
        private fun ships(ctx: Context, service: ServiceInfo): Boolean {
            if (service.enabled) return true
            val info = service.applicationInfo
            val apks = listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()
            // Another one after each update of the app.
            val build = apks.joinToString("|") { "$it@${File(it).lastModified()}" }
            return shipped.getOrPut("${service.name}@$build") {
                val kept = ctx.getSharedPreferences(PREFS_SHIPPED, Context.MODE_PRIVATE)
                val key = "${service.packageName}/${service.name}"
                when (kept.getString(key, null)) {
                    "$build=true" -> return@getOrPut true
                    "$build=false" -> return@getOrPut false
                }
                fun keep(there: Boolean) = there.also { kept.edit().putString(key, "$build=$there").apply() }
                try {
                    // Read from the APKs directly: a context for the other package would tie this
                    // process to it, and Android would kill it whenever that app changes.
                    // Loading a class runs none of its code.
                    PathClassLoader(apks.joinToString(File.pathSeparator), Context::class.java.classLoader)
                        .loadClass(service.name)
                    keep(true)
                } catch (_: ClassNotFoundException) {
                    keep(false)
                } catch (e: Throwable) {
                    // Can't tell: as declared.
                    android.util.Log.w("MediaApp", "can't look for ${service.name}", e)
                    true
                }
            }
        }

        /** All car services, or only those of [onlyPackage]: looking through every app takes long. */
        private fun carServices(ctx: Context, onlyPackage: String? = null): List<CarService> {
            val pm = ctx.packageManager
            val declared = CarDeclarations(pm)
            // Apps often ship their car service disabled until Android Auto shows up; list those too.
            return pm.queryIntentServices(Intent(ACTION_CAR_APP).setPackage(onlyPackage),
                PackageManager.GET_RESOLVED_FILTER or PackageManager.MATCH_DISABLED_COMPONENTS)
                .mapNotNull { ri ->
                    val si = ri.serviceInfo ?: return@mapNotNull null
                    if (!si.exported || si.packageName == ctx.packageName || si.packageName in HIDDEN) return@mapNotNull null
                    if (!ships(ctx, si)) return@mapNotNull null
                    val cats = ri.filter?.categoriesIterator()?.asSequence()?.toList().orEmpty()
                    val category = cats.firstOrNull { it.startsWith(CATEGORY_PREFIX) && it != CATEGORY_FEATURE_CLUSTER }
                        ?: (CATEGORY_PREFIX + "OTHER")
                    CarService(si.packageName, si.name, category)
                }
                .filter { declared.has(it.packageName, USES_TEMPLATE) }
        }

        private class Discovery(val packages: Int, val templated: Boolean, val at: Long, val apps: List<MediaApp>)

        private val discovering = Any()
        private var discovery: Discovery? = null
        private const val RECENT_MS = 60_000L

        /**
         * [discover] for where somebody is waiting: what was found within the last minute, unless an
         * app has been installed, updated, removed or switched parts of itself on or off since.
         */
        fun discoverRecent(ctx: Context): List<MediaApp> = synchronized(discovering) {
            val known = discovery
            val now = SystemClock.elapsedRealtime()
            val templated = CarRail.Settings.templatedMedia(ctx)
            // Null: nothing changed since. Asked before looking, so that no change is missed.
            val changes = ctx.packageManager.getChangedPackages(known?.packages ?: 0)
            if (known != null && changes == null && known.templated == templated && now - known.at < RECENT_MS) return known.apps
            val apps = discover(ctx)
            discovery = Discovery(changes?.sequenceNumber ?: known?.packages ?: 0, templated, now, apps)
            apps
        }

        /** Every app on the device Android Auto would show: media, templated car apps, messengers, and Maps. */
        fun discover(ctx: Context): List<MediaApp> {
            val pm = ctx.packageManager
            val cal = carServices(ctx)
            val labels = AppIdentity.Labels(ctx)
            val declared = CarDeclarations(pm)
            // Optionally show media apps through their own templated car screens instead.
            val templatedMedia = if (CarRail.Settings.templatedMedia(ctx))
                cal.filter { it.category == CATEGORY_MEDIA }.map { it.packageName }.toSet() else emptySet()
            val settingsByPkg = cal.filter { it.category == CATEGORY_SETTINGS }.associateBy { it.packageName }
            val media = pm.queryIntentServices(Intent(ACTION_BROWSE), PackageManager.GET_RESOLVED_FILTER or PackageManager.MATCH_DISABLED_COMPONENTS)
                .asSequence()
                .mapNotNull { it.serviceInfo }
                .filter { it.exported && it.packageName != ctx.packageName && it.packageName !in templatedMedia }
                .filter { it.packageName !in HIDDEN }
                .filter { declared.has(it.packageName, USES_MEDIA) }
                .distinctBy { it.packageName }
                .map {
                    MediaApp(it.packageName, it.name, labels[it.packageName],
                        settingsService = settingsByPkg[it.packageName]?.name)
                }
                .toList()
            val mediaPkgs = media.map { it.packageName }.toSet()
            // Projection apps whose real AA screen we host: every installed copy of Maps.
            val nav = CarProjection.projectionPackages(ctx).map {
                MediaApp(it, "", labels[it], navDeepLink = MAPS_DRIVE_LINK, projection = true)
            }
            val navPkgs = nav.map { it.packageName }.toSet()
            // Media apps keep the media UI (like Android Auto); settings screens hang off them.
            val templated = cal.asSequence()
                .filter { it.category != CATEGORY_SETTINGS }
                .filter { !(it.category == CATEGORY_MEDIA && it.packageName in mediaPkgs) }
                .filter { it.packageName !in navPkgs }
                .distinctBy { it.packageName to it.category }
                .map { MediaApp(it.packageName, it.name, labels[it.packageName], carAppCategory = it.category) }
                .toList()
            // Messengers that support Android Auto only through notifications (no car app service).
            val taken = (media + nav + templated).map { it.packageName }.toSet()
            val messengers = notificationMessengers(ctx, labels).filter { it.packageName !in taken }
            val listed = taken + messengers.map { it.packageName }
            val games = parkedGames(ctx, labels).filter { it.packageName !in listed }
            return (media + nav + templated + messengers + games)
                .sortedWith(compareBy<MediaApp> { featuredRank(pm, it) }.thenBy { it.label.lowercase() })
        }

        /**
         * Games made for the car's screen: Android Auto runs the app itself while parked. They
         * declare no descriptor, only a car launcher entry and that they are a game (the one kind
         * of parked app Android Auto takes).
         */
        private fun parkedGames(ctx: Context, labels: AppIdentity.Labels): List<MediaApp> =
            ctx.packageManager
                .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(CATEGORY_CAR_LAUNCHER), 0)
                .asSequence()
                .map { it.activityInfo.applicationInfo }
                .filter { it.category == ApplicationInfo.CATEGORY_GAME }
                .map { it.packageName }
                .distinct()
                // It is opened by its ordinary launcher entry.
                .filter { it != ctx.packageName && it !in HIDDEN && ctx.packageManager.getLaunchIntentForPackage(it) != null }
                .map { MediaApp(it, "", labels[it], android = true) }
                .toList()

        fun isParkedGame(ctx: Context, pkg: String): Boolean =
            parkedGames(ctx, AppIdentity.Labels(ctx)).any { it.packageName == pkg }

        /** The Android apps the user put into the app switcher. */
        fun androidApps(ctx: Context): List<MediaApp> {
            val chosen = CarRail.Settings.androidApps(ctx)
            if (chosen.isEmpty()) return emptyList()
            return launchableApps(ctx).filter { it.packageName in chosen }
        }

        /** Every app a launcher would list (but this one and the car apps it generated), by name. */
        fun launchableApps(ctx: Context): List<MediaApp> {
            val labels = AppIdentity.Labels(ctx)
            return ctx.packageManager
                .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .asSequence()
                .map { it.activityInfo.packageName }
                .distinct()
                .filter { it != ctx.packageName && !it.startsWith(ctx.packageName + ".car.") && it !in HIDDEN }
                .map { MediaApp(it, "", labels[it], android = true) }
                .sortedBy { it.label.lowercase() }
                .toList()
        }

        private const val CAR_APP_META = "com.google.android.gms.car.application"
        private const val USES_MEDIA = "media"
        private const val USES_TEMPLATE = "template"
        private const val USES_NOTIFICATION = "notification"

        /**
         * What each app declares to Android Auto. A car service alone is not enough for it to list an
         * app: libraries bring media services into games, and other apps use them for their own ends.
         */
        private class CarDeclarations(private val pm: PackageManager) {
            private val uses = HashMap<String, Set<String>>()

            fun has(pkg: String, name: String): Boolean = name in uses.getOrPut(pkg) {
                try {
                    carUses(pm, pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA))
                } catch (_: PackageManager.NameNotFoundException) {
                    emptySet()
                }
            }
        }

        /** Launchable apps whose Android Auto descriptor declares `<uses name="notification"/>`. */
        private fun notificationMessengers(ctx: Context, labels: AppIdentity.Labels): List<MediaApp> {
            val pm = ctx.packageManager
            return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.MATCH_DISABLED_COMPONENTS)
                .asSequence()
                .map { it.activityInfo.packageName }
                .distinct()
                .filter { it != ctx.packageName && it !in HIDDEN }
                .mapNotNull { pkg ->
                    val ai = try { pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA) } catch (_: Exception) { return@mapNotNull null }
                    if (USES_NOTIFICATION !in carUses(pm, ai)) return@mapNotNull null
                    MediaApp(pkg, "", labels[pkg], messaging = true)
                }
                .toList()
        }

        /** The `<uses name=…>` entries of an app's Android Auto descriptor (media, notification, template…). */
        private fun carUses(pm: PackageManager, ai: android.content.pm.ApplicationInfo): Set<String> {
            val res = ai.metaData?.getInt(CAR_APP_META, 0) ?: 0
            if (res == 0) return emptySet()
            return try {
                val parser = pm.getResourcesForApplication(ai).getXml(res)
                val out = HashSet<String>()
                while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "uses") {
                        parser.getAttributeValue(null, "name")?.let { out += it }
                    }
                }
                parser.close()
                out
            } catch (_: Exception) {
                emptySet()
            }
        }

        /** Resolves the app from a launch intent and checks it is still installed and still exports the service. */
        fun fromIntent(ctx: Context, intent: Intent?): MediaApp? {
            val data = intent?.data ?: return null
            if (data.scheme != URI_SCHEME || data.host != URI_HOST) return null
            val pkg = data.pathSegments.firstOrNull() ?: return null
            val pm = ctx.packageManager
            if (data.getQueryParameter("svc").isNullOrEmpty() &&
                data.getQueryParameter("and") != "1" && data.getQueryParameter("msg") != "1" &&
                // The stock name counts without a car screen too: its screen says what is missing.
                (pkg == MAPS_PACKAGE || CarProjection.projectionComponent(ctx, pkg) != null)) {
                val label = AppIdentity.label(ctx, pkg) ?: return null
                return MediaApp(pkg, "", label, navDeepLink = MAPS_DRIVE_LINK, projection = true)
            }
            if (data.getQueryParameter("and") == "1") {
                if (pm.getLaunchIntentForPackage(pkg) == null) return null
                return MediaApp(pkg, "", AppIdentity.label(ctx, pkg) ?: pkg, android = true)
            }
            if (data.getQueryParameter("msg") == "1") {
                val label = AppIdentity.label(ctx, pkg) ?: return null
                return MediaApp(pkg, "", label, messaging = true)
            }
            data.getQueryParameter("cal")?.let { category ->
                val svc = data.getQueryParameter("svc") ?: return null
                val ok = carServices(ctx, pkg).any { it.name == svc } ||
                    de.marcely.testauto.carapp.LentCarApps.get(ComponentName(pkg, svc)) != null
                // A media app whose car screen is gone still has its library.
                if (!ok) return if (category == CATEGORY_MEDIA) classicMedia(ctx, pkg) else null
                val label = AppIdentity.label(ctx, pkg) ?: pkg
                return MediaApp(pkg, svc, label, carAppCategory = category)
            }
            // Re-resolve instead of trusting the stored class: app updates may rename the service.
            return classicMedia(ctx, pkg)
        }

        /** [pkg]'s own templated media screen, if it ships one. */
        fun templatedMediaService(ctx: Context, pkg: String): String? =
            carServices(ctx, pkg).firstOrNull { it.category == CATEGORY_MEDIA }?.name

        /**
         * [app] in the form the settings ask for now: a media app either as its media library or
         * with its own car screens. Installed apps and shortcuts made under the other setting
         * thereby follow it.
         */
        fun preferredForm(ctx: Context, app: MediaApp): MediaApp {
            if (app.android || app.projection || app.messaging) return app
            if (app.isCarApp && app.carAppCategory != CATEGORY_MEDIA) return app
            if (!CarRail.Settings.templatedMedia(ctx)) {
                return if (app.isCarApp) classicMedia(ctx, app.packageName) ?: app else app
            }
            val own = if (app.isCarApp) app else {
                val service = templatedMediaService(ctx, app.packageName) ?: return app
                MediaApp(app.packageName, service, app.label, carAppCategory = CATEGORY_MEDIA)
            }
            // Known not to run here: the library stands in.
            if (de.marcely.testauto.carapp.CalFallback.isBroken(ctx, own)) {
                return classicMedia(ctx, app.packageName) ?: own
            }
            return own
        }

        /** False when the app has switched its car service off (it waits for Android Auto). */
        fun isServiceEnabled(ctx: Context, component: ComponentName): Boolean = try {
            when (ctx.packageManager.getComponentEnabledSetting(component)) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ->
                    ctx.packageManager.getServiceInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS).enabled
                else -> false
            }
        } catch (_: Exception) {
            false
        }

        /** The classic media-library screen of [pkg], if it exposes a media browser service. */
        fun classicMedia(ctx: Context, pkg: String): MediaApp? {
            if (!CarDeclarations(ctx.packageManager).has(pkg, USES_MEDIA)) return null
            val svc = ctx.packageManager.queryIntentServices(Intent(ACTION_BROWSE).setPackage(pkg), PackageManager.MATCH_DISABLED_COMPONENTS)
                .firstOrNull { it.serviceInfo?.exported == true }?.serviceInfo ?: return null
            val settings = carServices(ctx, pkg).firstOrNull { it.category == CATEGORY_SETTINGS }?.name
            return MediaApp(pkg, svc.name, AppIdentity.label(ctx, pkg) ?: pkg, settingsService = settings)
        }

        /** A media app's settings screen as a launchable templated car app. */
        fun settingsOf(app: MediaApp): MediaApp? = app.settingsService?.let {
            MediaApp(app.packageName, it, app.label, carAppCategory = CATEGORY_SETTINGS)
        }
    }
}
