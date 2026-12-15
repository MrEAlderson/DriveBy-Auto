package de.marcely.testauto.debug

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.util.Log

/**
 * Debug builds only: a made-up conversation ("Test Contact") with reply and mark-as-read actions
 * that only log what they get, for trying "read my messages" and voice replies without sending a
 * real message. Not exported; as root:
 * `am broadcast -a de.marcely.testauto.debug.POST_TEST_CONVERSATION -n de.marcely.testauto/.debug.TestConversation --es text "Hi"`
 */
class TestConversation : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            POST -> post(context, intent.getStringExtra("text") ?: "Are we still meeting at nine?")
            REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY)
                Log.i(TAG, "reply: $text")
                context.getSystemService(NotificationManager::class.java).cancel(ID)
            }
            READ -> {
                Log.i(TAG, "marked as read")
                context.getSystemService(NotificationManager::class.java).cancel(ID)
            }
        }
    }

    private fun post(context: Context, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Test conversation", NotificationManager.IMPORTANCE_DEFAULT))
        val contact = Person.Builder().setName("Test Contact").setKey("test-contact").build()
        fun action(action: String, flags: Int) = PendingIntent.getBroadcast(
            context, action.hashCode(), Intent(action).setClass(context, TestConversation::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or flags,
        )
        val icon = Icon.createWithResource(context, android.R.drawable.sym_action_chat)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setStyle(Notification.MessagingStyle(Person.Builder().setName("You").build())
                .addMessage(text, System.currentTimeMillis(), contact))
            .addAction(Notification.Action.Builder(icon, "Reply", action(REPLY, PendingIntent.FLAG_MUTABLE))
                .addRemoteInput(RemoteInput.Builder(KEY).setLabel("Reply").build())
                .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                .build())
            .addAction(Notification.Action.Builder(icon, "Mark as read", action(READ, PendingIntent.FLAG_IMMUTABLE))
                .setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ)
                .build())
            .build()
        manager.notify(ID, notification)
        Log.i(TAG, "posted: $text")
    }

    private companion object {
        const val TAG = "TestConversation"
        const val POST = "de.marcely.testauto.debug.POST_TEST_CONVERSATION"
        const val REPLY = "de.marcely.testauto.debug.TEST_REPLY"
        const val READ = "de.marcely.testauto.debug.TEST_READ"
        const val CHANNEL = "test_conversation"
        const val KEY = "reply"
        const val ID = 4711
    }
}
