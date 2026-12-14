package de.marcely.testauto.media

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import de.marcely.testauto.carapp.ModuleScope
import de.marcely.testauto.SessionAccessService
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.setup.SpoofBridge

/**
 * Binds to one media app's MediaBrowserService and its MediaSession, the same way a car head
 * unit does. Only connected while the screen is visible, reconnects with backoff if the media
 * app's process dies, and falls back to the app's active session (via notification access)
 * if the app refuses library browsing.
 */
class MediaConnection(
    context: Context,
    private val app: MediaApp,
    private val listener: Listener,
) {
    interface Listener {
        fun onBrowseConnected(rootId: String, rootExtras: Bundle?)
        fun onBrowseUnavailable()
        fun onControllerChanged(controller: MediaControllerCompat?)
        fun onPlaybackState(state: PlaybackStateCompat?)
        fun onMetadata(metadata: MediaMetadataCompat?)
        fun onExtras(extras: Bundle?)
    }

    private val ctx = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var browser: MediaBrowserCompat? = null
    private var started = false
    private var retries = 0
    private var timeouts = 0            // attempts in a row that were met with silence
    private var spoofing = false        // this attempt presents us as Android Auto
    private var spoofDisabled = false   // Android Auto identity was refused; stay as ourselves

    /** True while connected as Android Auto (full library), vs. plain controls-only fallback. */
    val isAndroidAuto: Boolean get() = spoofing

    var controller: MediaControllerCompat? = null
        private set

    private val controllerCallback = object : MediaControllerCompat.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackStateCompat?) = listener.onPlaybackState(state)
        override fun onMetadataChanged(metadata: MediaMetadataCompat?) = listener.onMetadata(metadata)
        override fun onExtrasChanged(extras: Bundle?) = listener.onExtras(extras)
        override fun onQueueChanged(queue: MutableList<MediaSessionCompat.QueueItem>?) = listener.onControllerChanged(controller)
        override fun onSessionDestroyed() {
            setController(null)
            // The app may create a new session later; pick it up from the active list.
            attachActiveSession()
        }
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        if (controller == null) list?.firstOrNull { it.packageName == app.packageName }?.let { setController(compat(it)) }
    }

    private val connectionCallback = object : MediaBrowserCompat.ConnectionCallback() {
        override fun onConnected() {
            val b = browser ?: return
            retries = 0
            timeouts = 0
            try {
                setController(MediaControllerCompat(ctx, b.sessionToken))
            } catch (_: Exception) {
                attachActiveSession()
            }
            listener.onBrowseConnected(b.root, b.extras)
        }

        override fun onConnectionSuspended() {
            // Media app process died. Drop everything and reconnect.
            setController(null)
            scheduleReconnect()
        }

        override fun onConnectionFailed() {
            // If we tried as Android Auto and were refused (module off, or app updated), the app
            // would still accept us as ourselves for controls — retry once under our real identity.
            if (spoofing && !spoofDisabled) {
                spoofDisabled = true
                timeouts = 0
                dropBrowser()
                connectBrowser()
                return
            }
            // Either the app rejected us (returned a null root), the service could not be bound,
            // or it never answered.
            dropBrowser()
            attachActiveSession()
            listener.onBrowseUnavailable()
            // A media app may still be starting, as everything is when the head unit has just woken.
            if (retries < FAILED_RETRIES) scheduleReconnect()
        }
    }

    fun start() {
        if (started) return
        started = true
        retries = 0
        timeouts = 0
        spoofDisabled = false
        registerSessionsListener()
        // The module only spoofs inside apps in its scope. Add this app on first use (root), so any
        // Android Auto media app works without per-app setup; already-scoped apps are left alone.
        val generation = ++startGeneration
        ModuleScope.ensureThen(ctx, app.packageName) {
            if (started && generation == startGeneration) connectBrowser()
        }
    }

    private var startGeneration = 0

    fun stop() {
        started = false
        main.removeCallbacksAndMessages(null)
        unregisterSessionsListener()
        dropBrowser()
        setController(null)
    }

    fun subscribe(parentId: String, callback: MediaBrowserCompat.SubscriptionCallback) {
        val b = browser?.takeIf { it.isConnected } ?: return
        // The ids are the media app's, and the library throws for an empty one.
        if (parentId.isEmpty()) {
            main.post { if (browser === b) callback.onError(parentId) }
            return
        }
        b.subscribe(parentId, callback)
    }

    fun unsubscribe(parentId: String) {
        browser?.takeIf { it.isConnected }?.let { try { it.unsubscribe(parentId) } catch (_: Exception) {} }
    }

    /** Asks for [parentId]'s children once, ahead of their being shown. */
    fun prefetch(parentId: String, onChildren: (List<MediaBrowserCompat.MediaItem>) -> Unit) {
        val b = browser?.takeIf { it.isConnected } ?: return
        if (parentId.isEmpty()) return
        b.subscribe(parentId, object : MediaBrowserCompat.SubscriptionCallback() {
            override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowserCompat.MediaItem>) {
                try { b.unsubscribe(parentId, this) } catch (_: Exception) {}
                onChildren(children.toList())
            }
        })
    }

    fun search(query: String, callback: MediaBrowserCompat.SearchCallback): Boolean {
        val b = browser?.takeIf { it.isConnected } ?: return false
        b.search(query, null, callback)
        return true
    }

    /** True once notification access is granted; lets controls work even without a browse connection. */
    fun hasSessionAccess(): Boolean = try {
        sessionManager().getActiveSessions(listenerComponent())
        true
    } catch (_: SecurityException) {
        false
    }

    private fun connectBrowser() {
        if (!started) return
        spoofing = SpoofBridge.active(ctx) && !spoofDisabled
        val browserCtx = if (spoofing) SpoofBridge.gearheadContext(ctx) else ctx
        // Exactly the root hints Android Auto 18.x sends (gearhead `mgj.g`): apps tailor their
        // library to them, e.g. tab icons sized to BrowserIconSize (gearhead dimen browser_icon_size = 56dp).
        val hints = Bundle().apply {
            putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
            putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true)
            putInt("com.google.android.gms.car.media.BrowserIconSize", (56 * ctx.resources.displayMetrics.density).toInt())
            putInt("androidx.media.MediaBrowserCompat.Extras.KEY_ROOT_CHILDREN_LIMIT", 4)
            putInt("androidx.media.MediaBrowserCompat.Extras.KEY_ROOT_CHILDREN_SUPPORTED_FLAGS", MediaBrowserCompat.MediaItem.FLAG_BROWSABLE)
        }
        val attempt = MediaBrowserCompat(browserCtx, app.component, connectionCallback, hints)
        browser = attempt
        try {
            attempt.connect()
        } catch (_: Exception) {
            connectionCallback.onConnectionFailed()
            return
        }
        // connect() is a one-way binder call: if the service throws inside it (e.g. "Package/uid
        // mismatch" when the AA Spoof module isn't injected into that app), no callback ever
        // arrives. Silence has to end somewhere, so that we fall back instead of loading forever.
        main.postDelayed({
            if (started && browser === attempt && !attempt.isConnected) onConnectTimeout()
        }, CONNECT_TIMEOUTS_MS[timeouts.coerceAtMost(CONNECT_TIMEOUTS_MS.lastIndex)])
    }

    /**
     * Silence is no refusal: a slow cold start looks the same. So the first time the same identity
     * gets another, longer try, and only then does it count as a failure.
     */
    private fun onConnectTimeout() {
        // Once we are down to our own name, the app has had its time to start.
        if (!spoofDisabled && ++timeouts < CONNECT_TIMEOUTS_MS.size) {
            dropBrowser()
            connectBrowser()
        } else {
            timeouts = 0
            connectionCallback.onConnectionFailed()
        }
    }

    private fun dropBrowser() {
        browser?.let { b -> try { b.disconnect() } catch (_: Exception) {} }
        browser = null
    }

    private fun scheduleReconnect() {
        if (!started || retries >= 5) return
        val delay = 1000L shl retries // 1s, 2s, 4s, 8s, 16s
        retries++
        main.postDelayed({
            if (!started) return@postDelayed
            dropBrowser()
            connectBrowser()
        }, delay)
    }

    private fun setController(c: MediaControllerCompat?) {
        val old = controller
        if (old == null && c == null) return
        if (old != null && c != null && old.sessionToken == c.sessionToken) return
        old?.unregisterCallback(controllerCallback)
        controller = c
        c?.registerCallback(controllerCallback, main)
        listener.onControllerChanged(c)
        listener.onPlaybackState(c?.playbackState)
        listener.onMetadata(c?.metadata)
    }

    private fun attachActiveSession() {
        if (controller != null) return
        try {
            sessionManager().getActiveSessions(listenerComponent())
                .firstOrNull { it.packageName == app.packageName }
                ?.let { setController(compat(it)) }
        } catch (_: SecurityException) {
            // Notification access not granted: only the browse connection can provide a controller.
        }
    }

    private fun compat(c: MediaController) =
        MediaControllerCompat(ctx, MediaSessionCompat.Token.fromToken(c.sessionToken))

    private fun registerSessionsListener() {
        try {
            sessionManager().addOnActiveSessionsChangedListener(sessionsListener, listenerComponent(), main)
        } catch (_: SecurityException) {}
    }

    private fun unregisterSessionsListener() {
        try { sessionManager().removeOnActiveSessionsChangedListener(sessionsListener) } catch (_: Exception) {}
    }

    private companion object {
        /** How long each attempt in a row may stay unanswered; the last is for a slow cold start. */
        val CONNECT_TIMEOUTS_MS = longArrayOf(6_000, 14_000)
        /** How often a refused or failed connection is tried again, ever further apart. */
        const val FAILED_RETRIES = 3
    }

    private fun sessionManager() = ctx.getSystemService(MediaSessionManager::class.java)
    private fun listenerComponent() = ComponentName(ctx, SessionAccessService::class.java)
}
