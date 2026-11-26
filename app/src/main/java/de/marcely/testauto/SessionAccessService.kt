package de.marcely.testauto

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import de.marcely.testauto.messaging.MessageCenter

/**
 * Notification access serves two car features:
 * - reading other apps' active media sessions (MediaSessionManager.getActiveSessions), the
 *   fallback when a media app refuses library browsing;
 * - messaging: apps' MessagingStyle notifications become car conversations ([MessageCenter]),
 *   which is how Android Auto supports messengers without a car app of their own.
 */
class SessionAccessService : NotificationListenerService() {

    override fun onListenerConnected() {
        MessageCenter.onConnected(try { activeNotifications } catch (_: Exception) { null })
    }

    override fun onListenerDisconnected() = MessageCenter.onDisconnected()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != packageName) MessageCenter.onPosted(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) = MessageCenter.onRemoved(sbn)
}
