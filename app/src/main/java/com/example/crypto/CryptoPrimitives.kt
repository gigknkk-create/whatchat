package com.example.crypto

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Established cryptographic primitives built exclusively on audited JCA algorithms:
 * - Key Exchange: ECDH over NIST P-256 (secp256r1)
 * - Authentication Signatures: ECDSA with SHA-256
 * - Key Derivation: HKDF-SHA256 (RFC 5869) & HMAC-SHA256 chain ratchet (Signal KDF_CK)
 * - Authenticated Encryption: AES-256-GCM with 96-bit SecureRandom IV and AAD binding
 */
object CryptoPrimitives {

    const val PROTOCOL_ALGORITHM = "X3DH-P256-DoubleRatchet-AES256GCM-v1"
    private const val EC_CURVE = "secp256r1"
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_BYTES = 12
    private val secureRandom = SecureRandom()

    fun generateEcKeyPair(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec(EC_CURVE), secureRandom)
        return kpg.generateKeyPair()
    }

    fun encodePublicKey(publicKey: PublicKey): String =
        encodeBase64(publicKey.encoded)

    fun encodePrivateKey(privateKey: PrivateKey): String =
        encodeBase64(privateKey.encoded)

    fun decodePublicKey(base64: String): PublicKey {
        val bytes = decodeBase64(base64)
        return KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))
    }

    fun decodePrivateKey(base64: String): PrivateKey {
        val bytes = decodeBase64(base64)
        return KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(bytes))
    }

    fun ecdh(privateKey: PrivateKey, publicKey: PublicKey): ByteArray {
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(privateKey)
        ka.doPhase(publicKey, true)
        return ka.generateSecret()
    }

    fun signEcdsa(privateKey: PrivateKey, data: ByteArray): ByteArray {
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(privateKey, secureRandom)
        sig.update(data)
        return sig.sign()
    }

    fun verifyEcdsa(publicKey: PublicKey, data: ByteArray, signatureBytes: ByteArray): Boolean {
        return try {
            val sig = Signature.getInstance("SHA256withECDSA")
            sig.initVerify(publicKey)
            sig.update(data)
            sig.verify(signatureBytes)
        } catch (_: Exception) {
            false
        }
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /**
     * RFC 5869 HKDF-SHA256 extract-and-expand returning [outputLength] bytes.
     */
    fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray = ByteArray(32),
        info: ByteArray,
        outputLength: Int
    ): ByteArray {
        val prk = hmacSha256(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = ByteArrayOutputStream()
        var previous = ByteArray(0)
        var counter = 1
        while (out.size() < outputLength) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            out.write(previous)
            counter++
        }
        return out.toByteArray().copyOf(outputLength)
    }

    /**
     * Signal Double Ratchet Root Key KDF:
     * KDF_RK(rk, dh_out) -> (newRootKey [32 bytes], newChainKey [32 bytes])
     */
    fun kdfRootKey(rootKey: ByteArray, dhOutput: ByteArray): Pair<ByteArray, ByteArray> {
        val derived = hkdfSha256(
            ikm = dhOutput,
            salt = rootKey,
            info = "SecureChat-DR-RootKey-v1".toByteArray(Charsets.UTF_8),
            outputLength = 64
        )
        return derived.copyOfRange(0, 32) to derived.copyOfRange(32, 64)
    }

    /**
     * Signal Double Ratchet Symmetric Chain Key KDF:
     * KDF_CK(ck) -> (nextChainKey [32 bytes], messageKey [32 bytes])
     */
    fun kdfChainKey(chainKey: ByteArray): Pair<ByteArray, ByteArray> {
        val messageKey = hmacSha256(chainKey, byteArrayOf(0x01))
        val nextChainKey = hmacSha256(chainKey, byteArrayOf(0x02))
        return nextChainKey to messageKey
    }

    fun randomBytes(length: Int): ByteArray = ByteArray(length).also { secureRandom.nextBytes(it) }

    /**
     * AES-256-GCM authenticated encryption with fresh 96-bit IV and optional AAD.
     */
    fun aesGcmEncrypt(
        key32: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray? = null
    ): Pair<ByteArray, ByteArray> {
        require(key32.size == 32) { "AES-256 key must be 32 bytes" }
        val iv = randomBytes(GCM_IV_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key32, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad != null) cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)
        return ciphertext to iv
    }

    /**
     * AES-256-GCM authenticated decryption; throws AEADBadTagException on tampering or wrong key/AAD.
     */
    fun aesGcmDecrypt(
        key32: ByteArray,
        ciphertext: ByteArray,
        iv: ByteArray,
        aad: ByteArray? = null
    ): ByteArray {
        require(key32.size == 32) { "AES-256 key must be 32 bytes" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key32, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad != null) cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    fun sha256Bytes(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)

    fun sha256Hex(data: ByteArray): String =
        sha256Bytes(data).joinToString("") { "%02x".format(it) }

    /**
     * Generates a Signal-style 60-digit numeric Safety Number from two identity public keys.
     * Both participants compute the exact same 60-digit fingerprint independent of ordering.
     */
    fun computeSafetyNumber(identityPubKeyA: String, identityPubKeyB: String): String {
        val sorted = listOf(identityPubKeyA, identityPubKeyB).sorted()
        val combined = (sorted[0] + "|" + sorted[1]).toByteArray(Charsets.UTF_8)
        var digest = sha256Bytes(combined)
        // Iterated hashing (512 rounds) for fingerprint stretching
        repeat(512) {
            digest = sha256Bytes(digest + combined)
        }
        val digits = StringBuilder()
        var i = 0
        while (digits.length < 60) {
            val b0 = digest[i % digest.size].toInt() and 0xFF
            val b1 = digest[(i + 1) % digest.size].toInt() and 0xFF
            val b2 = digest[(i + 2) % digest.size].toInt() and 0xFF
            val chunk = ((b0 shl 16) or (b1 shl 8) or b2) % 100000
            digits.append("%05d".format(chunk))
            i += 3
            if (i >= digest.size) {
                digest = sha256Bytes(digest)
                i = 0
            }
        }
        return digits.substring(0, 60).chunked(5).joinToString(" ")
    }

    /**
     * Computes a compact 20-digit fingerprint for a single device identity public key.
     */
    fun computeKeyFingerprint(identityPubKey: String): String {
        val digest = sha256Bytes(identityPubKey.toByteArray(Charsets.UTF_8))
        val digits = StringBuilder()
        for (idx in 0 until 12 step 3) {
            val v = ((digest[idx].toInt() and 0xFF) shl 16) or
                ((digest[idx + 1].toInt() and 0xFF) shl 8) or
                (digest[idx + 2].toInt() and 0xFF)
            digits.append("%05d".format(v % 100000))
        }
        return digits.toString().chunked(5).joinToString(" ")
    }

    fun encodeBase64(bytes: ByteArray): String = try {
        Base64.encodeToString(bytes, Base64.NO_WRAP)
    } catch (_: Throwable) {
        java.util.Base64.getEncoder().encodeToString(bytes)
    }

    fun decodeBase64(str: String): ByteArray = try {
        Base64.decode(str, Base64.NO_WRAP)
    } catch (_: Throwable) {
        java.util.Base64.getDecoder().decode(str)
    }
}
