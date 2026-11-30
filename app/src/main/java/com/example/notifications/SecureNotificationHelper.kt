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
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.service.CallActionReceiver
import com.example.service.NotificationActionReceiver
import java.util.concurrent.ConcurrentHashMap

data class NotificationMessageItem(
    val text: String,
    val timestampMillis: Long
)

/**
 * Manages Android notification channels, CallStyle incoming/ongoing call notifications with
 * full-screen lockscreen intents, message notifications with deep links, and silent foreground
 * service notifications.
 */
class SecureNotificationHelper(private val context: Context) {

    private val conversationMessageHistory = ConcurrentHashMap<String, MutableList<NotificationMessageItem>>()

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
            try {
                nm.cancel(NOTIFICATION_ID_BG_SERVICE)
            } catch (_: Exception) {
            }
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

    fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun isMessageChannelBlocked(): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
            val channel = nm.getNotificationChannel(CHANNEL_MESSAGES) ?: return false
            return channel.importance == NotificationManager.IMPORTANCE_NONE
        }
        return false
    }

    fun openNotificationSettings() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, CHANNEL_MESSAGES)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = android.net.Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        runCatching { context.startActivity(intent) }
    }

    fun sendTestNotification(): Boolean {
        if (!canPostNotifications() || isMessageChannelBlocked()) return false
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_TEST,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_whatchat)
            .setContentTitle("WhatChat Test Notification")
            .setContentText("Notifications & alerts are working properly on this device.")
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setColor(0xFF00A884.toInt())
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID_TEST, notification)
            true
        } catch (_: SecurityException) {
            false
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
            .setSmallIcon(R.drawable.ic_stat_whatchat)
            .setContentTitle(context.getString(R.string.bg_service_notification_title))
            .setContentText(context.getString(R.string.bg_service_notification_text))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(false)
            .setAutoCancel(true)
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
            .setSmallIcon(R.drawable.ic_stat_whatchat)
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
            conversationNotificationId(conversationId),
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
            (conversationNotificationId(conversationId) * 31) + 11,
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
            (conversationNotificationId(conversationId) * 31) + 12,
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
        unreadCount: Int = 1,
        newMessages: List<NotificationMessageItem> = emptyList()
    ) {
        if (!canPostNotifications()) return
        val incomingItems = if (newMessages.isNotEmpty()) {
            newMessages
        } else {
            listOf(NotificationMessageItem(decryptedPreview, System.currentTimeMillis()))
        }

        val displayItems = if (showPreview) {
            val history = conversationMessageHistory.getOrPut(conversationId) { mutableListOf() }
            synchronized(history) {
                incomingItems.forEach { item ->
                    if (history.none { it.text == item.text && it.timestampMillis == item.timestampMillis }) {
                        history.add(item)
                    }
                }
                while (history.size > MAX_THREAD_MESSAGES) {
                    history.removeAt(0)
                }
                history.toList()
            }
        } else {
            conversationMessageHistory.remove(conversationId)
            val label = if (unreadCount > 1) {
                "$unreadCount new end-to-end encrypted messages"
            } else {
                "New end-to-end encrypted message"
            }
            listOf(NotificationMessageItem(label, incomingItems.last().timestampMillis))
        }

        val latestText = displayItems.last().text

        val userPerson = Person.Builder()
            .setName("You")
            .build()

        val senderPerson = Person.Builder()
            .setName(senderName)
            .setKey(peerUid.ifBlank { conversationId })
            .build()

        val messagingStyle = NotificationCompat.MessagingStyle(userPerson)
            .setConversationTitle(senderName)
        displayItems.forEach { item ->
            messagingStyle.addMessage(item.text, item.timestampMillis, senderPerson)
        }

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
            .setSmallIcon(R.drawable.ic_stat_whatchat)
            .setContentTitle(senderName)
            .setContentText(latestText)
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
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .build()

        try {
            val nm = NotificationManagerCompat.from(context)
            val notifId = conversationNotificationId(conversationId)
            nm.notify(notifId, notification)

            val activeMessageCount = countActiveMessageNotifications().coerceAtLeast(1)
            val summaryText = if (activeMessageCount == 1) {
                "1 unread chat"
            } else {
                "$activeMessageCount unread chats"
            }
            val summaryNotification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
                .setSmallIcon(R.drawable.ic_stat_whatchat)
                .setStyle(
                    NotificationCompat.InboxStyle()
                        .setSummaryText(summaryText)
                )
                .setGroup(GROUP_MESSAGES)
                .setGroupSummary(true)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setSilent(true)
                .setOnlyAlertOnce(true)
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
            .setSmallIcon(R.drawable.ic_stat_whatchat)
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
            .setSmallIcon(R.drawable.ic_stat_whatchat)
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
            .setSmallIcon(R.drawable.ic_stat_whatchat)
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
        conversationMessageHistory.remove(conversationId)
        cancelNotification(conversationNotificationId(conversationId))
        cancelSummaryIfNoActiveMessages()
    }

    fun clearAllMessageNotifications() {
        conversationMessageHistory.clear()
        val sysNm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            sysNm.activeNotifications
                .filter { sbn ->
                    sbn.id == SUMMARY_NOTIFICATION_ID ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                            sbn.notification.channelId == CHANNEL_MESSAGES) ||
                        sbn.notification.group == GROUP_MESSAGES
                }
                .forEach { sbn -> sysNm.cancel(sbn.id) }
        }
    }

    private fun countActiveMessageNotifications(): Int {
        val sysNm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return 0
        return runCatching {
            sysNm.activeNotifications.count { sbn ->
                sbn.id != SUMMARY_NOTIFICATION_ID &&
                    (sbn.notification.group == GROUP_MESSAGES ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                            sbn.notification.channelId == CHANNEL_MESSAGES))
            }
        }.getOrDefault(0)
    }

    private fun cancelSummaryIfNoActiveMessages() {
        if (countActiveMessageNotifications() == 0) {
            cancelNotification(SUMMARY_NOTIFICATION_ID)
        }
    }

    fun cancelNotification(id: Int) {
        try {
            NotificationManagerCompat.from(context).cancel(id)
        } catch (_: Exception) {
        }
    }

    fun conversationNotificationId(conversationId: String): Int =
        ((conversationId.hashCode() and 0x7FFFFFFF) % 1_000_000) + 20_000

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
        const val NOTIFICATION_ID_TEST = 103
        const val SUMMARY_NOTIFICATION_ID = 10001
        const val MAX_THREAD_MESSAGES = 6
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
