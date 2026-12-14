package de.marcely.testauto.messaging

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import de.marcely.testauto.util.sendFromScreen

/**
 * Conversations from apps' messaging notifications — the way Android Auto supports messengers
 * that have no car app of their own (MessagingStyle + reply / mark-as-read actions). Fed by the
 * notification listener ([de.marcely.testauto.SessionAccessService]).
 */
object MessageCenter {

    class Conversation(
        val key: String,
        val packageName: String,
        val title: CharSequence,
        val isGroup: Boolean,
        val messages: List<CarConversations.Message>,
        val icon: Icon?,
        val postTime: Long,
        private val replyAction: NotificationCompat.Action?,
        private val markReadAction: NotificationCompat.Action?,
    ) {
        val canReply: Boolean get() = replyAction?.remoteInputs?.isNotEmpty() == true

        fun markRead(ctx: Context) {
            try { markReadAction?.actionIntent?.sendFromScreen() } catch (_: PendingIntent.CanceledException) {}
            remove(key)
        }

        fun reply(ctx: Context, text: String): Boolean {
            val action = replyAction ?: return false
            val inputs = action.remoteInputs ?: return false
            return try {
                val intent = Intent()
                val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
                RemoteInput.addResultsToIntent(inputs, intent, results)
                action.actionIntent?.sendFromScreen(ctx, intent)
                true
            } catch (_: Exception) {
                false
            }
        }

        /** For the car UI. */
        fun toCar(ctx: Context) = CarConversations.Conversation(
            title = title,
            isGroup = isGroup,
            messages = messages,
            canReply = canReply,
            bindIcon = { v -> icon?.let { de.marcely.testauto.ui.ArtLoader.icon(v, it, v.drawable) } },
            markRead = { markRead(ctx) },
            reply = { text, done -> done(reply(ctx, text)) },
        )
    }

    fun interface Listener {
        /** [incoming] is the conversation that just received a new message, if any. */
        fun onConversationsChanged(incoming: Conversation?)
    }

    private val main = Handler(Looper.getMainLooper())
    private val conversations = LinkedHashMap<String, Conversation>()
    private val listeners = LinkedHashSet<Listener>()

    /** True once the notification listener is connected (notification access granted). */
    @Volatile var connected = false
        private set

    fun all(): List<Conversation> = synchronized(conversations) { conversations.values.sortedByDescending { it.postTime } }

    fun forPackage(pkg: String) = all().filter { it.packageName == pkg }

    fun addListener(l: Listener) { listeners += l }
    fun removeListener(l: Listener) { listeners -= l }

    // ---------------------------------------------------------------- fed by the listener service

    internal fun onConnected(active: Array<StatusBarNotification>?) {
        connected = true
        synchronized(conversations) {
            conversations.clear()
            active?.forEach { parse(it)?.let { c -> conversations[c.key] = c } }
        }
        notifyListeners(null)
    }

    internal fun onDisconnected() {
        connected = false
        // Screens say that messages aren't coming in.
        notifyListeners(null)
    }

    internal fun onPosted(sbn: StatusBarNotification) {
        val c = parse(sbn) ?: return
        val previous = synchronized(conversations) { conversations.put(c.key, c) }
        val isNew = previous == null || (c.messages.lastOrNull()?.time ?: 0) > (previous.messages.lastOrNull()?.time ?: 0)
        notifyListeners(if (isNew && c.messages.any { !it.read }) c else null)
    }

    internal fun onRemoved(sbn: StatusBarNotification) = remove(sbn.key)

    private fun remove(key: String) {
        val removed = synchronized(conversations) { conversations.remove(key) }
        if (removed != null) notifyListeners(null)
    }

    private fun notifyListeners(incoming: Conversation?) = main.post { listeners.toList().forEach { it.onConversationsChanged(incoming) } }

    /** Another app made this notification: one that can't be read is left out. */
    private fun parse(sbn: StatusBarNotification): Conversation? = try {
        read(sbn)
    } catch (e: Exception) {
        android.util.Log.w("MessageCenter", "can't read a notification of ${sbn.packageName}", e)
        null
    }

    private fun read(sbn: StatusBarNotification): Conversation? {
        val n = sbn.notification ?: return null
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) ?: return null
        if (style.messages.isEmpty()) return null
        val actions = (0 until NotificationCompat.getActionCount(n)).mapNotNull { NotificationCompat.getAction(n, it) }
        val reply = actions.firstOrNull { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_REPLY }
            ?: actions.firstOrNull { !it.remoteInputs.isNullOrEmpty() }
        val markRead = actions.firstOrNull { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ }
        val isGroup = style.isGroupConversation
        val lastSender = style.messages.lastOrNull()?.person
        val title = style.conversationTitle
            ?: lastSender?.name
            ?: n.extras.getCharSequence(Notification.EXTRA_TITLE)
            ?: return null
        val messages = style.messages.map { m ->
            CarConversations.Message(m.person?.name ?: style.user.name, m.text ?: "", m.timestamp, read = false)
        }
        val icon = n.getLargeIcon() ?: lastSender?.icon?.toIcon(null)
        return Conversation(sbn.key, sbn.packageName, title, isGroup, messages, icon, sbn.postTime, reply, markRead)
    }
}
