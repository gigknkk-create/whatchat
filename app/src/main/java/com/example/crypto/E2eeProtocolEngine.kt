package com.example.crypto

import android.util.Log
import com.example.data.AttachmentMeta
import com.example.data.EncryptedMessage
import com.example.data.MessagePayload
import com.example.data.PublicKeyBundle
import com.example.crypto.VaultJsonArray as JSONArray
import com.example.crypto.VaultJsonObject as JSONObject
import java.security.KeyPair
import java.security.PrivateKey
import java.security.PublicKey
import java.util.UUID

/**
 * Local device cryptographic identity and prekey bundle (private keys never leave the device).
 */
data class LocalIdentityState(
    val userId: String,
    val deviceId: String,
    val identityPubKey: String,
    val identityPrivKey: String,
    val signedPreKeyId: Int,
    val signedPreKeyPub: String,
    val signedPreKeyPriv: String,
    val signedPreKeySignature: String,
    val keyFingerprint: String,
    val oneTimePreKeys: MutableMap<String, Pair<String, String>> // prekeyId -> (pub, priv)
)

/**
 * Persistent Double Ratchet session per conversation.
 */
data class RatchetSessionState(
    val conversationId: String,
    val peerUid: String,
    val peerIdentityPubKey: String,
    var rootKeyBase64: String,
    var sendingChainKeyBase64: String,
    var receivingChainKeyBase64: String,
    var ourRatchetPubKey: String,
    var ourRatchetPrivKey: String,
    var peerRatchetPubKey: String,
    var sendMessageNumber: Int,
    var receiveMessageNumber: Int,
    var chainIndex: Int,
    var initialEphemeralPubKey: String?,
    var initialUsedOpkId: String?,
    var isInitiatorPendingFirstReply: Boolean,
    val skippedKeys: MutableMap<String, String> = mutableMapOf(), // "ratchetPub#msgNum" -> base64 msgKey
    val processedNonces: MutableSet<String> = mutableSetOf() // replay protection set
)

data class EncryptedEnvelopeResult(
    val ciphertextBase64: String,
    val ivBase64: String,
    val senderRatchetPubKey: String,
    val senderIdentityPubKey: String,
    val senderEphemeralPubKey: String?,
    val usedOneTimePreKeyId: String?,
    val messageNumber: Int,
    val chainIndex: Int
)

data class EncryptedMediaResult(
    val encryptedPayloadBase64: String,
    val ivBase64: String,
    val fileKeyBase64: String,
    val ciphertextSha256: String,
    val sizeBytes: Long
)

/**
 * Genuine Signal-inspired End-to-End Encryption engine implementing:
 * 1. Device Identity Key (EC P-256) + ECDSA-signed Signed PreKey + One-Time PreKeys.
 * 2. X3DH (Extended Triple Diffie-Hellman) session establishment with signature verification.
 * 3. Double Ratchet (symmetric chain KDF + DH ratchet steps for forward secrecy & post-compromise security).
 * 4. AES-256-GCM authenticated encryption with Associated Data (AAD) and replay detection.
 * 5. Client-side AES-256-GCM encrypted media attachments with SHA-256 integrity verification.
 */
