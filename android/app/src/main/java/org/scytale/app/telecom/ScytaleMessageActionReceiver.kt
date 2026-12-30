package org.scytale.app.telecom

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import org.scytale.app.ScytaleApp
import org.scytale.app.logging.ScytaleLog

/**
 * Handles inline **Reply** (`RemoteInput`) and **Mark Read** notification actions for incoming
 * encrypted 1:1 and Group messages without needing to open the app UI.
 */
class ScytaleMessageActionReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "ScytaleMsgAction"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val app = context.applicationContext as? ScytaleApp ?: return
        val groupId = intent.getStringExtra(ScytaleMessageNotifier.EXTRA_GROUP_ID)
            ?.takeIf { it.isNotBlank() }
        val peerId = intent.getStringExtra(ScytaleMessageNotifier.EXTRA_PEER_ID)
            ?.takeIf { it.isNotBlank() }

        if (groupId != null) {
            when (action) {
                ScytaleMessageNotifier.ACTION_REPLY -> {
                    val replyText = RemoteInput.getResultsFromIntent(intent)
                        ?.getCharSequence(ScytaleMessageNotifier.KEY_REPLY_TEXT)
                        ?.toString()
                        ?.trim()
                        .orEmpty()
                    if (replyText.isNotEmpty()) {
                        ScytaleLog.i(TAG, "Quick-reply sent from notification to group=${groupId.take(10)}")
                        app.repository.markGroupRead(groupId)
                        app.repository.sendGroupMessage(groupId, replyText)
                    }
                }

                ScytaleMessageNotifier.ACTION_MARK_READ -> {
                    ScytaleLog.i(TAG, "Marked group read from notification for group=${groupId.take(10)}")
                    app.repository.markGroupRead(groupId)
                }
            }
            return
        }

        if (peerId == null) return
        when (action) {
            ScytaleMessageNotifier.ACTION_REPLY -> {
                val replyText = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(ScytaleMessageNotifier.KEY_REPLY_TEXT)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                if (replyText.isNotEmpty()) {
                    ScytaleLog.i(TAG, "Quick-reply sent from notification to peer=${peerId.take(10)}")
                    app.repository.markChatRead(peerId)
                    app.repository.sendChatMessage(peerId, replyText)
                }
            }

            ScytaleMessageNotifier.ACTION_MARK_READ -> {
                ScytaleLog.i(TAG, "Marked chat read from notification for peer=${peerId.take(10)}")
                app.repository.markChatRead(peerId)
            }
        }
    }
}
