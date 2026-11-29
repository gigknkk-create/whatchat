package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

// -----------------------------------------------------------------------------
// Firestore Document Models (100% 1:1 parity with firebase-blueprint.json & firestore.rules)
// No `is`-prefixed Boolean properties; all properties have defaults; @Keep + @IgnoreExtraProperties
// -----------------------------------------------------------------------------

@Keep
@IgnoreExtraProperties
data class UserPrivate(
    @DocumentId val id: String = "",
    val userId: String = "",
    val username: String = "",
    val email: String? = null,
    val readReceiptsEnabled: Boolean = true,
    val typingIndicatorsEnabled: Boolean = true,
    val lastSeenVisible: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val messagePreviewEnabled: Boolean = false,
    val callNotificationsEnabled: Boolean = true,
    val themeMode: String = "SYSTEM",
    val fcmToken: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class PublicProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val username: String = "",
    val displayName: String = "",
    val statusMessage: String = "Available on SecureChat",
    val avatarBase64: String? = null,
    val online: Boolean = false,
    val lastSeenVisible: Boolean = true,
    @ServerTimestamp val lastSeen: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

const val PRESENCE_FRESHNESS_WINDOW_MS = 75_000L

fun PublicProfile?.isEffectivelyOnline(nowMillis: Long = System.currentTimeMillis()): Boolean {
    if (this == null || !online) return false
    val lastSeenMs = lastSeen?.toDate()?.time ?: return false
    val ageMs = nowMillis - lastSeenMs
    return ageMs in -15_000L..PRESENCE_FRESHNESS_WINDOW_MS
}

@Keep
@IgnoreExtraProperties
data class UsernameClaim(
    @DocumentId val id: String = "",
    val userId: String = "",
    val username: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class PublicKeyBundle(
    @DocumentId val id: String = "",
    val userId: String = "",
    val deviceId: String = "",
    val identityPublicKey: String = "",
    val signedPreKeyPublic: String = "",
    val signedPreKeySignature: String = "",
    val signedPreKeyId: Long = 1L,
    val keyFingerprint: String = "",
    val algorithm: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class OneTimePreKey(
    @DocumentId val id: String = "",
    val userId: String = "",
    val prekeyId: String = "",
    val publicKey: String = "",
    val consumed: Boolean = false,
    val consumedBy: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class UserDevice(
    @DocumentId val id: String = "",
    val userId: String = "",
    val deviceName: String = "",
    val platform: String = "Android",
    val keyFingerprint: String = "",
    val active: Boolean = true,
    @ServerTimestamp val lastActiveAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class UserContact(
    @DocumentId val id: String = "",
    val contactUid: String = "",
    val username: String = "",
    val displayName: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class BlockedUser(
    @DocumentId val id: String = "",
    val blockedUid: String = "",
    val username: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ChatPreference(
    @DocumentId val id: String = "",
    val conversationId: String = "",
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val muted: Boolean = false,
    val hidden: Boolean = false,
    val unreadCount: Long = 0L,
    val clearedAtMillis: Long = 0L,
    val disappearingSeconds: Long = 0L,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class TrustedCaller(
    @DocumentId val id: String = "",
    val ownerUid: String = "",
    val allowedCallerUid: String = "",
    val enabled: Boolean = false,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class Conversation(
    @DocumentId val id: String = "",
    val participantUids: List<String> = emptyList(),
    val createdBy: String = "",
    val lastMessageSenderUid: String? = null,
    val lastMessageKind: String = "NONE",
    val disappearingSeconds: Long = 0L,
    @ServerTimestamp val lastMessageAt: Timestamp? = null,
    val typingUid: String? = null,
    @ServerTimestamp val typingUpdatedAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class EncryptedMessage(
    @DocumentId val id: String = "",
    val conversationId: String = "",
    val senderUid: String = "",
    val recipientUid: String = "",
    val participantUids: List<String> = emptyList(),
    val ciphertext: String = "",
    val iv: String = "",
    val senderRatchetPubKey: String = "",
    val senderIdentityPubKey: String = "",
    val senderEphemeralPubKey: String? = null,
    val usedOneTimePreKeyId: String? = null,
    val messageNumber: Int = 0,
    val chainIndex: Int = 0,
    val protocolVersion: Int = 1,
    val messageKind: String = "TEXT",
    val status: String = "SENT",
    val edited: Boolean = false,
    val deleted: Boolean = false,
    val reaction: String? = null,
    @ServerTimestamp val readAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class EncryptedAttachment(
    @DocumentId val id: String = "",
    val conversationId: String = "",
    val uploaderUid: String = "",
    val participantUids: List<String> = emptyList(),
    val encryptedPayloadBase64: String = "",
    val iv: String = "",
    val ciphertextSha256: String = "",
    val sizeBytes: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CallSession(
    @DocumentId val id: String = "",
    val conversationId: String = "",
    val callerUid: String = "",
    val calleeUid: String = "",
    val participantUids: List<String> = emptyList(),
    val callType: String = "AUDIO",
    val status: String = "RINGING",
    val offerSdp: String? = null,
    val answerSdp: String? = null,
    val callerKeyFingerprint: String = "",
    val durationSeconds: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class IceCandidateDoc(
    @DocumentId val id: String = "",
    val callId: String = "",
    val senderUid: String = "",
    val participantUids: List<String> = emptyList(),
    val sdpMid: String = "",
    val sdpMLineIndex: Int = 0,
    val candidate: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

// -----------------------------------------------------------------------------
// Client-Side Decrypted Domain Models (NEVER stored unencrypted on Firestore)
// -----------------------------------------------------------------------------

data class AttachmentMeta(
    val attachmentId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val fileKeyBase64: String,
    val ivBase64: String,
    val ciphertextSha256: String
)

data class MessagePayload(
    val text: String,
    val replyToMessageId: String? = null,
    val replyToPreview: String? = null,
    val forwarded: Boolean = false,
    val attachment: AttachmentMeta? = null,
    val isDisappearing: Boolean = false,
    val vanishSessionId: Long = 0L
)

data class DecryptedMessage(
    val id: String,
    val conversationId: String,
    val senderUid: String,
    val recipientUid: String,
    val text: String,
    val messageKind: String,
    val status: String,
    val edited: Boolean,
    val deleted: Boolean,
    val forwarded: Boolean,
    val replyToMessageId: String?,
    val replyToPreview: String?,
    val attachment: AttachmentMeta?,
    val reaction: String?,
    val messageNumber: Int,
    val chainIndex: Int,
    val decryptedSuccessfully: Boolean,
    val readAtMillis: Long? = null,
    val timestampMillis: Long,
    val isDisappearing: Boolean = false,
    val vanishSessionId: Long = 0L
)

data class ConversationListItem(
    val conversation: Conversation,
    val peerProfile: PublicProfile?,
    val preference: ChatPreference,
    val isSelfNotes: Boolean,
    val previewText: String,
    val isPeerTyping: Boolean,
    val lastTimestampMillis: Long
)

data class CallHistoryItem(
    val call: CallSession,
    val peerProfile: PublicProfile?,
    val isOutgoing: Boolean,
    val timestampMillis: Long
)

data class ActiveCallUiState(
    val call: CallSession,
    val peerProfile: PublicProfile?,
    val isOutgoing: Boolean,
    val isMuted: Boolean = false,
    val isSpeakerOn: Boolean = false,
    val isCameraEnabled: Boolean = true,
    val isFrontCamera: Boolean = true,
    val isPipMinimized: Boolean = false,
    val elapsedSeconds: Long = 0L
)

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}
