package com.example.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.example.crypto.VaultJsonObject as JSONObject
import java.io.File
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore encrypted vault for storing device private keys,
 * Double Ratchet session states, and locally decrypted message caches at rest.
 * Private keys NEVER leave the device and are NEVER uploaded to Firestore.
 */
interface VaultStorage {
    fun readJson(userId: String, name: String): JSONObject?
    fun writeJson(userId: String, name: String, json: JSONObject)
    fun clearUserVault(userId: String)
    fun flush() {}
}

class AndroidKeystoreVault(private val context: Context) : VaultStorage {

    private val lock = Any()
    private val cachedKeys = HashMap<String, SecretKey>()
    private val jsonStringCache = HashMap<String, String>()
    private val pendingWrites = LinkedHashMap<Pair<String, String>, String>()
    private val writerExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "SecureChatVaultWriter").apply { isDaemon = true }
    }
    private var scheduledFlush: ScheduledFuture<*>? = null

    private fun cacheKey(userId: String, name: String): String = "$userId/$name"

    private fun masterKeyAlias(userId: String): String =
        "securechat_master_${CryptoPrimitives.sha256Hex(userId.toByteArray()).take(16)}"

    private fun getOrCreateMasterKey(userId: String): SecretKey {
        cachedKeys[userId]?.let { return it }
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val alias = masterKeyAlias(userId)
        val existing = ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry
        val key = if (existing != null) {
            existing.secretKey
        } else {
            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGen.init(spec)
            keyGen.generateKey()
        }
        cachedKeys[userId] = key
        return key
    }

    private fun vaultFile(userId: String, name: String): File {
        val safeUser = CryptoPrimitives.sha256Hex(userId.toByteArray()).take(24)
        val safeName = name.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        val dir = File(context.filesDir, "e2ee_vault_$safeUser")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$safeName.enc")
    }

    override fun readJson(userId: String, name: String): JSONObject? = synchronized(lock) {
        val key = cacheKey(userId, name)
        jsonStringCache[key]?.let { cached ->
            return try {
                JSONObject(cached)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to parse cached vault entry $name", e)
                null
            }
        }
        val file = vaultFile(userId, name)
        if (!file.exists()) return null
        return try {
            val raw = file.readBytes()
            if (raw.size < 13) return null
            val iv = raw.copyOfRange(0, 12)
            val ciphertext = raw.copyOfRange(12, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(userId), GCMParameterSpec(128, iv))
            val plaintext = cipher.doFinal(ciphertext)
            val jsonText = String(plaintext, Charsets.UTF_8)
            jsonStringCache[key] = jsonText
            JSONObject(jsonText)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decrypt vault entry $name", e)
            null
        }
    }

    override fun writeJson(userId: String, name: String, json: JSONObject) {
        val raw = json.toString()
        synchronized(lock) {
            jsonStringCache[cacheKey(userId, name)] = raw
            pendingWrites[userId to name] = raw
            if (scheduledFlush == null || scheduledFlush?.isDone == true) {
                scheduledFlush = writerExecutor.schedule(
                    { flushPendingWrites() },
                    WRITE_DEBOUNCE_MS,
                    TimeUnit.MILLISECONDS
                )
            }
        }
    }

    override fun flush() {
        synchronized(lock) {
            scheduledFlush?.cancel(false)
            scheduledFlush = null
        }
        try {
            writerExecutor.submit { flushPendingWrites() }.get(3, TimeUnit.SECONDS)
        } catch (e: Exception) {
            Log.w(TAG, "Vault flush timed out or interrupted", e)
            flushPendingWrites()
        }
    }

    private fun flushPendingWrites() {
        val batch: List<Pair<Pair<String, String>, String>> = synchronized(lock) {
            scheduledFlush = null
            if (pendingWrites.isEmpty()) return
            pendingWrites.entries.map { it.key to it.value }.also { pendingWrites.clear() }
        }
        for ((target, raw) in batch) {
            val (userId, name) = target
            synchronized(lock) {
                try {
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey(userId))
                    val iv = cipher.iv
                    val ciphertext = cipher.doFinal(raw.toByteArray(Charsets.UTF_8))
                    val file = vaultFile(userId, name)
                    val tmpFile = File(file.parentFile, "${file.name}.tmp")
                    tmpFile.writeBytes(iv + ciphertext)
                    tmpFile.renameTo(file)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to encrypt vault entry $name", e)
                }
            }
        }
    }

    override fun clearUserVault(userId: String) {
        synchronized(lock) {
            val prefix = "$userId/"
            jsonStringCache.keys.removeAll { it.startsWith(prefix) }
            pendingWrites.keys.removeAll { it.first == userId }
            cachedKeys.remove(userId)
            val safeUser = CryptoPrimitives.sha256Hex(userId.toByteArray()).take(24)
            val dir = File(context.filesDir, "e2ee_vault_$safeUser")
            dir.deleteRecursively()
            try {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                val alias = masterKeyAlias(userId)
                if (ks.containsAlias(alias)) ks.deleteEntry(alias)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to remove keystore alias", e)
            }
        }
    }

    companion object {
        private const val TAG = "AndroidKeystoreVault"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val WRITE_DEBOUNCE_MS = 150L
    }
}

/**
 * In-memory vault used exclusively in local JVM unit tests (no AndroidKeyStore daemon).
 */
class InMemoryVaultStorage : VaultStorage {
    private val store = mutableMapOf<String, String>()

    override fun readJson(userId: String, name: String): JSONObject? =
        synchronized(store) { store["$userId/$name"]?.let { JSONObject(it) } }

    override fun writeJson(userId: String, name: String, json: JSONObject) {
        synchronized(store) { store["$userId/$name"] = json.toString() }
    }

    override fun clearUserVault(userId: String) {
        synchronized(store) {
            store.keys.removeAll { it.startsWith("$userId/") }
        }
    }
}
