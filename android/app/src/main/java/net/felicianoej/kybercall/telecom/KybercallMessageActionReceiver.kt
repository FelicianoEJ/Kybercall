package net.felicianoej.kybercall.telecom

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import net.felicianoej.kybercall.KybercallApp
import net.felicianoej.kybercall.logging.KybercallLog

/**
 * Handles inline **Reply** (`RemoteInput`) and **Mark Read** notification actions for incoming
 * encrypted 1:1 and Group messages without needing to open the app UI.
 */
class KybercallMessageActionReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "KybercallMsgAction"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val app = context.applicationContext as? KybercallApp ?: return
        val groupId = intent.getStringExtra(KybercallMessageNotifier.EXTRA_GROUP_ID)
            ?.takeIf { it.isNotBlank() }
        val peerId = intent.getStringExtra(KybercallMessageNotifier.EXTRA_PEER_ID)
            ?.takeIf { it.isNotBlank() }

        if (groupId != null) {
            when (action) {
                KybercallMessageNotifier.ACTION_REPLY -> {
                    val replyText = RemoteInput.getResultsFromIntent(intent)
                        ?.getCharSequence(KybercallMessageNotifier.KEY_REPLY_TEXT)
                        ?.toString()
                        ?.trim()
                        .orEmpty()
                    if (replyText.isNotEmpty()) {
                        KybercallLog.i(TAG, "Quick-reply sent from notification to group=${groupId.take(10)}")
                        app.repository.markGroupRead(groupId)
                        app.repository.sendGroupMessage(groupId, replyText)
                    }
                }

                KybercallMessageNotifier.ACTION_MARK_READ -> {
                    KybercallLog.i(TAG, "Marked group read from notification for group=${groupId.take(10)}")
                    app.repository.markGroupRead(groupId)
                }
            }
            return
        }

        if (peerId == null) return
        when (action) {
            KybercallMessageNotifier.ACTION_REPLY -> {
                val replyText = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(KybercallMessageNotifier.KEY_REPLY_TEXT)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                if (replyText.isNotEmpty()) {
                    KybercallLog.i(TAG, "Quick-reply sent from notification to peer=${peerId.take(10)}")
                    app.repository.markChatRead(peerId)
                    app.repository.sendChatMessage(peerId, replyText)
                }
            }

            KybercallMessageNotifier.ACTION_MARK_READ -> {
                KybercallLog.i(TAG, "Marked chat read from notification for peer=${peerId.take(10)}")
                app.repository.markChatRead(peerId)
            }
        }
    }
}
