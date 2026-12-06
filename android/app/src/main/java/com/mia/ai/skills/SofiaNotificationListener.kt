package com.mia.ai.skills

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.mia.ai.MiaApp

/** One notification Sofia can read out and, for chats, answer. */
data class SeenNotification(
    val key: String,
    val packageName: String,
    val app: String,
    val title: String,
    val text: String,
    val time: Long,
    /** "Reply" action of messengers (Telegram, Viber, WhatsApp, SMS...), null when it can't be answered. */
    val reply: Notification.Action?,
)

/**
 * Optional notification access (the user turns it on in Android settings). Keeps the recent notifications
 * in memory only, so Sofia can read them out by voice and answer chats through their own "Reply" button.
 * Nothing is stored on disk or sent anywhere except into the live conversation when the user asks.
 */
class SofiaNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        instance = this
        runCatching { activeNotifications?.forEach { n -> runCatching { remember(n, announce = false) } } }
    }

    override fun onListenerDisconnected() {
        if (instance == this) instance = null
    }

    override fun onDestroy() {
        if (instance == this) instance = null
        super.onDestroy()
    }

    // Some apps post notifications Android can't fully read: never let one of them close Sofia.
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        runCatching { remember(sbn, announce = true) }.onFailure { Log.w(TAG, "skipped a notification: ${it.message}") }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        synchronized(recent) { recent.removeAll { it.key == sbn.key } }
    }

    private fun remember(sbn: StatusBarNotification, announce: Boolean) {
        val item = parse(sbn) ?: return
        synchronized(recent) {
            recent.removeAll { it.key == item.key }
            recent.add(0, item)
            while (recent.size > MAX) recent.removeAt(recent.size - 1)
        }
        if (announce && item.reply != null) {
            runCatching { (applicationContext as MiaApp).container.skills.onNewMessage(item) }
                .onFailure { Log.w(TAG, "announce failed: ${it.message}") }
        }
    }

    private fun parse(sbn: StatusBarNotification): SeenNotification? {
        if (sbn.packageName == packageName || sbn.isOngoing) return null
        val n = sbn.notification ?: return null
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        if (n.category == Notification.CATEGORY_TRANSPORT || n.category == Notification.CATEGORY_PROGRESS ||
            n.category == Notification.CATEGORY_SERVICE || n.category == Notification.CATEGORY_SYSTEM) return null
        val extras = n.extras ?: Bundle.EMPTY
        val title = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = lastMessage(extras) ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return null
        val app = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault(sbn.packageName)
        val reply = n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        return SeenNotification(sbn.key, sbn.packageName, app, title.trim().take(80), text.trim().take(400), sbn.postTime, reply)
    }

    /** Messaging-style notifications keep the latest message in EXTRA_MESSAGES. */
    private fun lastMessage(extras: Bundle): String? {
        @Suppress("DEPRECATION")
        val msgs = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return null
        val last = msgs.lastOrNull() as? Bundle ?: return null
        return last.getCharSequence("text")?.toString()
    }

    companion object {
        private const val TAG = "SofiaNotifications"
        private const val MAX = 30
        @Volatile var instance: SofiaNotificationListener? = null
            private set
        private val recent = mutableListOf<SeenNotification>()

        fun recent(): List<SeenNotification> = synchronized(recent) { recent.toList() }

        fun isEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
            val me = ComponentName(context, SofiaNotificationListener::class.java)
            return flat.split(':').any { ComponentName.unflattenFromString(it) == me }
        }

        fun openSettings(context: Context) {
            val i = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(i) }
        }

        /** Answers a chat through its notification's own "Reply" button. Returns false if it failed. */
        fun reply(context: Context, item: SeenNotification, text: String): Boolean {
            val action = item.reply ?: return false
            val inputs = action.remoteInputs ?: return false
            val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            val results = Bundle()
            inputs.forEach { results.putCharSequence(it.resultKey, text) }
            RemoteInput.addResultsToIntent(inputs, intent, results)
            return try {
                action.actionIntent.send(context, 0, intent)
                synchronized(recent) { recent.removeAll { it.key == item.key } }
                true
            } catch (e: PendingIntent.CanceledException) {
                false
            }
        }
    }
}
