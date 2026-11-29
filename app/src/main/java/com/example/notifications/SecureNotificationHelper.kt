package com.example.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.service.CallActionReceiver
import com.example.service.NotificationActionReceiver

/**
 * Manages Android notification channels, CallStyle incoming/ongoing call notifications with
 * full-screen lockscreen intents, message notifications with deep links, and silent foreground
 * service notifications.
 */
class SecureNotificationHelper(private val context: Context) {

    init {
        ensureChannels()
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val bgChannel = NotificationChannel(
                CHANNEL_BACKGROUND_SERVICE,
                context.getString(R.string.bg_service_channel_name),
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Keeps messaging and call signaling ready"
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
                setSound(null, null)
            }

            val msgChannel = NotificationChannel(
                CHANNEL_MESSAGES,
                "Encrypted Messages",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts for new end-to-end encrypted messages"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 250, 150, 250)
                setShowBadge(true)
                enableLights(true)
                lightColor = 0xFF00A884.toInt()
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }

            val callChannel = NotificationChannel(
                CHANNEL_INCOMING_CALLS,
                "Incoming Calls",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Full-screen alerts for incoming encrypted audio, video, and instant voice calls"
                enableVibration(false) // CallTonePlayer manages looping vibration and ringtone
                setSound(null, null)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }

            val activeCallChannel = NotificationChannel(
                CHANNEL_ACTIVE_CALLS,
                context.getString(R.string.active_call_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Ongoing encrypted call controls"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }

            val missedChannel = NotificationChannel(
                CHANNEL_MISSED_CALLS,
                "Missed Calls",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Alerts for missed audio and video calls"
            }

            nm.createNotificationChannels(
                listOf(bgChannel, msgChannel, callChannel, activeCallChannel, missedChannel)
            )
        }
    }

    fun canPostNotifications(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun canUseFullScreenIntent(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.canUseFullScreenIntent()
        } else {
            true
        }
    }

    fun buildBackgroundServiceNotification(): Notification {
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_BG_SERVICE,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, CHANNEL_BACKGROUND_SERVICE)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(context.getString(R.string.bg_service_notification_title))
            .setContentText(context.getString(R.string.bg_service_notification_text))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentPendingIntent)
            .build()
    }

    fun buildOngoingCallNotification(
        callId: String,
        peerName: String,
        isVideo: Boolean,
        isInstantVoice: Boolean
    ): Notification {
        val person = Person.Builder()
            .setName(peerName)
            .setImportant(true)
            .build()

        val contentIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_CALL_ACTION, ACTION_OPEN_CALL)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            (callId.hashCode() * 31) + 1,
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val hangupIntent = Intent(context, CallActionReceiver::class.java).apply {
            action = CallActionReceiver.ACTION_HANGUP_CALL
            putExtra(EXTRA_CALL_ID, callId)
        }
        val hangupPendingIntent = PendingIntent.getBroadcast(
            context,
            (callId.hashCode() * 31) + 2,
            hangupIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val subtitle = when {
            isInstantVoice -> "Encrypted instant voice"
            isVideo -> "Encrypted video call"
            else -> "Encrypted voice call"
        }

        return NotificationCompat.Builder(context, CHANNEL_ACTIVE_CALLS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(peerName)
            .setContentText(subtitle)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .setUsesChronometer(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(contentPendingIntent)
            .addPerson(person)
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(person, hangupPendingIntent))
            .build()
    }

    private fun openConversationPendingIntent(conversationId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_CONVERSATION_ID, conversationId)
            putExtra(EXTRA_CALL_ACTION, ACTION_OPEN_CHAT)
        }
        return PendingIntent.getActivity(
            context,
            conversationId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createDirectReplyPendingIntent(conversationId: String, peerUid: String): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_DIRECT_REPLY
            putExtra(EXTRA_CONVERSATION_ID, conversationId)
            putExtra(EXTRA_PEER_UID, peerUid)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getBroadcast(
            context,
            (conversationId.hashCode() * 31) + 11,
            intent,
            flags
        )
    }

    private fun createMarkReadPendingIntent(conversationId: String): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_MARK_READ
            putExtra(EXTRA_CONVERSATION_ID, conversationId)
        }
        return PendingIntent.getBroadcast(
            context,
            (conversationId.hashCode() * 31) + 12,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun showNewMessageNotification(
        conversationId: String,
        senderName: String,
        decryptedPreview: String,
        showPreview: Boolean,
        peerUid: String = "",
        unreadCount: Int = 1
    ) {
        if (!canPostNotifications()) return
        val content = if (showPreview) decryptedPreview else "New end-to-end encrypted message"

        val userPerson = Person.Builder()
            .setName("You")
            .build()

        val senderPerson = Person.Builder()
            .setName(senderName)
            .setKey(peerUid.ifBlank { conversationId })
            .build()

        val messagingStyle = NotificationCompat.MessagingStyle(userPerson)
            .setConversationTitle(senderName)
            .addMessage(content, System.currentTimeMillis(), senderPerson)

        val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel("Reply")
            .build()

        val replyAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            "Reply",
            createDirectReplyPendingIntent(conversationId, peerUid)
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .build()

        val markReadAction = NotificationCompat.Action.Builder(
            0,
            "Mark as read",
            createMarkReadPendingIntent(conversationId)
        )
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .build()

        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(senderName)
            .setContentText(content)
            .setStyle(messagingStyle)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setNumber(unreadCount)
            .setColor(0xFF00A884.toInt()) // Emerald WhatsApp Accent
            .setAutoCancel(true)
            .setContentIntent(openConversationPendingIntent(conversationId))
            .addAction(replyAction)
            .addAction(markReadAction)
            .setGroup(GROUP_MESSAGES)
            .build()

        try {
            val nm = NotificationManagerCompat.from(context)
            nm.notify(conversationId.hashCode(), notification)

            val summaryNotification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setStyle(
                    NotificationCompat.InboxStyle()
                        .setSummaryText("WhatChat")
                )
                .setGroup(GROUP_MESSAGES)
                .setGroupSummary(true)
                .setAutoCancel(true)
                .setColor(0xFF00A884.toInt())
                .build()
            nm.notify(SUMMARY_NOTIFICATION_ID, summaryNotification)
        } catch (_: SecurityException) {
        }
    }

    fun showIncomingCallNotification(
        callId: String,
        callerName: String,
        isVideo: Boolean
    ) {
        if (!canPostNotifications()) return

        val callerPerson = Person.Builder()
            .setName(callerName)
            .setImportant(true)
            .build()

        val fullScreenIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_CALL_ACTION, ACTION_INCOMING_CALL)
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            context,
            (callId.hashCode() * 31) + 3,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val answerIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_CALL_ACTION, ACTION_ANSWER_CALL)
        }
        val answerPendingIntent = PendingIntent.getActivity(
            context,
            (callId.hashCode() * 31) + 4,
            answerIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val declineIntent = Intent(context, CallActionReceiver::class.java).apply {
            action = CallActionReceiver.ACTION_DECLINE_CALL
            putExtra(EXTRA_CALL_ID, callId)
        }
        val declinePendingIntent = PendingIntent.getBroadcast(
            context,
            (callId.hashCode() * 31) + 5,
            declineIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val subtitle = if (isVideo) "Incoming encrypted video call" else "Incoming encrypted audio call"
        val notification = NotificationCompat.Builder(context, CHANNEL_INCOMING_CALLS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(callerName)
            .setContentText(subtitle)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(fullScreenPendingIntent)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .addPerson(callerPerson)
            .setStyle(
                NotificationCompat.CallStyle.forIncomingCall(
                    callerPerson,
                    declinePendingIntent,
                    answerPendingIntent
                )
            )
            .build()
        try {
            NotificationManagerCompat.from(context).notify(callNotificationId(callId), notification)
        } catch (_: SecurityException) {
        }
    }

    fun showInstantVoiceLaunchNotification(
        callId: String,
        callerName: String
    ) {
        if (!canPostNotifications()) return

        val callerPerson = Person.Builder()
            .setName(callerName)
            .setImportant(true)
            .build()

        val fullScreenIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_CALL_ACTION, ACTION_OPEN_CALL)
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            context,
            (callId.hashCode() * 31) + 6,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val hangupIntent = Intent(context, CallActionReceiver::class.java).apply {
            action = CallActionReceiver.ACTION_HANGUP_CALL
            putExtra(EXTRA_CALL_ID, callId)
        }
        val hangupPendingIntent = PendingIntent.getBroadcast(
            context,
            (callId.hashCode() * 31) + 7,
            hangupIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_INCOMING_CALLS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(callerName)
            .setContentText("Instant voice connected")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(fullScreenPendingIntent)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .addPerson(callerPerson)
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(callerPerson, hangupPendingIntent))
            .build()
        try {
            NotificationManagerCompat.from(context).notify(callNotificationId(callId), notification)
        } catch (_: SecurityException) {
        }
    }

    fun showMissedCallNotification(
        callId: String,
        callerName: String,
        isVideo: Boolean
    ) {
        if (!canPostNotifications()) return
        val label = if (isVideo) "Missed encrypted video call" else "Missed encrypted audio call"
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_CALL_ACTION, ACTION_OPEN_CALL_HISTORY)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            callId.hashCode() + 17,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_MISSED_CALLS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(label)
            .setContentText("From $callerName")
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(callId.hashCode() + 17, notification)
        } catch (_: SecurityException) {
        }
    }

    fun cancelCallNotification(callId: String) {
        cancelNotification(callNotificationId(callId))
    }

    fun cancelConversationNotification(conversationId: String) {
        cancelNotification(conversationId.hashCode())
    }

    fun cancelNotification(id: Int) {
        try {
            NotificationManagerCompat.from(context).cancel(id)
        } catch (_: Exception) {
        }
    }

    private fun callNotificationId(callId: String): Int =
        (callId.hashCode() and 0x7FFFFFFF).coerceAtLeast(1000)

    companion object {
        const val CHANNEL_BACKGROUND_SERVICE = "securechat_bg_service"
        const val CHANNEL_MESSAGES = "securechat_messages"
        const val CHANNEL_INCOMING_CALLS = "securechat_incoming_calls_v2"
        const val CHANNEL_ACTIVE_CALLS = "securechat_active_calls"
        const val CHANNEL_MISSED_CALLS = "securechat_missed_calls"

        const val NOTIFICATION_ID_BG_SERVICE = 101
        const val NOTIFICATION_ID_ONGOING_CALL = 102
        const val SUMMARY_NOTIFICATION_ID = 10001
        const val GROUP_MESSAGES = "com.example.whatchat.MESSAGES"

        const val KEY_TEXT_REPLY = "key_text_reply"
        const val ACTION_DIRECT_REPLY = "com.example.action.DIRECT_REPLY"
        const val ACTION_MARK_READ = "com.example.action.MARK_READ"
        const val EXTRA_PEER_UID = "extra_peer_uid"

        const val EXTRA_CONVERSATION_ID = "extra_conversation_id"
        const val EXTRA_CALL_ID = "extra_call_id"
        const val EXTRA_CALL_ACTION = "extra_call_action"

        const val ACTION_OPEN_CHAT = "open_chat"
        const val ACTION_INCOMING_CALL = "incoming_call"
        const val ACTION_ANSWER_CALL = "answer_call"
        const val ACTION_OPEN_CALL = "open_call"
        const val ACTION_OPEN_CALL_HISTORY = "open_call_history"
    }
}
