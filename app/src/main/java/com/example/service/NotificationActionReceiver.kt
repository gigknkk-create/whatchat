package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.example.SecureChatApplication
import com.example.notifications.SecureNotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles WhatsApp/Telegram-style direct actions from message notifications:
 * - Direct inline reply via RemoteInput (replying directly without opening app)
 * - "Mark as read" action dismissing notification and updating read receipts/badges
 */
class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val conversationId = intent.getStringExtra(SecureNotificationHelper.EXTRA_CONVERSATION_ID) ?: return
        val app = context.applicationContext as? SecureChatApplication ?: return
        val coordinator = app.sessionCoordinator
        val pendingResult = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (action) {
                    SecureNotificationHelper.ACTION_DIRECT_REPLY -> {
                        val remoteInput = RemoteInput.getResultsFromIntent(intent)
                        val replyText = remoteInput?.getCharSequence(SecureNotificationHelper.KEY_TEXT_REPLY)?.toString()?.trim()
                        val peerUid = intent.getStringExtra(SecureNotificationHelper.EXTRA_PEER_UID) ?: ""
                        if (!replyText.isNullOrBlank() && peerUid.isNotBlank()) {
                            val sent = coordinator.sendDirectReply(conversationId, peerUid, replyText)
                            if (!sent) {
                                // Ensure notification stays dismissed/cleaned or user can open chat
                                coordinator.markConversationAsReadInMemory(conversationId)
                            }
                        }
                    }
                    SecureNotificationHelper.ACTION_MARK_READ -> {
                        coordinator.markConversationAsRead(conversationId)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
