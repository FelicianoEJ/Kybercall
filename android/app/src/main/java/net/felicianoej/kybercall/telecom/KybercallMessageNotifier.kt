package net.felicianoej.kybercall.telecom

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
import net.felicianoej.kybercall.MainActivity
import net.felicianoej.kybercall.R
import net.felicianoej.kybercall.logging.KybercallLog
import net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers
import uniffi.kybercall_ffi.FfiChatMessage
import uniffi.kybercall_ffi.FfiGroupMessage

/**
 * Pure-Kotlin helpers for 1:1 & group chat notification formatting, deterministic notification IDs,
 * and foreground suppression logic (unit-tested on the JVM without Android dependencies).
 */
object ChatNotificationFormat {
    const val NOTIFICATION_ID_BASE = 5_000
    const val NOTIFICATION_ID_SPAN = 55_000
    const val GROUP_NOTIFICATION_ID_BASE = 65_000

    fun formatPreviewText(
        body: String,
        attachmentName: String?,
        attachmentMime: String?,
        voiceDurationMs: Int? = null,
    ): String {
        val trimmedBody = body.trim()
        val attName = attachmentName?.trim().orEmpty()
        if (attName.isNotEmpty()) {
            return when {
                ChatAttachmentHelpers.isAudioMime(attachmentMime) -> {
                    val dur = voiceDurationMs?.takeIf { it > 0 }?.let {
                        " (${ChatAttachmentHelpers.formatDurationMs(it.toLong())})"
                    }.orEmpty()
                    if (trimmedBody.isNotEmpty()) "\uD83C\uDF99\uFE0F Voice note$dur · $trimmedBody"
                    else "\uD83C\uDF99\uFE0F Voice note$dur"
                }
                ChatAttachmentHelpers.isImageMime(attachmentMime) -> {
                    if (trimmedBody.isNotEmpty()) "\uD83D\uDCF7 $trimmedBody" else "\uD83D\uDCF7 Sent a photo"
                }
                else -> {
                    if (trimmedBody.isNotEmpty()) "\uD83D\uDCCE $attName · $trimmedBody" else "\uD83D\uDCCE Sent $attName"
                }
            }
        }
        return trimmedBody.ifEmpty { "New encrypted message" }
    }

    fun notificationIdForPeer(peerId: String): Int {
        val positiveHash = peerId.hashCode() and 0x7FFFFFFF
        return NOTIFICATION_ID_BASE + (positiveHash % NOTIFICATION_ID_SPAN)
    }

    fun notificationIdForGroup(groupId: String): Int {
        val positiveHash = groupId.hashCode() and 0x7FFFFFFF
        return GROUP_NOTIFICATION_ID_BASE + (positiveHash % NOTIFICATION_ID_SPAN)
    }

    fun shouldNotify(
        isAppInForeground: Boolean,
        activeChatPeerId: String?,
        incomingPeerId: String,
    ): Boolean = !(isAppInForeground && activeChatPeerId == incomingPeerId)
}

/**
 * Posts high-priority Android [NotificationCompat.MessagingStyle] alerts for incoming E2EE
 * 1:1 and Group messages (including while Kybercall is backgrounded with Always-Reachable Mode active).
 *
 * Features:
 * - High-importance `kybercall_messages_v1` channel (heads-up banner, sound, vibration, badge)
 * - Stacked per-peer and per-group conversation messages with lockscreen privacy (`VISIBILITY_PRIVATE`)
 * - Tap-to-open directly into the encrypted 1:1 or group chat thread
 * - Inline quick reply (`RemoteInput`) and one-tap **Mark Read** actions
 */
class KybercallMessageNotifier(private val appContext: Context) {

    companion object {
        private const val TAG = "KybercallMsgNotif"
        const val CHANNEL_MESSAGES = "kybercall_messages_v1"
        const val GROUP_KEY_MESSAGES = "net.felicianoej.kybercall.group.MESSAGES"
        private const val SUMMARY_NOTIFICATION_ID = 4_999
        private const val MAX_STACKED_PER_THREAD = 8

        const val EXTRA_OPEN_CHAT_PEER_ID = "net.felicianoej.kybercall.extra.OPEN_CHAT_PEER_ID"
        const val EXTRA_OPEN_GROUP_ID = "net.felicianoej.kybercall.extra.OPEN_GROUP_ID"
        const val EXTRA_PEER_ID = "net.felicianoej.kybercall.extra.PEER_ID"
        const val EXTRA_GROUP_ID = "net.felicianoej.kybercall.extra.GROUP_ID"
        const val ACTION_REPLY = "net.felicianoej.kybercall.action.CHAT_QUICK_REPLY"
        const val ACTION_MARK_READ = "net.felicianoej.kybercall.action.CHAT_MARK_READ"
        const val KEY_REPLY_TEXT = "kybercall_chat_reply_text"
    }

