package com.example.data

import com.example.crypto.VaultJsonArray
import com.example.crypto.VaultJsonObject
import com.example.crypto.VaultStorage
import com.google.firebase.Timestamp
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

/**
 * Hardware-encrypted local cache backed by AndroidKeystoreVault so cold launches,
 * chat lists, peer avatars, and message threads render instantaneously (0ms)
 * while Firestore syncs live updates in the background.
 */
class LocalAppCacheStore(
    private val vault: VaultStorage
) {
    private val memoryMessages = ConcurrentHashMap<String, List<DecryptedMessage>>()

    fun loadUserPrivate(uid: String): UserPrivate? {
        val obj = vault.readJson(uid, KEY_USER_PRIVATE) ?: return null
        val userId = obj.optString("userId")
        val username = obj.optString("username")
        if (userId.isBlank() || username.isBlank()) return null
        return UserPrivate(
            id = userId,
            userId = userId,
            username = username,
            email = obj.optString("email").takeIf { it.isNotBlank() },
            readReceiptsEnabled = obj.optBoolean("readReceiptsEnabled", true),
            typingIndicatorsEnabled = obj.optBoolean("typingIndicatorsEnabled", true),
            lastSeenVisible = obj.optBoolean("lastSeenVisible", true),
            notificationsEnabled = obj.optBoolean("notificationsEnabled", true),
            messagePreviewEnabled = obj.optBoolean("messagePreviewEnabled", false),
            callNotificationsEnabled = obj.optBoolean("callNotificationsEnabled", true),
            themeMode = obj.optString("themeMode", "SYSTEM").ifBlank { "SYSTEM" }
        )
    }

    fun saveUserPrivate(uid: String, data: UserPrivate) {
        val obj = VaultJsonObject().apply {
            put("userId", data.userId.ifBlank { uid })
            put("username", data.username)
            put("email", data.email ?: "")
            put("readReceiptsEnabled", data.readReceiptsEnabled)
            put("typingIndicatorsEnabled", data.typingIndicatorsEnabled)
            put("lastSeenVisible", data.lastSeenVisible)
            put("notificationsEnabled", data.notificationsEnabled)
            put("messagePreviewEnabled", data.messagePreviewEnabled)
            put("callNotificationsEnabled", data.callNotificationsEnabled)
            put("themeMode", data.themeMode)
        }
        vault.writeJson(uid, KEY_USER_PRIVATE, obj)
    }

    fun loadMyProfile(uid: String): PublicProfile? {
        val obj = vault.readJson(uid, KEY_MY_PROFILE) ?: return null
        return decodePublicProfile(obj)
    }

    fun saveMyProfile(uid: String, profile: PublicProfile) {
        vault.writeJson(uid, KEY_MY_PROFILE, encodePublicProfile(profile))
    }

    fun loadProfileCache(uid: String): Map<String, PublicProfile> {
        val root = vault.readJson(uid, KEY_PROFILES) ?: return emptyMap()
        val arr = root.optJSONArray("items") ?: return emptyMap()
        val result = HashMap<String, PublicProfile>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val p = decodePublicProfile(obj) ?: continue
            result[p.userId] = p
        }
        return result
    }

    fun saveProfileCache(uid: String, profiles: Map<String, PublicProfile>) {
        val arr = VaultJsonArray()
        profiles.values.take(120).forEach { arr.put(encodePublicProfile(it)) }
        vault.writeJson(uid, KEY_PROFILES, VaultJsonObject().put("items", arr))
    }

    fun loadContacts(uid: String): List<UserContact> {
        val root = vault.readJson(uid, KEY_CONTACTS) ?: return emptyList()
        val arr = root.optJSONArray("items") ?: return emptyList()
        val list = ArrayList<UserContact>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val contactUid = o.optString("contactUid")
            if (contactUid.isBlank()) continue
            list.add(
                UserContact(
                    id = contactUid,
                    contactUid = contactUid,
                    username = o.optString("username"),
                    displayName = o.optString("displayName")
                )
            )
        }
        return list
    }

    fun saveContacts(uid: String, contacts: List<UserContact>) {
        val arr = VaultJsonArray()
        contacts.forEach { c ->
            arr.put(
                VaultJsonObject()
                    .put("contactUid", c.contactUid)
                    .put("username", c.username)
                    .put("displayName", c.displayName)
            )
        }
        vault.writeJson(uid, KEY_CONTACTS, VaultJsonObject().put("items", arr))
    }

    fun loadConversations(uid: String): List<Conversation> {
        val root = vault.readJson(uid, KEY_CONVERSATIONS) ?: return emptyList()
        val arr = root.optJSONArray("items") ?: return emptyList()
        val list = ArrayList<Conversation>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            val participants = ArrayList<String>()
            val pArr = o.optJSONArray("participantUids")
            if (pArr != null) {
                for (j in 0 until pArr.length()) {
                    participants.add(pArr.getString(j))
                }
            }
            list.add(
                Conversation(
                    id = id,
                    participantUids = participants,
                    createdBy = o.optString("createdBy"),
                    lastMessageSenderUid = o.optString("lastMessageSenderUid").takeIf { it.isNotBlank() },
                    lastMessageKind = o.optString("lastMessageKind", "NONE").ifBlank { "NONE" },
                    lastMessageAt = timestampOrNull(o.optLong("lastMessageAtMs", 0L)),
                    createdAt = timestampOrNull(o.optLong("createdAtMs", 0L)),
                    updatedAt = timestampOrNull(o.optLong("updatedAtMs", 0L))
                )
            )
        }
        return list
    }

    fun saveConversations(uid: String, conversations: List<Conversation>) {
        val arr = VaultJsonArray()
        conversations.forEach { c ->
            val pArr = VaultJsonArray().apply { c.participantUids.forEach { put(it) } }
            arr.put(
                VaultJsonObject()
                    .put("id", c.id)
                    .put("participantUids", pArr)
                    .put("createdBy", c.createdBy)
                    .put("lastMessageSenderUid", c.lastMessageSenderUid ?: "")
                    .put("lastMessageKind", c.lastMessageKind)
                    .put("lastMessageAtMs", c.lastMessageAt?.toDate()?.time ?: 0L)
                    .put("createdAtMs", c.createdAt?.toDate()?.time ?: 0L)
                    .put("updatedAtMs", c.updatedAt?.toDate()?.time ?: 0L)
            )
        }
        vault.writeJson(uid, KEY_CONVERSATIONS, VaultJsonObject().put("items", arr))
    }

    fun loadChatPreferences(uid: String): Map<String, ChatPreference> {
        val root = vault.readJson(uid, KEY_CHAT_PREFS) ?: return emptyMap()
        val arr = root.optJSONArray("items") ?: return emptyMap()
        val result = HashMap<String, ChatPreference>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val cid = o.optString("conversationId").ifBlank { o.optString("id") }
            if (cid.isBlank()) continue
            result[cid] = ChatPreference(
                id = cid,
                conversationId = cid,
                pinned = o.optBoolean("pinned", false),
                archived = o.optBoolean("archived", false),
                muted = o.optBoolean("muted", false),
                hidden = o.optBoolean("hidden", false),
                unreadCount = o.optLong("unreadCount", 0L),
                clearedAtMillis = o.optLong("clearedAtMillis", 0L),
                disappearingSeconds = o.optLong("disappearingSeconds", 0L)
            )
        }
        return result
    }

    fun saveChatPreferences(uid: String, prefs: Map<String, ChatPreference>) {
        val arr = VaultJsonArray()
        prefs.values.forEach { p ->
            val cid = p.conversationId.ifBlank { p.id }
            if (cid.isNotBlank()) {
                arr.put(
                    VaultJsonObject()
                        .put("id", cid)
                        .put("conversationId", cid)
                        .put("pinned", p.pinned)
                        .put("archived", p.archived)
                        .put("muted", p.muted)
                        .put("hidden", p.hidden)
                        .put("unreadCount", p.unreadCount)
                        .put("clearedAtMillis", p.clearedAtMillis)
                        .put("disappearingSeconds", p.disappearingSeconds)
                )
            }
        }
        vault.writeJson(uid, KEY_CHAT_PREFS, VaultJsonObject().put("items", arr))
    }

    fun getMemoryMessages(uid: String, conversationId: String): List<DecryptedMessage>? =
        memoryMessages["$uid/$conversationId"]

    fun loadMessages(uid: String, conversationId: String): List<DecryptedMessage> {
        val memKey = "$uid/$conversationId"
        memoryMessages[memKey]?.let { return it }
        val root = vault.readJson(uid, messageKey(conversationId)) ?: return emptyList()
        val arr = root.optJSONArray("items") ?: return emptyList()
        val list = ArrayList<DecryptedMessage>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            val attObj = o.optJSONObject("attachment")
            val att = attObj?.let { a ->
                AttachmentMeta(
                    attachmentId = a.optString("attachmentId"),
                    fileName = a.optString("fileName"),
                    mimeType = a.optString("mimeType"),
                    sizeBytes = a.optLong("sizeBytes", 0L),
                    fileKeyBase64 = a.optString("fileKeyBase64"),
                    ivBase64 = a.optString("ivBase64"),
                    ciphertextSha256 = a.optString("ciphertextSha256")
                )
            }
            list.add(
                DecryptedMessage(
                    id = id,
                    conversationId = o.optString("conversationId", conversationId),
                    senderUid = o.optString("senderUid"),
                    recipientUid = o.optString("recipientUid"),
                    text = o.optString("text"),
                    messageKind = o.optString("messageKind", "TEXT"),
                    status = o.optString("status", "SENT"),
                    edited = o.optBoolean("edited", false),
                    deleted = o.optBoolean("deleted", false),
                    forwarded = o.optBoolean("forwarded", false),
                    replyToMessageId = o.optString("replyToMessageId").takeIf { it.isNotBlank() },
                    replyToPreview = o.optString("replyToPreview").takeIf { it.isNotBlank() },
                    attachment = att,
                    reaction = o.optString("reaction").takeIf { it.isNotBlank() },
                    messageNumber = o.optInt("messageNumber", 0),
                    chainIndex = o.optInt("chainIndex", 0),
                    decryptedSuccessfully = o.optBoolean("decryptedSuccessfully", true),
                    readAtMillis = o.optLong("readAtMillis", 0L).takeIf { it > 0L },
                    timestampMillis = o.optLong("timestampMillis", 0L),
                    isDisappearing = o.optBoolean("isDisappearing", false),
                    vanishSessionId = o.optLong("vanishSessionId", 0L)
                )
            )
        }
        memoryMessages[memKey] = list
        return list
    }

    fun saveMessages(uid: String, conversationId: String, messages: List<DecryptedMessage>) {
        val trimmed = messages.takeLast(MAX_CACHED_MESSAGES_PER_CHAT)
        memoryMessages["$uid/$conversationId"] = trimmed
        val arr = VaultJsonArray()
        trimmed.forEach { m ->
            val obj = VaultJsonObject()
                .put("id", m.id)
                .put("conversationId", m.conversationId)
                .put("senderUid", m.senderUid)
                .put("recipientUid", m.recipientUid)
                .put("text", m.text)
                .put("messageKind", m.messageKind)
                .put("status", m.status)
                .put("edited", m.edited)
                .put("deleted", m.deleted)
                .put("forwarded", m.forwarded)
                .put("replyToMessageId", m.replyToMessageId ?: "")
                .put("replyToPreview", m.replyToPreview ?: "")
                .put("reaction", m.reaction ?: "")
                .put("messageNumber", m.messageNumber)
                .put("chainIndex", m.chainIndex)
                .put("decryptedSuccessfully", m.decryptedSuccessfully)
                .put("readAtMillis", m.readAtMillis ?: 0L)
                .put("timestampMillis", m.timestampMillis)
                .put("isDisappearing", m.isDisappearing)
                .put("vanishSessionId", m.vanishSessionId)
            m.attachment?.let { a ->
                obj.put(
                    "attachment",
                    VaultJsonObject()
                        .put("attachmentId", a.attachmentId)
                        .put("fileName", a.fileName)
                        .put("mimeType", a.mimeType)
                        .put("sizeBytes", a.sizeBytes)
                        .put("fileKeyBase64", a.fileKeyBase64)
                        .put("ivBase64", a.ivBase64)
                        .put("ciphertextSha256", a.ciphertextSha256)
                )
            }
            arr.put(obj)
        }
        vault.writeJson(uid, messageKey(conversationId), VaultJsonObject().put("items", arr))
    }

    fun clearMemory(uid: String? = null) {
        if (uid == null) {
            memoryMessages.clear()
        } else {
            val prefix = "$uid/"
            memoryMessages.keys.removeIf { it.startsWith(prefix) }
        }
    }

    private fun encodePublicProfile(p: PublicProfile): VaultJsonObject = VaultJsonObject()
        .put("userId", p.userId)
        .put("username", p.username)
        .put("displayName", p.displayName)
        .put("statusMessage", p.statusMessage)
        .put("avatarBase64", p.avatarBase64 ?: "")
        .put("online", p.online)
        .put("lastSeenVisible", p.lastSeenVisible)
        .put("lastSeenMs", p.lastSeen?.toDate()?.time ?: 0L)

    private fun decodePublicProfile(o: VaultJsonObject): PublicProfile? {
        val userId = o.optString("userId")
        if (userId.isBlank()) return null
        return PublicProfile(
            id = userId,
            userId = userId,
            username = o.optString("username"),
            displayName = o.optString("displayName"),
            statusMessage = o.optString("statusMessage"),
            avatarBase64 = o.optString("avatarBase64").takeIf { it.isNotBlank() },
            online = o.optBoolean("online", false),
            lastSeenVisible = o.optBoolean("lastSeenVisible", true),
            lastSeen = timestampOrNull(o.optLong("lastSeenMs", 0L))
        )
    }

    private fun timestampOrNull(millis: Long): Timestamp? =
        if (millis > 0L) Timestamp(Date(millis)) else null

    private fun messageKey(conversationId: String): String =
        "ui_msgs_${conversationId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(64)}"

    companion object {
        private const val KEY_USER_PRIVATE = "ui_user_private"
        private const val KEY_MY_PROFILE = "ui_my_profile"
        private const val KEY_PROFILES = "ui_profiles"
        private const val KEY_CONTACTS = "ui_contacts"
        private const val KEY_CONVERSATIONS = "ui_conversations"
        private const val KEY_CHAT_PREFS = "ui_chat_prefs"
        private const val MAX_CACHED_MESSAGES_PER_CHAT = 120
    }
}
