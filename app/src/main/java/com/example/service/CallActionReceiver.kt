package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.SecureChatApplication
import com.example.notifications.SecureNotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles Decline / Hang Up actions directly from incoming or ongoing CallStyle notifications
 * without forcing the Activity open.
 */
class CallActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val callId = intent.getStringExtra(SecureNotificationHelper.EXTRA_CALL_ID) ?: return
        val app = context.applicationContext as? SecureChatApplication ?: return
        val coordinator = app.sessionCoordinator
        val pendingResult = goAsync()

        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                when (action) {
                    ACTION_DECLINE_CALL -> coordinator.declineCallById(callId)
                    ACTION_HANGUP_CALL -> coordinator.endActiveCallById(callId)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_DECLINE_CALL = "com.example.action.DECLINE_CALL"
        const val ACTION_HANGUP_CALL = "com.example.action.HANGUP_CALL"
    }
}
