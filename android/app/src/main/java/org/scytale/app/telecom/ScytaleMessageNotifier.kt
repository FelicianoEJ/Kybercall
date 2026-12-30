package org.scytale.app.telecom

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import org.scytale.app.MainActivity
import org.scytale.app.R
import org.scytale.app.logging.ScytaleLog
import org.scytale.app.ui.chat.ChatAttachmentHelpers
import uniffi.scytale_ffi.FfiChatMessage

/**
 * Pure-Kotlin helpers for chat notification formatting, stable per-peer notification IDs,
 * and foreground suppression logic (unit-tested on the JVM without Android dependencies).
 */
object ChatNotificationFormat {
    const val NOTIFICATION_ID_BASE = 5_000
    const val NOTIFICATION_ID_SPAN = 55_000

    fun formatPreviewText(
        body: String,
        attachmentName: String?,
        attachmentMime: String?,
    ): String {
        val trimmedBody = body.trim()
        val attName = attachmentName?.trim().orEmpty()
        if (attName.isNotEmpty()) {
            return if (ChatAttachmentHelpers.isImageMime(attachmentMime)) {
                if (trimmedBody.isNotEmpty()) "\uD83D\uDCF7 $trimmedBody" else "\uD83D\uDCF7 Sent a photo"
            } else {
                if (trimmedBody.isNotEmpty()) "\uD83D\uDCCE $attName · $trimmedBody" else "\uD83D\uDCCE Sent $attName"
            }
        }
        return trimmedBody.ifEmpty { "New encrypted message" }
    }

    fun notificationIdForPeer(peerId: String): Int {
        val positiveHash = peerId.hashCode() and 0x7FFFFFFF
        return NOTIFICATION_ID_BASE + (positiveHash % NOTIFICATION_ID_SPAN)
    }

    fun shouldNotify(
        isAppInForeground: Boolean,
        activeChatPeerId: String?,
        incomingPeerId: String,
    ): Boolean = !(isAppInForeground && activeChatPeerId == incomingPeerId)
}

/**
 * Posts high-priority Android [NotificationCompat.MessagingStyle] alerts for incoming E2EE
 * messages (including while Scytale is backgrounded with Always-Reachable Mode active).
 *
 * Features:
 * - High-importance `scytale_messages_v1` channel (heads-up banner, sound, vibration, badge)
 * - Stacked per-peer conversation messages with lockscreen privacy (`VISIBILITY_PRIVATE`)
 * - Tap-to-open directly into the sender's encrypted chat thread
 * - Inline quick reply (`RemoteInput`) and one-tap **Mark Read** actions
 */
class ScytaleMessageNotifier(private val appContext: Context) {

    companion object {
        private const val TAG = "ScytaleMsgNotif"
        const val CHANNEL_MESSAGES = "scytale_messages_v1"
        const val GROUP_KEY_MESSAGES = "org.scytale.app.group.MESSAGES"
        private const val SUMMARY_NOTIFICATION_ID = 4_999
        private const val MAX_STACKED_PER_PEER = 8

        const val EXTRA_OPEN_CHAT_PEER_ID = "org.scytale.app.extra.OPEN_CHAT_PEER_ID"
        const val EXTRA_PEER_ID = "org.scytale.app.extra.PEER_ID"
        const val ACTION_REPLY = "org.scytale.app.action.CHAT_QUICK_REPLY"
        const val ACTION_MARK_READ = "org.scytale.app.action.CHAT_MARK_READ"
        const val KEY_REPLY_TEXT = "scytale_chat_reply_text"
    }

    private data class QueuedMessage(
        val text: String,
        val timestampMs: Long,
        val senderAlias: String,
    )

    private val lock = Any()
    private val unreadByPeer = LinkedHashMap<String, MutableList<QueuedMessage>>()