    private data class QueuedMessage(
        val text: String,
        val timestampMs: Long,
        val senderKey: String,
        val senderAlias: String,
    )

    private val lock = Any()
    private val unreadByThread = LinkedHashMap<String, MutableList<QueuedMessage>>()

    fun notifyIncomingMessage(
        peerId: String,
        senderAlias: String,
        message: FfiChatMessage,
    ) {
        if (!hasNotificationPermission()) return
        val mgr = appContext.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(mgr)

        val preview = ChatNotificationFormat.formatPreviewText(
            body = message.textUtf8,
            attachmentName = message.attachmentName,
            attachmentMime = message.attachmentMime,
            voiceDurationMs = message.voiceDurationMs?.toInt(),
        )
        val ts = if (message.sentAtMs > 0L) message.sentAtMs else System.currentTimeMillis()
        val displayAlias = senderAlias.ifBlank { peerId.take(12) }
        val threadKey = "peer:$peerId"
        val notifId = ChatNotificationFormat.notificationIdForPeer(peerId)

        val (snapshot, activeThreads, totalUnread) = enqueueLocked(
            threadKey = threadKey,
            msg = QueuedMessage(preview, ts, peerId, displayAlias),
        )

        val selfPerson = Person.Builder().setName("You").build()
        val messagingStyle = NotificationCompat.MessagingStyle(selfPerson)
        snapshot.forEach { item ->
            val person = Person.Builder().setKey(item.senderKey).setName(item.senderAlias).build()
            messagingStyle.addMessage(item.text, item.timestampMs, person)
        }

        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_OPEN_CHAT_PEER_ID, peerId)
        }
        val replyIntent = Intent(appContext, KybercallMessageActionReceiver::class.java).apply {
            action = ACTION_REPLY
            putExtra(EXTRA_PEER_ID, peerId)
        }
        val markReadIntent = Intent(appContext, KybercallMessageActionReceiver::class.java).apply {
            action = ACTION_MARK_READ
            putExtra(EXTRA_PEER_ID, peerId)
        }

        postNotification(
            mgr = mgr,
            notifId = notifId,
            title = displayAlias,
            preview = preview,
            replyLabel = "Reply to $displayAlias…",
            timestampMs = ts,
            messagingStyle = messagingStyle,
            openIntent = openIntent,
            replyIntent = replyIntent,
            markReadIntent = markReadIntent,
            activeThreads = activeThreads,
            totalUnread = totalUnread,
            logSubject = "peer=${peerId.take(10)}",
        )
    }

    fun notifyIncomingGroupMessage(
        groupId: String,
        groupName: String,
        message: FfiGroupMessage,
    ) {
        if (!hasNotificationPermission()) return
        val mgr = appContext.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(mgr)

        val preview = ChatNotificationFormat.formatPreviewText(
            body = message.textUtf8,
            attachmentName = message.attachmentName,
            attachmentMime = message.attachmentMime,
            voiceDurationMs = message.voiceDurationMs?.toInt(),
        )
        val ts = if (message.sentAtMs > 0L) message.sentAtMs else System.currentTimeMillis()
        val senderName = message.senderAlias.ifBlank { message.senderPeerId.take(12) }
        val displayGroup = groupName.ifBlank { "Encrypted Group" }
        val threadKey = "group:$groupId"
        val notifId = ChatNotificationFormat.notificationIdForGroup(groupId)

        val (snapshot, activeThreads, totalUnread) = enqueueLocked(
            threadKey = threadKey,
            msg = QueuedMessage(preview, ts, message.senderPeerId, senderName),
        )

        val selfPerson = Person.Builder().setName("You").build()
        val messagingStyle = NotificationCompat.MessagingStyle(selfPerson)
            .setConversationTitle(displayGroup)
            .setGroupConversation(true)
        snapshot.forEach { item ->
            val person = Person.Builder().setKey(item.senderKey).setName(item.senderAlias).build()
            messagingStyle.addMessage(item.text, item.timestampMs, person)
        }

        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_OPEN_GROUP_ID, groupId)
        }
        val replyIntent = Intent(appContext, KybercallMessageActionReceiver::class.java).apply {
            action = ACTION_REPLY
            putExtra(EXTRA_GROUP_ID, groupId)
        }
        val markReadIntent = Intent(appContext, KybercallMessageActionReceiver::class.java).apply {
            action = ACTION_MARK_READ
            putExtra(EXTRA_GROUP_ID, groupId)
        }

        postNotification(
            mgr = mgr,
            notifId = notifId,
            title = displayGroup,
            preview = "$senderName: $preview",
            replyLabel = "Reply to $displayGroup…",
            timestampMs = ts,
            messagingStyle = messagingStyle,
            openIntent = openIntent,
            replyIntent = replyIntent,
            markReadIntent = markReadIntent,
            activeThreads = activeThreads,
            totalUnread = totalUnread,
            logSubject = "group=${groupId.take(10)}",
        )
    }

    fun cancelForPeer(peerId: String) {
        cancelThread("peer:$peerId", ChatNotificationFormat.notificationIdForPeer(peerId))
    }

    fun cancelForGroup(groupId: String) {
        cancelThread("group:$groupId", ChatNotificationFormat.notificationIdForGroup(groupId))
    }

    fun cancelAll() {
        synchronized(lock) {
            unreadByThread.clear()
        }
        val mgr = appContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching { mgr.cancelAll() }
    }

    private fun cancelThread(threadKey: String, notifId: Int) {
        val remainingThreads: Int
        synchronized(lock) {
            unreadByThread.remove(threadKey)
            remainingThreads = unreadByThread.size
        }
        val mgr = appContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            mgr.cancel(notifId)
            if (remainingThreads <= 1) {
                mgr.cancel(SUMMARY_NOTIFICATION_ID)
            }
        }
    }

    private fun enqueueLocked(
        threadKey: String,
        msg: QueuedMessage,
    ): Triple<List<QueuedMessage>, Int, Int> {
        synchronized(lock) {
            val list = unreadByThread.getOrPut(threadKey) { mutableListOf() }
            list.add(msg)
            while (list.size > MAX_STACKED_PER_THREAD) {
                list.removeAt(0)
            }
            return Triple(
                list.toList(),
                unreadByThread.size,
                unreadByThread.values.sumOf { it.size },
            )
        }
    }

    private fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                KybercallLog.w(TAG, "Skipping chat notification: POST_NOTIFICATIONS permission not granted")
                return false
            }
        }
        return true
    }

    private fun postNotification(
        mgr: NotificationManager,
        notifId: Int,
        title: String,
        preview: String,
        replyLabel: String,
        timestampMs: Long,
        messagingStyle: NotificationCompat.MessagingStyle,
        openIntent: Intent,
        replyIntent: Intent,
        markReadIntent: Intent,
        activeThreads: Int,
        totalUnread: Int,
        logSubject: String,
    ) {
        val contentPendingIntent = PendingIntent.getActivity(
            appContext,
            notifId,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val replyRemoteInput = RemoteInput.Builder(KEY_REPLY_TEXT)
            .setLabel(replyLabel)
            .build()
        val replyFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            appContext,
            notifId + 150_000,
            replyIntent,
            replyFlags
        )
        val replyAction = NotificationCompat.Action.Builder(0, "Reply", replyPendingIntent)
            .addRemoteInput(replyRemoteInput)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()

        val markReadPendingIntent = PendingIntent.getBroadcast(
            appContext,
            notifId + 300_000,
            markReadIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val markReadAction = NotificationCompat.Action.Builder(0, "Mark read", markReadPendingIntent)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()

        val publicNotification = NotificationCompat.Builder(appContext, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_kybercall_notification)
            .setContentTitle("Kybercall")
            .setContentText("New encrypted message")
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .build()

        val notification = NotificationCompat.Builder(appContext, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_kybercall_notification)
            .setContentTitle(title)
            .setContentText(preview)
            .setWhen(timestampMs)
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
            if (activeThreads > 1) {
                val summaryOpen = PendingIntent.getActivity(
                    appContext,
                    SUMMARY_NOTIFICATION_ID,
                    Intent(appContext, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val summary = NotificationCompat.Builder(appContext, CHANNEL_MESSAGES)
                    .setSmallIcon(R.drawable.ic_kybercall_notification)
                    .setContentTitle("Kybercall")
                    .setContentText("$totalUnread encrypted messages across $activeThreads chats")
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    .setGroup(GROUP_KEY_MESSAGES)
                    .setGroupSummary(true)
                    .setAutoCancel(true)
                    .setContentIntent(summaryOpen)
                    .build()
                mgr.notify(SUMMARY_NOTIFICATION_ID, summary)
            }
            KybercallLog.i(TAG, "Posted chat notification id=$notifId for $logSubject")
        }.onFailure { err ->
            KybercallLog.w(TAG, "Failed to post chat notification: ${err.message}")
        }
    }

    private fun ensureChannel(mgr: NotificationManager) {
        if (mgr.getNotificationChannel(CHANNEL_MESSAGES) == null) {
            val channel = NotificationChannel(
                CHANNEL_MESSAGES,
                "Encrypted Messages",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts for incoming Signal-encrypted 1:1 and group messages, voice notes, and attachments."
                enableVibration(true)
                setShowBadge(true)
            }
            mgr.createNotificationChannel(channel)
        }
    }
}
