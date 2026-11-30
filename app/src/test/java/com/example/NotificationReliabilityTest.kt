package com.example

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.example.notifications.NotificationMessageItem
import com.example.notifications.SecureNotificationHelper
import com.example.service.BootAndPackageReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class NotificationReliabilityTest {

    @Test
    fun `conversationNotificationId avoids reserved service and summary ids`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = SecureNotificationHelper(context)

        val ids = listOf("conv_1", "conv_2", "101", "102", "10001", "userA_userB")
            .map { helper.conversationNotificationId(it) }

        ids.forEach { id ->
            assertTrue("Notification ID $id must be >= 20000", id >= 20_000)
            assertNotEquals(SecureNotificationHelper.NOTIFICATION_ID_BG_SERVICE, id)
            assertNotEquals(SecureNotificationHelper.NOTIFICATION_ID_ONGOING_CALL, id)
            assertNotEquals(SecureNotificationHelper.SUMMARY_NOTIFICATION_ID, id)
        }
    }

    @Test
    fun `showNewMessageNotification stacks multiple unread messages and cancels summary when cleared`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appShadow = Shadows.shadowOf(context as android.app.Application)
        appShadow.grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)

        val helper = SecureNotificationHelper(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        helper.showNewMessageNotification(
            conversationId = "conv_alpha",
            senderName = "Alice",
            decryptedPreview = "Second message",
            showPreview = true,
            peerUid = "uid_alice",
            unreadCount = 2,
            newMessages = listOf(
                NotificationMessageItem("First message", 1_000L),
                NotificationMessageItem("Second message", 2_000L)
            )
        )

        val convId = helper.conversationNotificationId("conv_alpha")
        val posted = nm.activeNotifications.firstOrNull { it.id == convId }?.notification
        assertNotNull("Expected conversation notification to be posted", posted)

        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted!!)
        assertNotNull("Expected MessagingStyle", style)
        assertEquals(2, style!!.messages.size)
        assertEquals("First message", style.messages[0].text.toString())
        assertEquals("Second message", style.messages[1].text.toString())

        val summaryBefore = nm.activeNotifications.any { it.id == SecureNotificationHelper.SUMMARY_NOTIFICATION_ID }
        assertTrue("Expected summary notification while chat notification is active", summaryBefore)

        helper.cancelConversationNotification("conv_alpha")
        val summaryAfter = nm.activeNotifications.any { it.id == SecureNotificationHelper.SUMMARY_NOTIFICATION_ID }
        assertFalse("Summary notification should be cancelled when last chat is dismissed", summaryAfter)
    }

    @Test
    fun `showNewMessageNotification hides plaintext when showPreview is false`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appShadow = Shadows.shadowOf(context as android.app.Application)
        appShadow.grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)

        val helper = SecureNotificationHelper(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        helper.showNewMessageNotification(
            conversationId = "conv_secret",
            senderName = "Bob",
            decryptedPreview = "Top secret OTP 1234",
            showPreview = false,
            peerUid = "uid_bob",
            unreadCount = 3
        )

        val convId = helper.conversationNotificationId("conv_secret")
        val posted: Notification = nm.activeNotifications.first { it.id == convId }.notification
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted)!!
        assertEquals(1, style.messages.size)
        assertFalse(style.messages[0].text.toString().contains("1234"))
        assertTrue(style.messages[0].text.toString().contains("3 new end-to-end encrypted messages"))
    }

    @Test
    fun `BootAndPackageReceiver supports standard, unlock, and OEM quickboot actions`() {
        assertTrue(BootAndPackageReceiver.SUPPORTED_ACTIONS.contains(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(BootAndPackageReceiver.SUPPORTED_ACTIONS.contains(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertTrue(BootAndPackageReceiver.SUPPORTED_ACTIONS.contains(Intent.ACTION_USER_UNLOCKED))
        assertTrue(BootAndPackageReceiver.SUPPORTED_ACTIONS.contains("com.htc.intent.action.QUICKBOOT_POWERON"))
        assertTrue(BootAndPackageReceiver.SUPPORTED_ACTIONS.contains("android.intent.action.QUICKBOOT_POWERON"))
    }

    @Test
    fun `summary notification silences itself and sendTestNotification posts when permitted`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appShadow = Shadows.shadowOf(context as Application)
        appShadow.grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)

        val helper = SecureNotificationHelper(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        helper.showNewMessageNotification(
            conversationId = "conv_group_test",
            senderName = "Test User",
            decryptedPreview = "Hello",
            showPreview = true
        )

        val summary = nm.activeNotifications.first {
            it.id == SecureNotificationHelper.SUMMARY_NOTIFICATION_ID
        }.notification
        assertEquals(
            Notification.GROUP_ALERT_CHILDREN,
            summary.groupAlertBehavior
        )

        assertTrue(helper.sendTestNotification())
        assertTrue(nm.activeNotifications.any { it.id == SecureNotificationHelper.NOTIFICATION_ID_TEST })
    }

    @Test
    fun `WhatChatMessagingService is registered in manifest for FCM events`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        val intent = Intent("com.google.firebase.MESSAGING_EVENT").setPackage(context.packageName)
        val resolveInfos = pm.queryIntentServices(intent, 0)
        assertTrue(
            "WhatChatMessagingService must be registered for com.google.firebase.MESSAGING_EVENT",
            resolveInfos.any { it.serviceInfo.name.contains("WhatChatMessagingService") }
        )
    }
}
