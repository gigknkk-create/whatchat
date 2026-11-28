package com.example

import com.example.crypto.CryptoPrimitives
import com.example.crypto.E2eeProtocolEngine
import com.example.crypto.InMemoryVaultStorage
import com.example.data.EncryptedMessage
import com.example.data.MessagePayload
import com.example.data.PublicKeyBundle
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class E2eeProtocolEngineTest {

    private fun bundleOf(engine: E2eeProtocolEngine, uid: String): Pair<PublicKeyBundle, Pair<String, String>> {
        val id = engine.getOrCreateLocalIdentity(uid)
        val firstOpk = id.oneTimePreKeys.entries.first()
        val bundle = PublicKeyBundle(
            userId = uid,
            deviceId = id.deviceId,
            identityPublicKey = id.identityPubKey,
            signedPreKeyPublic = id.signedPreKeyPub,
            signedPreKeySignature = id.signedPreKeySignature,
            signedPreKeyId = id.signedPreKeyId.toLong(),
            keyFingerprint = id.keyFingerprint,
            algorithm = CryptoPrimitives.PROTOCOL_ALGORITHM
        )
        return bundle to (firstOpk.key to firstOpk.value.first)
    }

    @Test
    fun x3dhAndDoubleRatchetRoundTripWithForwardSecrecy() {
        val aliceEngine = E2eeProtocolEngine(InMemoryVaultStorage())
        val bobEngine = E2eeProtocolEngine(InMemoryVaultStorage())
        val convId = "alice_bob"

        val (aliceBundle, aliceOpk) = bundleOf(aliceEngine, "alice")
        val (bobBundle, bobOpk) = bundleOf(bobEngine, "bob")

        assertTrue(aliceEngine.verifyPeerKeyBundle(bobBundle))
        assertTrue(bobEngine.verifyPeerKeyBundle(aliceBundle))

        // Alice -> Bob (X3DH + Ratchet msg #0)
        val secret1 = "Meet at Zurich station at 18:00"
        val env1 = aliceEngine.encryptOutgoingMessage(
            myUid = "alice",
            peerUid = "bob",
            conversationId = convId,
            payload = MessagePayload(text = secret1),
            peerBundle = bobBundle,
            peerOneTimePreKeyId = bobOpk.first,
            peerOneTimePreKeyPub = bobOpk.second
        )
        assertFalse(env1.ciphertextBase64.contains("Zurich"))
        assertNotEquals(secret1, env1.ciphertextBase64)

        val msg1 = EncryptedMessage(
            id = "m1",
            conversationId = convId,
            senderUid = "alice",
            recipientUid = "bob",
            participantUids = listOf("alice", "bob"),
            ciphertext = env1.ciphertextBase64,
            iv = env1.ivBase64,
            senderRatchetPubKey = env1.senderRatchetPubKey,
            senderIdentityPubKey = env1.senderIdentityPubKey,
            senderEphemeralPubKey = env1.senderEphemeralPubKey,
            usedOneTimePreKeyId = env1.usedOneTimePreKeyId,
            messageNumber = env1.messageNumber,
            chainIndex = env1.chainIndex
        )
        val decrypted1 = bobEngine.decryptMessage("bob", msg1)
        assertEquals(secret1, decrypted1.text)

        // Bob -> Alice (DH Ratchet Step advances keys for post-compromise security)
        val secret2 = "Confirmed, keys verified!"
        val env2 = bobEngine.encryptOutgoingMessage(
            myUid = "bob",
            peerUid = "alice",
            conversationId = convId,
            payload = MessagePayload(text = secret2),
            peerBundle = aliceBundle,
            peerOneTimePreKeyId = aliceOpk.first,
            peerOneTimePreKeyPub = aliceOpk.second
        )
        val msg2 = EncryptedMessage(
            id = "m2",
            conversationId = convId,
            senderUid = "bob",
            recipientUid = "alice",
            participantUids = listOf("alice", "bob"),
            ciphertext = env2.ciphertextBase64,
            iv = env2.ivBase64,
            senderRatchetPubKey = env2.senderRatchetPubKey,
            senderIdentityPubKey = env2.senderIdentityPubKey,
            senderEphemeralPubKey = env2.senderEphemeralPubKey,
            usedOneTimePreKeyId = env2.usedOneTimePreKeyId,
            messageNumber = env2.messageNumber,
            chainIndex = env2.chainIndex
        )
        val decrypted2 = aliceEngine.decryptMessage("alice", msg2)
        assertEquals(secret2, decrypted2.text)

        // Alice -> Bob second turn after DH Ratchet rotation
        val secret3 = "Post-compromise ratcheted reply"
        val env3 = aliceEngine.encryptOutgoingMessage(
            myUid = "alice",
            peerUid = "bob",
            conversationId = convId,
            payload = MessagePayload(text = secret3),
            peerBundle = bobBundle
        )
        assertNotEquals(env1.senderRatchetPubKey, env3.senderRatchetPubKey)
        val msg3 = EncryptedMessage(
            id = "m3",
            conversationId = convId,
            senderUid = "alice",
            recipientUid = "bob",
            participantUids = listOf("alice", "bob"),
            ciphertext = env3.ciphertextBase64,
            iv = env3.ivBase64,
            senderRatchetPubKey = env3.senderRatchetPubKey,
            senderIdentityPubKey = env3.senderIdentityPubKey,
            messageNumber = env3.messageNumber,
            chainIndex = env3.chainIndex
        )
        assertEquals(secret3, bobEngine.decryptMessage("bob", msg3).text)
    }

    @Test(expected = SecurityException::class)
    fun replayAttackIsRejected() {
        val aliceEngine = E2eeProtocolEngine(InMemoryVaultStorage())
        val bobEngine = E2eeProtocolEngine(InMemoryVaultStorage())
        val (bobBundle, bobOpk) = bundleOf(bobEngine, "bob")

        val env = aliceEngine.encryptOutgoingMessage(
            myUid = "alice",
            peerUid = "bob",
            conversationId = "c_replay",
            payload = MessagePayload(text = "Transfer $100"),
            peerBundle = bobBundle,
            peerOneTimePreKeyId = bobOpk.first,
            peerOneTimePreKeyPub = bobOpk.second
        )
        val original = EncryptedMessage(
            id = "m_orig",
            conversationId = "c_replay",
            senderUid = "alice",
            recipientUid = "bob",
            participantUids = listOf("alice", "bob"),
            ciphertext = env.ciphertextBase64,
            iv = env.ivBase64,
            senderRatchetPubKey = env.senderRatchetPubKey,
            senderIdentityPubKey = env.senderIdentityPubKey,
            senderEphemeralPubKey = env.senderEphemeralPubKey,
            usedOneTimePreKeyId = env.usedOneTimePreKeyId,
            messageNumber = env.messageNumber,
            chainIndex = env.chainIndex
        )
        assertEquals("Transfer $100", bobEngine.decryptMessage("bob", original).text)

        // Attacker replays exact encrypted envelope under a new message ID
        val replayed = original.copy(id = "m_replayed_attack")
        bobEngine.decryptMessage("bob", replayed)
    }

    @Test
    fun impersonationInvalidSignatureRejected() {
        val aliceEngine = E2eeProtocolEngine(InMemoryVaultStorage())
        val bobEngine = E2eeProtocolEngine(InMemoryVaultStorage())
        val eveEngine = E2eeProtocolEngine(InMemoryVaultStorage())
        val (bobBundle, _) = bundleOf(bobEngine, "bob")
        val (eveBundle, _) = bundleOf(eveEngine, "eve")

        // Eve substitutes her own Signed PreKey while keeping Bob's Identity Key
        val tamperedBundle = bobBundle.copy(signedPreKeyPublic = eveBundle.signedPreKeyPublic)
        assertFalse(aliceEngine.verifyPeerKeyBundle(tamperedBundle))
    }

    @Test
    fun encryptedMediaIntegrityAndSafetyNumberSymmetry() {
        val aliceEngine = E2eeProtocolEngine(InMemoryVaultStorage())
        val bobEngine = E2eeProtocolEngine(InMemoryVaultStorage())
        val (aliceBundle, _) = bundleOf(aliceEngine, "alice")
        val (bobBundle, _) = bundleOf(bobEngine, "bob")

        // Symmetric 60-digit Safety Number check
        val aliceView = aliceEngine.computeConversationSafetyNumber("alice", bobBundle.identityPublicKey)
        val bobView = bobEngine.computeConversationSafetyNumber("bob", aliceBundle.identityPublicKey)
        assertEquals(aliceView, bobView)
        assertEquals(60, aliceView.replace(" ", "").length)

        // Encrypted attachment round-trip + tamper rejection
        val rawFile = "Confidential PDF Bytes 0123456789".toByteArray(Charsets.UTF_8)
        val encrypted = aliceEngine.encryptMediaBytes(rawFile)
        val decrypted = bobEngine.decryptMediaBytes(
            encryptedPayloadBase64 = encrypted.encryptedPayloadBase64,
            ivBase64 = encrypted.ivBase64,
            fileKeyBase64 = encrypted.fileKeyBase64,
            expectedSha256 = encrypted.ciphertextSha256
        )
        assertArrayEquals(rawFile, decrypted)

        var tamperRejected = false
        try {
            bobEngine.decryptMediaBytes(
                encryptedPayloadBase64 = encrypted.encryptedPayloadBase64,
                ivBase64 = encrypted.ivBase64,
                fileKeyBase64 = encrypted.fileKeyBase64,
                expectedSha256 = "0".repeat(64)
            )
        } catch (_: SecurityException) {
            tamperRejected = true
        }
        assertTrue(tamperRejected)
    }

    @Test
    fun sessionPresenceCachedPreviewsAndCacheClearWorkCorrectly() {
        val aliceEngine = E2eeProtocolEngine(InMemoryVaultStorage())
        val bobEngine = E2eeProtocolEngine(InMemoryVaultStorage())
        val convId = "alice_bob_cache"
        val (bobBundle, bobOpk) = bundleOf(bobEngine, "bob")

        assertFalse(aliceEngine.hasSession("alice", convId))
        val env = aliceEngine.encryptOutgoingMessage(
            myUid = "alice",
            peerUid = "bob",
            conversationId = convId,
            payload = MessagePayload(text = "Fast message"),
            peerBundle = bobBundle,
            peerOneTimePreKeyId = bobOpk.first,
            peerOneTimePreKeyPub = bobOpk.second
        )
        assertTrue(aliceEngine.hasSession("alice", convId))

        aliceEngine.cacheOwnSentMessage("alice", convId, "m_cached", env.ciphertextBase64, MessagePayload(text = "Fast message"))
        aliceEngine.setLastCachedPreview("alice", convId, "Fast message")
        assertEquals("Fast message", aliceEngine.getLastCachedPreview("alice", convId))

        // Clear memory caches and confirm data reloads cleanly from underlying vault
        aliceEngine.clearMemoryCaches("alice")
        assertTrue(aliceEngine.hasSession("alice", convId))
        assertEquals("Fast message", aliceEngine.getLastCachedPreview("alice", convId))
    }
}
