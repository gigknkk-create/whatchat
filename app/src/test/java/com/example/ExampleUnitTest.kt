package com.example

import com.example.data.PRESENCE_FRESHNESS_WINDOW_MS
import com.example.data.PublicProfile
import com.example.data.isEffectivelyOnline
import com.example.session.BackgroundNotificationPolicy
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class ExampleUnitTest {
    @Test
    fun presenceFreshness_marksRecentHeartbeatOnline() {
        val now = 1_700_000_000_000L
        val recent = PublicProfile(
            userId = "u1",
            online = true,
            lastSeen = Timestamp(Date(now - 30_000L))
        )
        assertTrue(recent.isEffectivelyOnline(now))
    }

    @Test
    fun presenceFreshness_marksStaleHeartbeatOffline() {
        val now = 1_700_000_000_000L
        val stale = PublicProfile(
            userId = "u1",
            online = true,
            lastSeen = Timestamp(Date(now - PRESENCE_FRESHNESS_WINDOW_MS - 1_000L))
        )
        assertFalse(stale.isEffectivelyOnline(now))
    }

    @Test
    fun presenceFreshness_respectsExplicitOfflineFlag() {
        val now = 1_700_000_000_000L
        val offline = PublicProfile(
            userId = "u1",
            online = false,
            lastSeen = Timestamp(Date(now))
        )
        assertFalse(offline.isEffectivelyOnline(now))
    }

    @Test
    fun notificationPolicy_allowsFreshUnreadIncomingMessageInBackground() {
        val shouldNotify = BackgroundNotificationPolicy.shouldNotifyForMessage(
            messageId = "msg_1",
            senderUid = "peer_1",
            myUid = "me_1",
            status = "SENT",
            deleted = false,
            createdAtMillis = 2_000L,
            clearedAtMillis = 1_000L,
            isConversationVisibleInForeground = false,
            isSenderBlocked = false,
            isConversationMuted = false,
            notificationsEnabled = true,
            alreadyNotifiedIds = emptySet()
        )
        assertTrue(shouldNotify)
    }

    @Test
    fun notificationPolicy_suppressesDuplicateOrOwnOrReadOrVisibleMessages() {
        assertFalse(
            BackgroundNotificationPolicy.shouldNotifyForMessage(
                messageId = "msg_1",
                senderUid = "me_1",
                myUid = "me_1",
                status = "SENT",
                deleted = false,
                createdAtMillis = 2_000L,
                clearedAtMillis = 0L,
                isConversationVisibleInForeground = false,
                isSenderBlocked = false,
                isConversationMuted = false,
                notificationsEnabled = true,
                alreadyNotifiedIds = emptySet()
            )
        )
        assertFalse(
            BackgroundNotificationPolicy.shouldNotifyForMessage(
                messageId = "msg_1",
                senderUid = "peer_1",
                myUid = "me_1",
                status = "READ",
                deleted = false,
                createdAtMillis = 2_000L,
                clearedAtMillis = 0L,
                isConversationVisibleInForeground = false,
                isSenderBlocked = false,
                isConversationMuted = false,
                notificationsEnabled = true,
                alreadyNotifiedIds = emptySet()
            )
        )
        assertFalse(
            BackgroundNotificationPolicy.shouldNotifyForMessage(
                messageId = "msg_1",
                senderUid = "peer_1",
                myUid = "me_1",
                status = "SENT",
                deleted = false,
                createdAtMillis = 2_000L,
                clearedAtMillis = 0L,
                isConversationVisibleInForeground = true,
                isSenderBlocked = false,
                isConversationMuted = false,
                notificationsEnabled = true,
                alreadyNotifiedIds = emptySet()
            )
        )
        assertFalse(
            BackgroundNotificationPolicy.shouldNotifyForMessage(
                messageId = "msg_1",
                senderUid = "peer_1",
                myUid = "me_1",
                status = "SENT",
                deleted = false,
                createdAtMillis = 2_000L,
                clearedAtMillis = 0L,
                isConversationVisibleInForeground = false,
                isSenderBlocked = false,
                isConversationMuted = false,
                notificationsEnabled = true,
                alreadyNotifiedIds = setOf("msg_1")
            )
        )
    }

    @Test
    fun notificationPolicy_respectsClearedCutoffBlockedMutedAndDisabled() {
        assertFalse(
            BackgroundNotificationPolicy.shouldNotifyForMessage(
                messageId = "msg_old",
                senderUid = "peer_1",
                myUid = "me_1",
                status = "SENT",
                deleted = false,
                createdAtMillis = 1_000L,
                clearedAtMillis = 1_000L,
                isConversationVisibleInForeground = false,
                isSenderBlocked = false,
                isConversationMuted = false,
                notificationsEnabled = true,
                alreadyNotifiedIds = emptySet()
            )
        )
        assertFalse(
            BackgroundNotificationPolicy.shouldNotifyForMessage(
                messageId = "msg_blocked",
                senderUid = "peer_1",
                myUid = "me_1",
                status = "SENT",
                deleted = false,
                createdAtMillis = 2_000L,
                clearedAtMillis = 0L,
                isConversationVisibleInForeground = false,
                isSenderBlocked = true,
                isConversationMuted = false,
                notificationsEnabled = true,
                alreadyNotifiedIds = emptySet()
            )
        )
        assertFalse(
            BackgroundNotificationPolicy.shouldNotifyForMessage(
                messageId = "msg_muted",
                senderUid = "peer_1",
                myUid = "me_1",
                status = "SENT",
                deleted = false,
                createdAtMillis = 2_000L,
                clearedAtMillis = 0L,
                isConversationVisibleInForeground = false,
                isSenderBlocked = false,
                isConversationMuted = true,
                notificationsEnabled = true,
                alreadyNotifiedIds = emptySet()
            )
        )
        assertFalse(
            BackgroundNotificationPolicy.shouldNotifyForMessage(
                messageId = "msg_disabled",
                senderUid = "peer_1",
                myUid = "me_1",
                status = "SENT",
                deleted = false,
                createdAtMillis = 2_000L,
                clearedAtMillis = 0L,
                isConversationVisibleInForeground = false,
                isSenderBlocked = false,
                isConversationMuted = false,
                notificationsEnabled = false,
                alreadyNotifiedIds = emptySet()
            )
        )
    }

    @Test
    fun notificationPolicy_formatsMessagePreviewsByKind() {
        assertEquals(
            "Photo: Look here",
            BackgroundNotificationPolicy.formatMessageNotificationPreview("IMAGE", "Look here", null)
        )
        assertEquals(
            "Encrypted photo",
            BackgroundNotificationPolicy.formatMessageNotificationPreview("IMAGE", "", null)
        )
        assertEquals(
            "File: report.pdf",
            BackgroundNotificationPolicy.formatMessageNotificationPreview("FILE", "", "report.pdf")
        )
        assertEquals(
            "Hello there",
            BackgroundNotificationPolicy.formatMessageNotificationPreview("TEXT", "Hello there", null)
        )
    }
}

