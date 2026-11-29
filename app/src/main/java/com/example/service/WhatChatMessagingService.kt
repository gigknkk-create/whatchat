package com.example.service

import android.content.Intent
import android.util.Log
import com.example.SecureChatApplication
import com.example.notifications.SecureNotificationHelper
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * FCM (Firebase Cloud Messaging) service — the WhatsApp-style wakeup mechanism.
 *
 * How it works (same as WhatsApp/Signal/Telegram):
 * 1. When a new message/call arrives in Firestore, a Cloud Function sends a HIGH-PRIORITY
 *    FCM **data** message (not a notification message) to the recipient's device token.
 * 2. Android's FCM system layer wakes this service even when the app is killed/swiped.
 *    No battery-unrestricted permission needed — FCM bypasses OEM doze/kill completely.
 * 3. We start SecureBackgroundService (Firestore listener) + trigger a sync.
 * 4. The coordinator fetches the actual message from Firestore and shows the notification.
 *
 * Data message payload fields (sent by Cloud Function):
 *   type         → "new_message" | "incoming_call" | "missed_call"
 *   conversationId → Firestore conversation doc ID
 *   senderUid    → UID of the sender (for quick dedup)
 *   callId       → (only for call types) Firestore call doc ID
 */
class WhatChatMessagingService : FirebaseMessagingService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "FCM token refreshed")
        // Save to Firestore so Cloud Functions can reach this device.
        // Only save if user is signed in; otherwise AppUpdateManager/LoginFlow saves on next login.
        val uid = Firebase.auth.currentUser?.uid ?: return
        scope.launch {
            val app = applicationContext as? SecureChatApplication ?: return@launch
            app.repository.saveFcmToken(uid, token)
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)

        val type = remoteMessage.data["type"] ?: return
        val conversationId = remoteMessage.data["conversationId"].orEmpty()
        val senderUid = remoteMessage.data["senderUid"].orEmpty()
        val senderName = remoteMessage.data["senderName"].orEmpty()
        val callId = remoteMessage.data["callId"].orEmpty()
        val callType = remoteMessage.data["callType"].orEmpty()
        val isVideo = callType.equals("VIDEO", ignoreCase = true)

        Log.d(TAG, "FCM received: type=$type convId=$conversationId sender=$senderUid senderName=$senderName")

        val uid = Firebase.auth.currentUser?.uid
        if (uid == null) {
            Log.w(TAG, "FCM arrived but no signed-in user — ignoring")
            return
        }

        // Wake up the persistent listener service (creates Firestore snapshot listeners)
        SecureBackgroundService.start(applicationContext)

        scope.launch {
            val app = applicationContext as? SecureChatApplication ?: return@launch
            when (type) {
                "new_message" -> {
                    // Let coordinator do a targeted server-pull for this conversation
                    app.sessionCoordinator.onFcmMessageArrived(conversationId, senderUid, senderName)
                }
                "incoming_call", "instant_call" -> {
                    // Coordinator will find the RINGING call and show call notification
                    app.sessionCoordinator.onFcmCallArrived(callId, conversationId)
                }
                "missed_call" -> {
                    // Show a "Missed call" notification even after the call doc is MISSED
                    app.sessionCoordinator.onFcmMissedCall(callId, conversationId, senderUid, isVideo)
                }
                else -> {
                    // Generic wakeup — full sync
                    app.sessionCoordinator.triggerBackgroundNotificationCatchup()
                }
            }
        }
    }

    companion object {
        private const val TAG = "WhatChatFCM"
    }
}