    fun notifyIncomingMessage(
        peerId: String,
        senderAlias: String,
        message: FfiChatMessage,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                ScytaleLog.w(TAG, "Skipping chat notification: POST_NOTIFICATIONS permission not granted")
                return
            }
        }

        val mgr = appContext.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(mgr)

        val preview = ChatNotificationFormat.formatPreviewText(
            body = message.textUtf8,
            attachmentName = message.attachmentName,
            attachmentMime = message.attachmentMime,
        )
        val ts = if (message.sentAtMs > 0L) message.sentAtMs else System.currentTimeMillis()
        val displayAlias = senderAlias.ifBlank { peerId.take(12) }

        val snapshot: List<QueuedMessage>
        val activePeerCount: Int
        val totalUnreadCount: Int
        synchronized(lock) {
            val list = unreadByPeer.getOrPut(peerId) { mutableListOf() }
            list.add(QueuedMessage(preview, ts, displayAlias))
            while (list.size > MAX_STACKED_PER_PEER) {
                list.removeAt(0)
            }
            snapshot = list.toList()
            activePeerCount = unreadByPeer.size
            totalUnreadCount = unreadByPeer.values.sumOf { it.size }
        }

        val notifId = ChatNotificationFormat.notificationIdForPeer(peerId)

        val selfPerson = Person.Builder()
            .setName("You")
            .build()
        val peerPerson = Person.Builder()
            .setKey(peerId)
            .setName(displayAlias)
            .build()

        val messagingStyle = NotificationCompat.MessagingStyle(selfPerson)
        snapshot.forEach { item ->
            messagingStyle.addMessage(item.text, item.timestampMs, peerPerson)
        }

        val openChatIntent = Intent(appContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_OPEN_CHAT_PEER_ID, peerId)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            appContext,
            notifId,
            openChatIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val replyRemoteInput = RemoteInput.Builder(KEY_REPLY_TEXT)
            .setLabel("Reply to $displayAlias…")
            .build()
        val replyIntent = Intent(appContext, ScytaleMessageActionReceiver::class.java).apply {
            action = ACTION_REPLY
            putExtra(EXTRA_PEER_ID, peerId)
        }
        val replyFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            appContext,
            notifId + 100_000,
            replyIntent,
            replyFlags
        )
        val replyAction = NotificationCompat.Action.Builder(
            0,
            "Reply",
            replyPendingIntent
        )
            .addRemoteInput(replyRemoteInput)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()

        val markReadIntent = Intent(appContext, ScytaleMessageActionReceiver::class.java).apply {
            action = ACTION_MARK_READ
            putExtra(EXTRA_PEER_ID, peerId)
        }
        val markReadPendingIntent = PendingIntent.getBroadcast(
            appContext,
            notifId + 200_000,
            markReadIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val markReadAction = NotificationCompat.Action.Builder(
            0,
            "Mark read",
            markReadPendingIntent
        )
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()

        val publicNotification = NotificationCompat.Builder(appContext, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_scytale_launcher)
            .setContentTitle("Scytale")
            .setContentText("New encrypted message")
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .build()

        val notification = NotificationCompat.Builder(appContext, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_scytale_launcher)
            .setContentTitle(displayAlias)
            .setContentText(preview)
            .setWhen(ts)
            .setShowWhen(true)
            .setStyle(messagingStyle)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .addAction(replyAction)
            .addAction(markReadAction)
            .setGroup(GROUP_KEY_MESSAGES)
            .build()

        runCatching {
            mgr.notify(notifId, notification)
            if (activePeerCount > 1) {
                val summaryOpen = PendingIntent.getActivity(
                    appContext,
                    SUMMARY_NOTIFICATION_ID,
                    Intent(appContext, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val summary = NotificationCompat.Builder(appContext, CHANNEL_MESSAGES)
                    .setSmallIcon(R.drawable.ic_scytale_launcher)
                    .setContentTitle("Scytale")
                    .setContentText("$totalUnreadCount encrypted messages from $activePeerCount chats")
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    .setGroup(GROUP_KEY_MESSAGES)
                    .setGroupSummary(true)
                    .setAutoCancel(true)
                    .setContentIntent(summaryOpen)
                    .build()
                mgr.notify(SUMMARY_NOTIFICATION_ID, summary)
            }
            ScytaleLog.i(TAG, "Posted chat notification id=$notifId for peer=${peerId.take(10)}")
        }.onFailure { err ->
            ScytaleLog.w(TAG, "Failed to post chat notification: ${err.message}")
        }
    }

    fun cancelForPeer(peerId: String) {
        val remainingPeers: Int
        synchronized(lock) {
            unreadByPeer.remove(peerId)
            remainingPeers = unreadByPeer.size
        }
        val mgr = appContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            mgr.cancel(ChatNotificationFormat.notificationIdForPeer(peerId))
            if (remainingPeers <= 1) {
                mgr.cancel(SUMMARY_NOTIFICATION_ID)
            }
        }
    }

    private fun ensureChannel(mgr: NotificationManager) {
        if (mgr.getNotificationChannel(CHANNEL_MESSAGES) == null) {
            val channel = NotificationChannel(
                CHANNEL_MESSAGES,
                "Encrypted Messages",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts for incoming Signal-encrypted peer-to-peer messages and attachments."
                enableVibration(true)
                setShowBadge(true)
            }
            mgr.createNotificationChannel(channel)
        }
    }
}
