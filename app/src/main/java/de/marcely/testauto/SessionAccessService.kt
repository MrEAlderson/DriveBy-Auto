package de.marcely.testauto

import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import de.marcely.testauto.media.PlaybackFollower
import de.marcely.testauto.messaging.MessageCenter

/**
 * Notification access serves these car features:
 * - reading other apps' active media sessions (MediaSessionManager.getActiveSessions), the
 *   fallback when a media app refuses library browsing, and how the universal app follows what
 *   plays ([PlaybackFollower]);
 * - messaging: apps' MessagingStyle notifications become car conversations ([MessageCenter]),
 *   which is how Android Auto supports messengers without a car app of their own.
 */
class SessionAccessService : NotificationListenerService() {

    companion object {
        @Volatile private var connected: SessionAccessService? = null

        /** The notifications on show; none without the access to them. */
        fun notifications(): List<StatusBarNotification> =
            try { connected?.activeNotifications?.toList() } catch (_: Exception) { null }.orEmpty()
    }

    override fun onListenerConnected() {
        connected = this
        MessageCenter.onConnected(try { activeNotifications } catch (_: Exception) { null })
        PlaybackFollower.start(this)
    }

    override fun onListenerDisconnected() {
        connected = null
        MessageCenter.onDisconnected()
        PlaybackFollower.stop()
        // Not only on the user's say: the system may drop it too, and need not connect it again.
        // Where access was taken away, this does nothing.
        try {
            requestRebind(ComponentName(this, SessionAccessService::class.java))
        } catch (e: Exception) {
            Log.w("SessionAccess", "can't ask to be connected again", e)
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != packageName) MessageCenter.onPosted(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) = MessageCenter.onRemoved(sbn)
}