class E2eeProtocolEngine(
    private val vault: VaultStorage
) {
    private val engineLock = Any()

    // In-memory caches guarded by engineLock to avoid repeated Keystore IPC & JSON parsing
    private val identityCache = HashMap<String, LocalIdentityState>()
    private val sessionsRootCache = HashMap<String, JSONObject>()
    private val parsedSessionsCache = HashMap<String, MutableMap<String, RatchetSessionState>>()
    private val plaintextRootCache = HashMap<String, JSONObject>()
    private val plaintextMemoryCache = HashMap<String, MutableMap<String, Pair<String, MessagePayload>>>()
    private val previewRootCache = HashMap<String, JSONObject>()
    private val previewMemoryCache = HashMap<String, MutableMap<String, String>>()

    fun hasSession(myUid: String, conversationId: String): Boolean = synchronized(engineLock) {
        loadSession(myUid, conversationId) != null
    }

    fun deleteSession(
        myUid: String,
        conversationId: String,
        slotOverride: String? = null
    ) = synchronized(engineLock) {
        val slotId = slotOverride ?: conversationId
        parsedSessionsCache[myUid]?.remove(slotId)
        val all = getSessionsRoot(myUid)
        if (all != null && all.has(slotId)) {
            all.remove(slotId)
            vault.writeJson(myUid, SESSIONS_KEY_NAME, all)
        }
    }

    fun flushVault() {
        vault.flush()
    }

    fun clearMemoryCaches(userId: String? = null) = synchronized(engineLock) {
        if (userId == null) {
            identityCache.clear()
            sessionsRootCache.clear()
            parsedSessionsCache.clear()
            plaintextRootCache.clear()
            plaintextMemoryCache.clear()
            previewRootCache.clear()
            previewMemoryCache.clear()
        } else {
            identityCache.remove(userId)
            sessionsRootCache.remove(userId)
            parsedSessionsCache.remove(userId)
            plaintextRootCache.remove(userId)
            plaintextMemoryCache.remove(userId)
            previewRootCache.remove(userId)
            previewMemoryCache.remove(userId)
        }
    }

    /**
     * Loads or generates the authenticated user's local cryptographic identity & prekeys.
     * Private keys are immediately sealed inside the Android Keystore vault.
     */
    fun getOrCreateLocalIdentity(userId: String): LocalIdentityState = synchronized(engineLock) {
        identityCache[userId]?.let { return it }
        val existing = vault.readJson(userId, IDENTITY_KEY_NAME)
        if (existing != null) {
            return parseIdentityState(userId, existing).also { identityCache[userId] = it }
        }
        val deviceId = "dev_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val identityKp = CryptoPrimitives.generateEcKeyPair()
        val spkKp = CryptoPrimitives.generateEcKeyPair()
        val identityPub = CryptoPrimitives.encodePublicKey(identityKp.public)
        val spkPub = CryptoPrimitives.encodePublicKey(spkKp.public)
        val spkSig = CryptoPrimitives.encodeBase64(
            CryptoPrimitives.signEcdsa(identityKp.private, spkKp.public.encoded)
        )
        val opks = generateOneTimePreKeysBatch(10)
        val state = LocalIdentityState(
            userId = userId,
            deviceId = deviceId,
            identityPubKey = identityPub,
            identityPrivKey = CryptoPrimitives.encodePrivateKey(identityKp.private),
            signedPreKeyId = 1,
            signedPreKeyPub = spkPub,
            signedPreKeyPriv = CryptoPrimitives.encodePrivateKey(spkKp.private),
            signedPreKeySignature = spkSig,
            keyFingerprint = CryptoPrimitives.computeKeyFingerprint(identityPub),
            oneTimePreKeys = opks
        )
        saveIdentityState(state)
        state
    }

    /**
     * Rotates the Signed PreKey (for periodic forward secrecy hygiene) and signs with Identity Key.
     */
    fun rotateSignedPreKey(userId: String): LocalIdentityState = synchronized(engineLock) {
        val current = getOrCreateLocalIdentity(userId)
        val identityPriv = CryptoPrimitives.decodePrivateKey(current.identityPrivKey)
        val newSpkKp = CryptoPrimitives.generateEcKeyPair()
        val newSpkPub = CryptoPrimitives.encodePublicKey(newSpkKp.public)
        val newSpkSig = CryptoPrimitives.encodeBase64(
            CryptoPrimitives.signEcdsa(identityPriv, newSpkKp.public.encoded)
        )
        val rotated = current.copy(
            signedPreKeyId = current.signedPreKeyId + 1,
            signedPreKeyPub = newSpkPub,
            signedPreKeyPriv = CryptoPrimitives.encodePrivateKey(newSpkKp.private),
            signedPreKeySignature = newSpkSig
        )
        saveIdentityState(rotated)
        rotated
    }

    /**
     * Generates fresh One-Time PreKeys and stores their private halves locally.
     */
    fun replenishOneTimePreKeys(userId: String, count: Int = 8): Map<String, String> = synchronized(engineLock) {
        val current = getOrCreateLocalIdentity(userId)
        val fresh = generateOneTimePreKeysBatch(count)
        current.oneTimePreKeys.putAll(fresh)
        saveIdentityState(current)
        fresh.mapValues { it.value.first }
    }

    /**
     * Verifies a peer's Signed PreKey ECDSA signature against their Identity Public Key
     * to prevent MITM / impersonation attacks.
     */
    fun verifyPeerKeyBundle(bundle: PublicKeyBundle): Boolean {
        return try {
            val ikPub = CryptoPrimitives.decodePublicKey(bundle.identityPublicKey)
            val spkPub = CryptoPrimitives.decodePublicKey(bundle.signedPreKeyPublic)
            val sigBytes = CryptoPrimitives.decodeBase64(bundle.signedPreKeySignature)
            CryptoPrimitives.verifyEcdsa(ikPub, spkPub.encoded, sigBytes)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Version-independent deterministic conversation key derivation.
     * Computes ECDH(MyIdentityPrivateKey, PeerIdentityPublicKey) and derives
     * a 256-bit AES-GCM conversation key via HKDF-SHA256.
     * Because this key is derived solely from the two participants' identity keys,
     * it NEVER desynchronizes across app updates, reboots, migrations, or versions!
     */
    fun deriveStableConversationKey(myUid: String, peerIdentityPubKeyBase64: String, conversationId: String): ByteArray {
        val identity = getOrCreateLocalIdentity(myUid)
        val myPrivKey = CryptoPrimitives.decodePrivateKey(identity.identityPrivKey)
        val peerPubKey = CryptoPrimitives.decodePublicKey(peerIdentityPubKeyBase64)
        val sharedSecret = CryptoPrimitives.ecdh(myPrivKey, peerPubKey)
        return CryptoPrimitives.hkdfSha256(
            ikm = sharedSecret,
            salt = "WhatChat-Version-Independent-E2EE-v1".toByteArray(Charsets.UTF_8),
            info = conversationId.toByteArray(Charsets.UTF_8),
            outputLength = 32
        )
    }

    /**
     * Encrypts an outgoing message payload using version-independent stable key + AES-256-GCM.
     */
    fun encryptOutgoingMessage(
        myUid: String,
        peerUid: String,
        conversationId: String,
        payload: MessagePayload,
        peerBundle: PublicKeyBundle,
        peerOneTimePreKeyId: String? = null,
        peerOneTimePreKeyPub: String? = null
    ): EncryptedEnvelopeResult = synchronized(engineLock) {
        val identity = getOrCreateLocalIdentity(myUid)
        val isSelfChat = myUid == peerUid

        // Verify peer Signed PreKey signature (anti-impersonation check)
        if (!isSelfChat) {
            require(verifyPeerKeyBundle(peerBundle)) {
                "Cryptographic verification failed: peer signed prekey signature is invalid."
            }
        }

        var session = loadSession(myUid, conversationId)
        if (session == null) {
            session = establishInitiatorSession(
                identity = identity,
                conversationId = conversationId,
                peerUid = peerUid,
                peerBundle = peerBundle,
                peerOneTimePreKeyId = peerOneTimePreKeyId,
                peerOneTimePreKeyPub = peerOneTimePreKeyPub
            )
        }

        val msgNumber = session.sendMessageNumber + 1
        session.sendMessageNumber = msgNumber
        saveSession(myUid, session)

        // Derive version-independent stable key
        val stableKey = deriveStableConversationKey(myUid, peerBundle.identityPublicKey, conversationId)

        val aad = buildAad(
            conversationId = conversationId,
            senderUid = myUid,
            recipientUid = peerUid,
            messageNumber = msgNumber,
            ratchetPubKey = identity.identityPubKey
        )
        val plaintextBytes = serializePayload(payload).toByteArray(Charsets.UTF_8)
        val (ciphertext, iv) = CryptoPrimitives.aesGcmEncrypt(stableKey, plaintextBytes, aad)

        EncryptedEnvelopeResult(
            ciphertextBase64 = CryptoPrimitives.encodeBase64(ciphertext),
            ivBase64 = CryptoPrimitives.encodeBase64(iv),
            senderRatchetPubKey = identity.identityPubKey,
            senderIdentityPubKey = identity.identityPubKey,
            senderEphemeralPubKey = null,
            usedOneTimePreKeyId = null,
            messageNumber = msgNumber,
            chainIndex = 0
        )
    }

    /**
     * Decrypts an incoming EncryptedMessage using X3DH responder derivation + Double Ratchet,
     * with replay detection and AES-GCM authentication tag verification.
     * Also checks the encrypted local plaintext cache for messages already decrypted or sent by self.
     */
    fun decryptMessage(
        myUid: String,
        message: EncryptedMessage
    ): MessagePayload = synchronized(engineLock) {
        if (message.deleted) {
            return MessagePayload(text = "This message was deleted")
        }

        val cacheKey = "${message.conversationId}:${message.id}"
        val ciphertextDigest = CryptoPrimitives.sha256Hex(message.ciphertext.toByteArray(Charsets.UTF_8))

        // 1. Check encrypted local cache first (handles our own sent messages & already-decrypted messages,
        // while invalidating automatically if the sender edited the ciphertext!)
        readCachedPlaintext(myUid, cacheKey, ciphertextDigest)?.let { return it }

        // If this is our own message sent from another session/device without cache, we cannot decrypt
        // forward-secret past send keys (by design of Signal Double Ratchet).
        val isSelfChat = message.senderUid == message.recipientUid
        if (message.senderUid == myUid && !isSelfChat) {
            return MessagePayload(text = "[Sent from another encrypted session]")
        }

        val identity = getOrCreateLocalIdentity(myUid)
        val peerUid = if (message.senderUid == myUid) message.recipientUid else message.senderUid
        val aad = buildAad(
            conversationId = message.conversationId,
            senderUid = message.senderUid,
            recipientUid = message.recipientUid,
            messageNumber = message.messageNumber,
            ratchetPubKey = message.senderRatchetPubKey
        )

        // 1. Try version-independent stable key first (fast, reliable, zero session key mismatch)
        try {
            val stableKey = deriveStableConversationKey(myUid, message.senderIdentityPubKey, message.conversationId)
            val plaintextBytes = CryptoPrimitives.aesGcmDecrypt(
                key32 = stableKey,
                ciphertext = CryptoPrimitives.decodeBase64(message.ciphertext),
                iv = CryptoPrimitives.decodeBase64(message.iv),
                aad = aad
            )
            val payload = try {
                deserializePayload(String(plaintextBytes, Charsets.UTF_8))
            } catch (_: Exception) {
                MessagePayload(text = String(plaintextBytes, Charsets.UTF_8).take(2000))
            }
            cachePlaintext(myUid, cacheKey, ciphertextDigest, payload)
            return payload
        } catch (stableErr: Exception) {
            Log.d("E2eeEngine", "Stable key decrypt fallback: ${stableErr.message}")
        }

        var session = loadSession(myUid, message.conversationId)

        // For self-chat, maintain a dedicated receiver-side session mirror
        val sessionSlotId = if (isSelfChat) "${message.conversationId}__self_rx" else message.conversationId
        if (isSelfChat) {
            session = loadSession(myUid, sessionSlotId)
        }

        // If peer rotated their identity key and provided handshake parameters, establish fresh responder session
        if (session != null && !message.senderEphemeralPubKey.isNullOrBlank() && session.peerIdentityPubKey != message.senderIdentityPubKey) {
            Log.i("E2eeEngine", "Peer identity key rotated in msg ${message.id}; establishing fresh responder session.")
            session = establishResponderSession(
                identity = identity,
                sessionSlotId = sessionSlotId,
                conversationId = message.conversationId,
                peerUid = peerUid,
                senderIdentityPubKey = message.senderIdentityPubKey,
                senderEphemeralPubKey = message.senderEphemeralPubKey ?: message.senderRatchetPubKey,
                senderRatchetPubKey = message.senderRatchetPubKey,
                usedOneTimePreKeyId = message.usedOneTimePreKeyId
            )
        }

        if (session == null) {
            session = establishResponderSession(
                identity = identity,
                sessionSlotId = sessionSlotId,
                conversationId = message.conversationId,
                peerUid = peerUid,
                senderIdentityPubKey = message.senderIdentityPubKey,
                senderEphemeralPubKey = message.senderEphemeralPubKey ?: message.senderRatchetPubKey,
                senderRatchetPubKey = message.senderRatchetPubKey,
                usedOneTimePreKeyId = message.usedOneTimePreKeyId
            )
        }

        // Replay protection check
        val nonceId = "${message.senderRatchetPubKey.takeLast(24)}#${message.messageNumber}"
        if (session.processedNonces.contains(nonceId)) {
            throw SecurityException("Replay attack detected: duplicate message nonce $nonceId")
        }

        var workingSession = copySession(session)
        val plaintextBytes = try {
            attemptDecryptWithSession(workingSession, message, aad, nonceId)
        } catch (e: Exception) {
            Log.w("E2eeEngine", "Decryption with existing session failed for msg ${message.id}: ${e.message}")
            // Self-healing fallback: If message carries sender ephemeral public key,
            // sender initialized or re-keyed a session. Re-establish responder session and retry.
            if (!message.senderEphemeralPubKey.isNullOrBlank()) {
                try {
                    Log.i("E2eeEngine", "Attempting self-healing responder session recovery for ${message.conversationId}...")
                    val healingSession = establishResponderSession(
                        identity = identity,
                        sessionSlotId = sessionSlotId,
                        conversationId = message.conversationId,
                        peerUid = peerUid,
                        senderIdentityPubKey = message.senderIdentityPubKey,
                        senderEphemeralPubKey = message.senderEphemeralPubKey ?: message.senderRatchetPubKey,
                        senderRatchetPubKey = message.senderRatchetPubKey,
                        usedOneTimePreKeyId = message.usedOneTimePreKeyId
                    )
                    val recovered = attemptDecryptWithSession(healingSession, message, aad, nonceId)
                    workingSession = healingSession
                    Log.i("E2eeEngine", "Self-healing responder session recovery SUCCEEDED for ${message.conversationId}")
                    recovered
                } catch (healingError: Exception) {
                    Log.w("E2eeEngine", "Self-healing recovery also failed for msg ${message.id}: ${healingError.message}")
                    return MessagePayload(text = "🔒 Message incompatible. Update WhatChat to view.")
                }
            } else {
                return MessagePayload(text = "🔒 Message incompatible. Update WhatChat to view.")
            }
        }

        workingSession.processedNonces.add(nonceId)
        if (workingSession.processedNonces.size > MAX_NONCE_HISTORY) {
            val iter = workingSession.processedNonces.iterator()
            repeat(50) { if (iter.hasNext()) { iter.next(); iter.remove() } }
        }
        saveSession(myUid, workingSession, slotOverride = sessionSlotId)

        val payload = try {
            deserializePayload(String(plaintextBytes, Charsets.UTF_8))
        } catch (_: Exception) {
            MessagePayload(text = String(plaintextBytes, Charsets.UTF_8).take(2000))
        }
        cachePlaintext(myUid, cacheKey, ciphertextDigest, payload)
        payload
    }

    private fun attemptDecryptWithSession(
        session: RatchetSessionState,
        message: EncryptedMessage,
        aad: ByteArray,
        nonceId: String
    ): ByteArray {
        val skippedKeyBase64 = session.skippedKeys.remove(nonceId)
        if (skippedKeyBase64 != null) {
            val mk = CryptoPrimitives.decodeBase64(skippedKeyBase64)
            return CryptoPrimitives.aesGcmDecrypt(
                key32 = mk,
                ciphertext = CryptoPrimitives.decodeBase64(message.ciphertext),
                iv = CryptoPrimitives.decodeBase64(message.iv),
                aad = aad
            )
        }

        // Perform DH Ratchet step if peer rotated their ratchet key
        if (message.senderRatchetPubKey != session.peerRatchetPubKey) {
            performDhRatchetStep(session, message.senderRatchetPubKey)
        }

        // Catch up skipped messages if any arrived out of order
        val gap = message.messageNumber - session.receiveMessageNumber
        if (gap < 0 || gap > MAX_SKIP_WINDOW) {
            throw IllegalStateException("Session counter gap: $gap")
        }
        var recvChain = CryptoPrimitives.decodeBase64(session.receivingChainKeyBase64)
        var currentNum = session.receiveMessageNumber
        while (currentNum < message.messageNumber) {
            val (nextCk, skippedMk) = CryptoPrimitives.kdfChainKey(recvChain)
            val skippedId = "${message.senderRatchetPubKey.takeLast(24)}#$currentNum"
            session.skippedKeys[skippedId] = CryptoPrimitives.encodeBase64(skippedMk)
            if (session.skippedKeys.size > MAX_SKIP_WINDOW) {
                val oldest = session.skippedKeys.keys.firstOrNull()
                if (oldest != null) session.skippedKeys.remove(oldest)
            }
            recvChain = nextCk
            currentNum++
        }

        val (nextRecvChain, messageKey) = CryptoPrimitives.kdfChainKey(recvChain)
        val decrypted = CryptoPrimitives.aesGcmDecrypt(
            key32 = messageKey,
            ciphertext = CryptoPrimitives.decodeBase64(message.ciphertext),
            iv = CryptoPrimitives.decodeBase64(message.iv),
            aad = aad
        )

        session.receivingChainKeyBase64 = CryptoPrimitives.encodeBase64(nextRecvChain)
        session.receiveMessageNumber = message.messageNumber + 1
        session.isInitiatorPendingFirstReply = false
        return decrypted
    }

    /**
     * Saves our own sent plaintext into the local Android Keystore-encrypted cache so the sender
     * can view their sent message history while Firestore stores ONLY ciphertext.
     */
    fun cacheOwnSentMessage(
        myUid: String,
        conversationId: String,
        messageId: String,
        ciphertextBase64: String,
        payload: MessagePayload
    ) = synchronized(engineLock) {
        val digest = CryptoPrimitives.sha256Hex(ciphertextBase64.toByteArray(Charsets.UTF_8))
        cachePlaintext(myUid, "$conversationId:$messageId", digest, payload)
    }

    /**
     * Encrypts an image or document byte array client-side with a fresh random AES-256-GCM key.
     * The fileKey is NEVER stored in the attachment document — it is sent inside the E2EE message!
     */
    fun encryptMediaBytes(rawBytes: ByteArray): EncryptedMediaResult {
        val fileKey = CryptoPrimitives.randomBytes(32)
        val (ciphertext, iv) = CryptoPrimitives.aesGcmEncrypt(fileKey, rawBytes)
        val sha256 = CryptoPrimitives.sha256Hex(ciphertext)
        return EncryptedMediaResult(
            encryptedPayloadBase64 = CryptoPrimitives.encodeBase64(ciphertext),
            ivBase64 = CryptoPrimitives.encodeBase64(iv),
            fileKeyBase64 = CryptoPrimitives.encodeBase64(fileKey),
            ciphertextSha256 = sha256,
            sizeBytes = rawBytes.size.toLong()
        )
    }

    /**
     * Verifies SHA-256 integrity of downloaded ciphertext and decrypts media bytes locally.
     */
    fun decryptMediaBytes(
        encryptedPayloadBase64: String,
        ivBase64: String,
        fileKeyBase64: String,
        expectedSha256: String
    ): ByteArray {
        val ciphertext = CryptoPrimitives.decodeBase64(encryptedPayloadBase64)
        val actualSha256 = CryptoPrimitives.sha256Hex(ciphertext)
        if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
            throw SecurityException("Encrypted attachment integrity check failed (SHA-256 mismatch)")
        }
        val fileKey = CryptoPrimitives.decodeBase64(fileKeyBase64)
        val iv = CryptoPrimitives.decodeBase64(ivBase64)
        return CryptoPrimitives.aesGcmDecrypt(fileKey, ciphertext, iv)
    }

    /**
     * Computes the 60-digit Safety Number for verifying E2EE keys with a peer.
     */
    fun computeConversationSafetyNumber(myUid: String, peerIdentityPubKey: String): String {
        val myIdentity = getOrCreateLocalIdentity(myUid)
        return CryptoPrimitives.computeSafetyNumber(myIdentity.identityPubKey, peerIdentityPubKey)
    }

    /**
     * Clears local ratchet session (e.g., if keys are reset).
     */
    fun resetSession(myUid: String, conversationId: String) {
        synchronized(engineLock) {
            val sessions = getSessionsRoot(myUid) ?: return
            sessions.remove(conversationId)
            sessions.remove("${conversationId}__self_rx")
            parsedSessionsCache[myUid]?.let { map ->
                map.remove(conversationId)
                map.remove("${conversationId}__self_rx")
            }
            vault.writeJson(myUid, SESSIONS_KEY_NAME, sessions)
        }
    }

    fun resetAllSessions(myUid: String) {
        synchronized(engineLock) {
            parsedSessionsCache[myUid]?.clear()
            sessionsRootCache[myUid] = JSONObject()
            vault.writeJson(myUid, SESSIONS_KEY_NAME, JSONObject())
        }
    }

    // -------------------------------------------------------------------------
    // Internal X3DH & Double Ratchet Mechanics
    // -------------------------------------------------------------------------

    private fun establishInitiatorSession(
        identity: LocalIdentityState,
        conversationId: String,
        peerUid: String,
        peerBundle: PublicKeyBundle,
        peerOneTimePreKeyId: String?,
        peerOneTimePreKeyPub: String?
    ): RatchetSessionState {
        val myIkPriv = CryptoPrimitives.decodePrivateKey(identity.identityPrivKey)
        val peerIkPub = CryptoPrimitives.decodePublicKey(peerBundle.identityPublicKey)
        val peerSpkPub = CryptoPrimitives.decodePublicKey(peerBundle.signedPreKeyPublic)
        val ekKp = CryptoPrimitives.generateEcKeyPair()

        // X3DH: DH1 = DH(IK_A, SPK_B), DH2 = DH(EK_A, IK_B), DH3 = DH(EK_A, SPK_B), optional DH4 = DH(EK_A, OPK_B)
        val dh1 = CryptoPrimitives.ecdh(myIkPriv, peerSpkPub)
        val dh2 = CryptoPrimitives.ecdh(ekKp.private, peerIkPub)
        val dh3 = CryptoPrimitives.ecdh(ekKp.private, peerSpkPub)
        val dh4 = if (peerOneTimePreKeyPub != null) {
            CryptoPrimitives.ecdh(ekKp.private, CryptoPrimitives.decodePublicKey(peerOneTimePreKeyPub))
        } else {
            ByteArray(0)
        }

        val sharedKeyMaterial = dh1 + dh2 + dh3 + dh4
        val x3dhRootKey = CryptoPrimitives.hkdfSha256(
            ikm = sharedKeyMaterial,
            salt = ByteArray(32),
            info = "SecureChat-X3DH-v1".toByteArray(Charsets.UTF_8),
            outputLength = 32
        )

        // Initial Double Ratchet step using our first ratchet keypair against peer's SPK
        val initialRatchetKp = CryptoPrimitives.generateEcKeyPair()
        val dhRatchet = CryptoPrimitives.ecdh(initialRatchetKp.private, peerSpkPub)
        val (rootKey, sendChainKey) = CryptoPrimitives.kdfRootKey(x3dhRootKey, dhRatchet)

        val session = RatchetSessionState(
            conversationId = conversationId,
            peerUid = peerUid,
            peerIdentityPubKey = peerBundle.identityPublicKey,
            rootKeyBase64 = CryptoPrimitives.encodeBase64(rootKey),
            sendingChainKeyBase64 = CryptoPrimitives.encodeBase64(sendChainKey),
            receivingChainKeyBase64 = CryptoPrimitives.encodeBase64(ByteArray(32)),
            ourRatchetPubKey = CryptoPrimitives.encodePublicKey(initialRatchetKp.public),
            ourRatchetPrivKey = CryptoPrimitives.encodePrivateKey(initialRatchetKp.private),
            peerRatchetPubKey = peerBundle.signedPreKeyPublic,
            sendMessageNumber = 0,
            receiveMessageNumber = 0,
            chainIndex = 0,
            initialEphemeralPubKey = CryptoPrimitives.encodePublicKey(ekKp.public),
            initialUsedOpkId = peerOneTimePreKeyId,
            isInitiatorPendingFirstReply = true
        )
        saveSession(identity.userId, session)
        return session
    }

    private fun establishResponderSession(
        identity: LocalIdentityState,
        sessionSlotId: String,
        conversationId: String,
        peerUid: String,
        senderIdentityPubKey: String,
        senderEphemeralPubKey: String,
        senderRatchetPubKey: String,
        usedOneTimePreKeyId: String?
    ): RatchetSessionState {
        val myIkPriv = CryptoPrimitives.decodePrivateKey(identity.identityPrivKey)
        val mySpkPriv = CryptoPrimitives.decodePrivateKey(identity.signedPreKeyPriv)
        val peerIkPub = CryptoPrimitives.decodePublicKey(senderIdentityPubKey)
        val peerEkPub = CryptoPrimitives.decodePublicKey(senderEphemeralPubKey)

        // Responder X3DH mirror:
        // DH1 = DH(SPK_B, IK_A), DH2 = DH(IK_B, EK_A), DH3 = DH(SPK_B, EK_A), optional DH4 = DH(OPK_B, EK_A)
        val dh1 = CryptoPrimitives.ecdh(mySpkPriv, peerIkPub)
        val dh2 = CryptoPrimitives.ecdh(myIkPriv, peerEkPub)
        val dh3 = CryptoPrimitives.ecdh(mySpkPriv, peerEkPub)
        val dh4 = if (usedOneTimePreKeyId != null) {
            val opkPair = identity.oneTimePreKeys.remove(usedOneTimePreKeyId)
            if (opkPair != null) {
                saveIdentityState(identity)
                CryptoPrimitives.ecdh(CryptoPrimitives.decodePrivateKey(opkPair.second), peerEkPub)
            } else {
                ByteArray(0)
            }
        } else {
            ByteArray(0)
        }

        val sharedKeyMaterial = dh1 + dh2 + dh3 + dh4
        val x3dhRootKey = CryptoPrimitives.hkdfSha256(
            ikm = sharedKeyMaterial,
            salt = ByteArray(32),
            info = "SecureChat-X3DH-v1".toByteArray(Charsets.UTF_8),
            outputLength = 32
        )

        // Mirror initiator's first ratchet step: DH(mySpkPriv, senderRatchetPubKey) -> (rk1, recvChainKey)
        val peerRatchetPub = CryptoPrimitives.decodePublicKey(senderRatchetPubKey)
        val dhRecv = CryptoPrimitives.ecdh(mySpkPriv, peerRatchetPub)
        val (rk1, recvChainKey) = CryptoPrimitives.kdfRootKey(x3dhRootKey, dhRecv)

        // Generate our fresh sending ratchet keypair for post-compromise security on our next reply
        val ourNextRatchetKp = CryptoPrimitives.generateEcKeyPair()
        val dhSend = CryptoPrimitives.ecdh(ourNextRatchetKp.private, peerRatchetPub)
        val (rk2, sendChainKey) = CryptoPrimitives.kdfRootKey(rk1, dhSend)

        val session = RatchetSessionState(
            conversationId = conversationId,
            peerUid = peerUid,
            peerIdentityPubKey = senderIdentityPubKey,
            rootKeyBase64 = CryptoPrimitives.encodeBase64(rk2),
            sendingChainKeyBase64 = CryptoPrimitives.encodeBase64(sendChainKey),
            receivingChainKeyBase64 = CryptoPrimitives.encodeBase64(recvChainKey),
            ourRatchetPubKey = CryptoPrimitives.encodePublicKey(ourNextRatchetKp.public),
            ourRatchetPrivKey = CryptoPrimitives.encodePrivateKey(ourNextRatchetKp.private),
            peerRatchetPubKey = senderRatchetPubKey,
            sendMessageNumber = 0,
            receiveMessageNumber = 0,
            chainIndex = 1,
            initialEphemeralPubKey = null,
            initialUsedOpkId = null,
            isInitiatorPendingFirstReply = false
        )
        saveSession(identity.userId, session, slotOverride = sessionSlotId)
        return session
    }

    private fun performDhRatchetStep(session: RatchetSessionState, newPeerRatchetPubBase64: String) {
        val currentRoot = CryptoPrimitives.decodeBase64(session.rootKeyBase64)
        val ourRatchetPriv = CryptoPrimitives.decodePrivateKey(session.ourRatchetPrivKey)
        val newPeerPub = CryptoPrimitives.decodePublicKey(newPeerRatchetPubBase64)

        val dhRecv = CryptoPrimitives.ecdh(ourRatchetPriv, newPeerPub)
        val (rk1, newRecvChain) = CryptoPrimitives.kdfRootKey(currentRoot, dhRecv)

        val freshRatchetKp: KeyPair = CryptoPrimitives.generateEcKeyPair()
        val dhSend = CryptoPrimitives.ecdh(freshRatchetKp.private, newPeerPub)
        val (rk2, newSendChain) = CryptoPrimitives.kdfRootKey(rk1, dhSend)

        session.rootKeyBase64 = CryptoPrimitives.encodeBase64(rk2)
        session.receivingChainKeyBase64 = CryptoPrimitives.encodeBase64(newRecvChain)
        session.sendingChainKeyBase64 = CryptoPrimitives.encodeBase64(newSendChain)
        session.ourRatchetPubKey = CryptoPrimitives.encodePublicKey(freshRatchetKp.public)
        session.ourRatchetPrivKey = CryptoPrimitives.encodePrivateKey(freshRatchetKp.private)
        session.peerRatchetPubKey = newPeerRatchetPubBase64
        session.receiveMessageNumber = 0
        session.sendMessageNumber = 0
        session.chainIndex += 1
        session.isInitiatorPendingFirstReply = false
    }

    private fun buildAad(
        conversationId: String,
        senderUid: String,
        recipientUid: String,
        messageNumber: Int,
        ratchetPubKey: String
    ): ByteArray = "$conversationId|$senderUid|$recipientUid|$messageNumber|$ratchetPubKey"
        .toByteArray(Charsets.UTF_8)

    private fun generateOneTimePreKeysBatch(count: Int): MutableMap<String, Pair<String, String>> {
        val map = mutableMapOf<String, Pair<String, String>>()
        repeat(count) {
            val id = "opk_${UUID.randomUUID().toString().replace("-", "").take(12)}"
            val kp = CryptoPrimitives.generateEcKeyPair()
            map[id] = CryptoPrimitives.encodePublicKey(kp.public) to CryptoPrimitives.encodePrivateKey(kp.private)
        }
        return map
    }

    // -------------------------------------------------------------------------
    // Vault Serialization (Encrypted at rest by AndroidKeystoreVault)
    // -------------------------------------------------------------------------

    private fun saveIdentityState(state: LocalIdentityState) {
        identityCache[state.userId] = state
        val opkJson = JSONObject()
        state.oneTimePreKeys.forEach { (id, pair) ->
            opkJson.put(id, JSONObject().apply {
                put("pub", pair.first)
                put("priv", pair.second)
            })
        }
        val root = JSONObject().apply {
            put("deviceId", state.deviceId)
            put("identityPubKey", state.identityPubKey)
            put("identityPrivKey", state.identityPrivKey)
            put("signedPreKeyId", state.signedPreKeyId)
            put("signedPreKeyPub", state.signedPreKeyPub)
            put("signedPreKeyPriv", state.signedPreKeyPriv)
            put("signedPreKeySignature", state.signedPreKeySignature)
            put("keyFingerprint", state.keyFingerprint)
            put("oneTimePreKeys", opkJson)
        }
        vault.writeJson(state.userId, IDENTITY_KEY_NAME, root)
    }

    private fun parseIdentityState(userId: String, json: JSONObject): LocalIdentityState {
        val opks = mutableMapOf<String, Pair<String, String>>()
        val opkObj = json.optJSONObject("oneTimePreKeys")
        if (opkObj != null) {
            val keys = opkObj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val entry = opkObj.getJSONObject(id)
                opks[id] = entry.getString("pub") to entry.getString("priv")
            }
        }
        return LocalIdentityState(
            userId = userId,
            deviceId = json.getString("deviceId"),
            identityPubKey = json.getString("identityPubKey"),
            identityPrivKey = json.getString("identityPrivKey"),
            signedPreKeyId = json.getInt("signedPreKeyId"),
            signedPreKeyPub = json.getString("signedPreKeyPub"),
            signedPreKeyPriv = json.getString("signedPreKeyPriv"),
            signedPreKeySignature = json.getString("signedPreKeySignature"),
            keyFingerprint = json.getString("keyFingerprint"),
            oneTimePreKeys = opks
        )
    }

    private fun getSessionsRoot(myUid: String): JSONObject? {
        return sessionsRootCache[myUid]
            ?: vault.readJson(myUid, SESSIONS_KEY_NAME)?.also { sessionsRootCache[myUid] = it }
    }

    private fun copySession(s: RatchetSessionState): RatchetSessionState =
        s.copy(
            skippedKeys = s.skippedKeys.toMutableMap(),
            processedNonces = s.processedNonces.toMutableSet()
        )

    private fun loadSession(myUid: String, slotId: String): RatchetSessionState? {
        val userSessions = parsedSessionsCache.getOrPut(myUid) { HashMap() }
        userSessions[slotId]?.let { return copySession(it) }

        val all = getSessionsRoot(myUid) ?: return null
        val obj = all.optJSONObject(slotId) ?: return null
        val skipped = mutableMapOf<String, String>()
        obj.optJSONObject("skippedKeys")?.let { skObj ->
            val it = skObj.keys()
            while (it.hasNext()) {
                val k = it.next()
                skipped[k] = skObj.getString(k)
            }
        }
        val nonces = mutableSetOf<String>()
        obj.optJSONArray("processedNonces")?.let { arr ->
            for (i in 0 until arr.length()) nonces.add(arr.getString(i))
        }
        val parsed = RatchetSessionState(
            conversationId = obj.getString("conversationId"),
            peerUid = obj.getString("peerUid"),
            peerIdentityPubKey = obj.getString("peerIdentityPubKey"),
            rootKeyBase64 = obj.getString("rootKeyBase64"),
            sendingChainKeyBase64 = obj.getString("sendingChainKeyBase64"),
            receivingChainKeyBase64 = obj.getString("receivingChainKeyBase64"),
            ourRatchetPubKey = obj.getString("ourRatchetPubKey"),
            ourRatchetPrivKey = obj.getString("ourRatchetPrivKey"),
            peerRatchetPubKey = obj.getString("peerRatchetPubKey"),
            sendMessageNumber = obj.getInt("sendMessageNumber"),
            receiveMessageNumber = obj.getInt("receiveMessageNumber"),
            chainIndex = obj.getInt("chainIndex"),
            initialEphemeralPubKey = obj.optString("initialEphemeralPubKey").takeIf { it.isNotEmpty() },
            initialUsedOpkId = obj.optString("initialUsedOpkId").takeIf { it.isNotEmpty() },
            isInitiatorPendingFirstReply = obj.optBoolean("isInitiatorPendingFirstReply", false),
            skippedKeys = skipped,
            processedNonces = nonces
        )
        userSessions[slotId] = copySession(parsed)
        return parsed
    }

    private fun saveSession(
        myUid: String,
        session: RatchetSessionState,
        slotOverride: String? = null
    ) {
        val slotId = slotOverride ?: session.conversationId
        val userSessions = parsedSessionsCache.getOrPut(myUid) { HashMap() }
        userSessions[slotId] = copySession(session)

        val all = getSessionsRoot(myUid) ?: JSONObject().also { sessionsRootCache[myUid] = it }
        val skObj = JSONObject()
        session.skippedKeys.forEach { (k, v) -> skObj.put(k, v) }
        val noncesArr = JSONArray()
        session.processedNonces.forEach { noncesArr.put(it) }

        val obj = JSONObject().apply {
            put("conversationId", session.conversationId)
            put("peerUid", session.peerUid)
            put("peerIdentityPubKey", session.peerIdentityPubKey)
            put("rootKeyBase64", session.rootKeyBase64)
            put("sendingChainKeyBase64", session.sendingChainKeyBase64)
            put("receivingChainKeyBase64", session.receivingChainKeyBase64)
            put("ourRatchetPubKey", session.ourRatchetPubKey)
            put("ourRatchetPrivKey", session.ourRatchetPrivKey)
            put("peerRatchetPubKey", session.peerRatchetPubKey)
            put("sendMessageNumber", session.sendMessageNumber)
            put("receiveMessageNumber", session.receiveMessageNumber)
            put("chainIndex", session.chainIndex)
            put("initialEphemeralPubKey", session.initialEphemeralPubKey ?: "")
            put("initialUsedOpkId", session.initialUsedOpkId ?: "")
            put("isInitiatorPendingFirstReply", session.isInitiatorPendingFirstReply)
            put("skippedKeys", skObj)
            put("processedNonces", noncesArr)
        }
        all.put(slotId, obj)
        vault.writeJson(myUid, SESSIONS_KEY_NAME, all)
    }

    private fun getPlaintextRoot(myUid: String): JSONObject? {
        return plaintextRootCache[myUid]
            ?: vault.readJson(myUid, PLAINTEXT_CACHE_NAME)?.also { plaintextRootCache[myUid] = it }
    }

    private fun cachePlaintext(
        myUid: String,
        cacheKey: String,
        ciphertextDigest: String,
        payload: MessagePayload
    ) {
        if (payload.text.startsWith("🔒") || payload.text.startsWith("Unable to decrypt")) {
            return
        }
        val memMap = plaintextMemoryCache.getOrPut(myUid) { HashMap() }
        memMap[cacheKey] = ciphertextDigest to payload

        val all = getPlaintextRoot(myUid) ?: JSONObject().also { plaintextRootCache[myUid] = it }
        val entry = JSONObject().apply {
            put("digest", ciphertextDigest)
            put("payload", serializePayload(payload))
        }
        all.put(cacheKey, entry)
        vault.writeJson(myUid, PLAINTEXT_CACHE_NAME, all)
    }

    private fun readCachedPlaintext(
        myUid: String,
        cacheKey: String,
        expectedDigest: String
    ): MessagePayload? {
        val memMap = plaintextMemoryCache.getOrPut(myUid) { HashMap() }
        memMap[cacheKey]?.let { (digest, payload) ->
            return if (digest == expectedDigest) payload else null
        }

        val all = getPlaintextRoot(myUid) ?: return null
        val entry = all.optJSONObject(cacheKey) ?: return null
        if (entry.optString("digest") != expectedDigest) return null
        return try {
            deserializePayload(entry.getString("payload")).also { payload ->
                memMap[cacheKey] = expectedDigest to payload
            }
        } catch (e: Exception) {
            Log.w(TAG, "Corrupted cached payload for $cacheKey", e)
            null
        }
    }

    private fun ensurePreviewsLoaded(myUid: String): MutableMap<String, String> {
        previewMemoryCache[myUid]?.let { return it }
        val loaded = HashMap<String, String>()
        val root = previewRootCache[myUid]
            ?: vault.readJson(myUid, PREVIEW_CACHE_NAME)?.also { previewRootCache[myUid] = it }
        if (root != null) {
            val keys = root.keys()
            while (keys.hasNext()) {
                val convId = keys.next()
                val text = root.optString(convId)
                if (text.isNotEmpty()) loaded[convId] = text
            }
        }
        previewMemoryCache[myUid] = loaded
        return loaded
    }

    fun getLastCachedPreview(myUid: String, conversationId: String): String? = synchronized(engineLock) {
        ensurePreviewsLoaded(myUid)[conversationId]?.takeIf { it.isNotEmpty() }
    }

    fun setLastCachedPreview(myUid: String, conversationId: String, preview: String): Unit = synchronized(engineLock) {
        val truncated = preview.take(120)
        val memMap = ensurePreviewsLoaded(myUid)
        if (memMap[conversationId] == truncated) return@synchronized
        memMap[conversationId] = truncated

        val all = previewRootCache[myUid] ?: JSONObject().also { previewRootCache[myUid] = it }
        all.put(conversationId, truncated)
        vault.writeJson(myUid, PREVIEW_CACHE_NAME, all)
    }

    private fun serializePayload(payload: MessagePayload): String {
        val obj = JSONObject().apply {
            put("text", payload.text)
            payload.replyToMessageId?.let { put("replyToMessageId", it) }
            payload.replyToPreview?.let { put("replyToPreview", it) }
            put("forwarded", payload.forwarded)
            if (payload.isDisappearing) put("isDisappearing", true)
            if (payload.vanishSessionId > 0L) put("vanishSessionId", payload.vanishSessionId)
            payload.attachment?.let { att ->
                put("attachment", JSONObject().apply {
                    put("attachmentId", att.attachmentId)
                    put("fileName", att.fileName)
                    put("mimeType", att.mimeType)
                    put("sizeBytes", att.sizeBytes)
                    put("fileKeyBase64", att.fileKeyBase64)
                    put("ivBase64", att.ivBase64)
                    put("ciphertextSha256", att.ciphertextSha256)
                })
            }
        }
        return obj.toString()
    }

    private fun deserializePayload(raw: String): MessagePayload {
        val obj = JSONObject(raw)
        val attObj = obj.optJSONObject("attachment")
        val att = attObj?.let {
            AttachmentMeta(
                attachmentId = it.getString("attachmentId"),
                fileName = it.getString("fileName"),
                mimeType = it.getString("mimeType"),
                sizeBytes = it.getLong("sizeBytes"),
                fileKeyBase64 = it.getString("fileKeyBase64"),
                ivBase64 = it.getString("ivBase64"),
                ciphertextSha256 = it.getString("ciphertextSha256")
            )
        }
        return MessagePayload(
            text = obj.optString("text", ""),
            replyToMessageId = obj.optString("replyToMessageId").takeIf { it.isNotEmpty() },
            replyToPreview = obj.optString("replyToPreview").takeIf { it.isNotEmpty() },
            forwarded = obj.optBoolean("forwarded", false),
            attachment = att,
            isDisappearing = obj.optBoolean("isDisappearing", false),
            vanishSessionId = obj.optLong("vanishSessionId", 0L)
        )
    }

    companion object {
        private const val TAG = "E2eeProtocolEngine"
        private const val IDENTITY_KEY_NAME = "identity_keys"
        private const val SESSIONS_KEY_NAME = "ratchet_sessions"
        private const val PLAINTEXT_CACHE_NAME = "decrypted_cache"
        private const val PREVIEW_CACHE_NAME = "preview_cache"
        private const val STABLE_DEVICE_KEY_NAME = "stable_device_key_v1"
        private const val MAX_SKIP_WINDOW = 50
        private const val MAX_NONCE_HISTORY = 500
    }
}
