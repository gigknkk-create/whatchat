package com.example.data

import android.content.Context
import android.os.Build
import com.example.R
import com.example.crypto.CryptoPrimitives
import com.example.crypto.E2eeProtocolEngine
import com.example.crypto.LocalIdentityState
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Primary Firestore + E2EE data repository for SecureChat.
 * - Uses ONLY the provisioned named database ID (`R.string.firestore_database_id`).
 * - NEVER stores plaintext messages or private keys in Firestore.
 * - Enforces 100% Code-to-Rules parity and returns `Result<T>` on every mutation.
 */
class SecureChatRepository(
    private val db: FirebaseFirestore,
    val e2ee: E2eeProtocolEngine,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context, e2ee: E2eeProtocolEngine) : this(
        db = FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        ),
        e2ee = e2ee
    )

    private val knownConversations = ConcurrentHashMap.newKeySet<String>()
    private val peerBundleCache = ConcurrentHashMap<String, Pair<PublicKeyBundle, Long>>()

    fun clearSessionCaches(uid: String? = null) {
        if (uid == null) {
            knownConversations.clear()
        } else {
            knownConversations.removeIf { it.startsWith("$uid:") }
        }
        peerBundleCache.clear()
        e2ee.flushVault()
        e2ee.clearMemoryCaches(uid)
    }

    suspend fun refreshNetworkConnection() {
        runCatching { db.enableNetwork().await() }
    }

    // -------------------------------------------------------------------------
    // FCM Token Management (WhatsApp-style wakeup infrastructure)
    // -------------------------------------------------------------------------

    /**
     * Saves the device's FCM registration token to Firestore so Cloud Functions can
     * send high-priority data messages to wake this device even when the app is killed.
     * Uses merge=true so only the token field is updated (all other user fields preserved).
     * Firestore path: users/{uid}  field: fcmToken
     */
    suspend fun saveFcmToken(uid: String, token: String): Result<Unit> {
        val path = "users/$uid"
        return try {
            if (token.isBlank() || uid.isBlank()) return Result.success(Unit)
            db.collection("users").document(uid)
                .update(mapOf("fcmToken" to token, "updatedAt" to FieldValue.serverTimestamp()))
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Fallback: if the user doc doesn't exist yet (race on first login), ignore quietly
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    /**
     * Clears the FCM token from Firestore on logout so stale tokens don't trigger
     * notifications for the wrong (signed-out) user.
     */
    suspend fun clearFcmToken(uid: String): Result<Unit> {
        val path = "users/$uid"
        return try {
            if (uid.isBlank()) return Result.success(Unit)
            db.collection("users").document(uid)
                .update(mapOf("fcmToken" to FieldValue.delete(), "updatedAt" to FieldValue.serverTimestamp()))
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")

    // -------------------------------------------------------------------------
    // Profile, Username Claim, Device Registration & Public Key Publishing
    // -------------------------------------------------------------------------

    fun observeUserPrivate(uid: String): Flow<UserPrivate?> = flow {
        val path = "users/$uid"
        emitAll(
            db.collection("users").document(uid)
                .snapshots()
                .map { snap ->
                    if (snap.exists()) snap.toObject(UserPrivate::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    else null
                }
                .catch { error ->
                    logStreamErrorIfActive(uid, error, OperationType.GET, path)
                    throw error
                }
        )
    }

    fun observePublicProfile(uid: String): Flow<PublicProfile?> = flow {
        val path = "public_profiles/$uid"
        emitAll(
            db.collection("public_profiles").document(uid)
                .snapshots()
                .map { snap ->
                    if (snap.exists()) snap.toObject(PublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    else null
                }
                .catch { error ->
                    logStreamErrorIfActive(auth.currentUser?.uid ?: uid, error, OperationType.GET, path)
                    throw error
                }
        )
    }

    suspend fun getPublicProfile(uid: String): Result<PublicProfile?> {
        val path = "public_profiles/$uid"
        return try {
            requireUserId()
            val snap = db.collection("public_profiles").document(uid).get().await()
            val profile = if (snap.exists()) {
                snap.toObject(PublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            } else null
            Result.success(profile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    suspend fun completeProfileSetup(
        rawUsername: String,
        displayName: String,
        statusMessage: String,
        avatarBase64: String?
    ): Result<LocalIdentityState> {
        val path = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val email = auth.currentUser?.email
            val username = rawUsername.trim().lowercase().removePrefix("@")
            require(USERNAME_REGEX.matches(username)) {
                "Username must be 3–24 characters using lowercase letters, numbers, or underscores."
            }
            val cleanName = displayName.trim().take(60)
            require(cleanName.isNotEmpty()) { "Display name cannot be empty." }
            val cleanStatus = statusMessage.trim().take(160).ifEmpty { "End-to-end encrypted" }

            // Check username availability
            val existingClaim = db.collection("usernames").document(username).get().await()
            if (existingClaim.exists() && existingClaim.getString("userId") != uid) {
                return Result.failure(IllegalArgumentException("@$username is already taken. Choose another username."))
            }

            // Generate local cryptographic identity & prekeys inside Android Keystore
            val identity = e2ee.getOrCreateLocalIdentity(uid)

            val batch = db.batch()
            if (!existingClaim.exists()) {
                val claimMap = mapOf(
                    "userId" to uid,
                    "username" to username,
                    "createdAt" to FieldValue.serverTimestamp()
                )
                batch.set(db.collection("usernames").document(username), claimMap)
            }

            val privateMap = mapOf<String, Any?>(
                "userId" to uid,
                "username" to username,
                "email" to email,
                "readReceiptsEnabled" to true,
                "typingIndicatorsEnabled" to true,
                "lastSeenVisible" to true,
                "notificationsEnabled" to true,
                "messagePreviewEnabled" to false,
                "callNotificationsEnabled" to true,
                "themeMode" to "SYSTEM",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }
            batch.set(db.collection("users").document(uid), privateMap)

            val publicMap = mapOf<String, Any?>(
                "userId" to uid,
                "username" to username,
                "displayName" to cleanName,
                "statusMessage" to cleanStatus,
                "avatarBase64" to avatarBase64,
                "online" to true,
                "lastSeenVisible" to true,
                "lastSeen" to FieldValue.serverTimestamp(),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }
            batch.set(db.collection("public_profiles").document(uid), publicMap)

            val keyBundleMap = mapOf(
                "userId" to uid,
                "deviceId" to identity.deviceId,
                "identityPublicKey" to identity.identityPubKey,
                "signedPreKeyPublic" to identity.signedPreKeyPub,
                "signedPreKeySignature" to identity.signedPreKeySignature,
                "signedPreKeyId" to identity.signedPreKeyId,
                "keyFingerprint" to identity.keyFingerprint,
                "algorithm" to CryptoPrimitives.PROTOCOL_ALGORITHM,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            batch.set(db.collection("public_keys").document(uid), keyBundleMap)

            val deviceMap = mapOf(
                "userId" to uid,
                "deviceName" to "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(80).ifBlank { "Android Device" },
                "platform" to "Android ${Build.VERSION.RELEASE}",
                "keyFingerprint" to identity.keyFingerprint,
                "active" to true,
                "lastActiveAt" to FieldValue.serverTimestamp(),
                "createdAt" to FieldValue.serverTimestamp()
            )
            batch.set(
                db.collection("users").document(uid).collection("devices").document(identity.deviceId),
                deviceMap
            )

            // Publish One-Time PreKey public halves for X3DH
            identity.oneTimePreKeys.forEach { (opkId, pair) ->
                val opkMap = mapOf(
                    "userId" to uid,
                    "prekeyId" to opkId,
                    "publicKey" to pair.first,
                    "consumed" to false,
                    "createdAt" to FieldValue.serverTimestamp()
                )
                batch.set(
                    db.collection("public_keys").document(uid).collection("one_time_prekeys").document(opkId),
                    opkMap
                )
            }

            batch.commit().await()
            // Ensure personal Encrypted Saved Notes conversation exists
            ensureConversationExists(uid, uid)
            Result.success(identity)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun ensureLocalKeysPublished(): Result<LocalIdentityState> {
        val path = "public_keys/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val identity = e2ee.getOrCreateLocalIdentity(uid)
            val keyDoc = db.collection("public_keys").document(uid).get().await()
            if (!keyDoc.exists()) {
                val keyBundleMap = mapOf(
                    "userId" to uid,
                    "deviceId" to identity.deviceId,
                    "identityPublicKey" to identity.identityPubKey,
                    "signedPreKeyPublic" to identity.signedPreKeyPub,
                    "signedPreKeySignature" to identity.signedPreKeySignature,
                    "signedPreKeyId" to identity.signedPreKeyId,
                    "keyFingerprint" to identity.keyFingerprint,
                    "algorithm" to CryptoPrimitives.PROTOCOL_ALGORITHM,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                db.collection("public_keys").document(uid).set(keyBundleMap).await()
                peerBundleCache.remove(uid)
            } else if (keyDoc.getString("identityPublicKey") != identity.identityPubKey ||
                keyDoc.getString("signedPreKeyPublic") != identity.signedPreKeyPub) {
                db.collection("public_keys").document(uid).update(
                    mapOf(
                        "deviceId" to identity.deviceId,
                        "identityPublicKey" to identity.identityPubKey,
                        "signedPreKeyPublic" to identity.signedPreKeyPub,
                        "signedPreKeySignature" to identity.signedPreKeySignature,
                        "signedPreKeyId" to identity.signedPreKeyId,
                        "keyFingerprint" to identity.keyFingerprint,
                        "algorithm" to CryptoPrimitives.PROTOCOL_ALGORITHM,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                peerBundleCache.remove(uid)
            }
            Result.success(identity)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun rotateSignedPreKeyAndPublish(): Result<LocalIdentityState> {
        val path = "public_keys/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val rotated = e2ee.rotateSignedPreKey(uid)
            db.collection("public_keys").document(uid).update(
                mapOf(
                    "signedPreKeyPublic" to rotated.signedPreKeyPub,
                    "signedPreKeySignature" to rotated.signedPreKeySignature,
                    "signedPreKeyId" to rotated.signedPreKeyId,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(rotated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun replenishPreKeysAndPublish(): Result<Int> {
        val path = "public_keys/${auth.currentUser?.uid ?: "unauthenticated"}/one_time_prekeys"
        return try {
            val uid = requireUserId()
            val fresh = e2ee.replenishOneTimePreKeys(uid, count = 8)
            val batch = db.batch()
            fresh.forEach { (opkId, pubKey) ->
                batch.set(
                    db.collection("public_keys").document(uid).collection("one_time_prekeys").document(opkId),
                    mapOf(
                        "userId" to uid,
                        "prekeyId" to opkId,
                        "publicKey" to pubKey,
                        "consumed" to false,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            batch.commit().await()
            Result.success(fresh.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updatePresence(online: Boolean): Result<Unit> {
        val uid = auth.currentUser?.uid ?: return Result.success(Unit)
        val path = "public_profiles/$uid"
        return try {
            db.collection("public_profiles").document(uid)
                .update(
                    mapOf(
                        "online" to online,
                        "lastSeen" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                Result.success(Unit)
            } else {
                handleFirestoreError(e, OperationType.UPDATE, path)
                Result.failure(e)
            }
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateProfile(
        displayName: String,
        statusMessage: String,
        avatarBase64: String? = null
    ): Result<Unit> {
        val path = "public_profiles/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val cleanName = displayName.trim().take(60)
            require(cleanName.isNotEmpty()) { "Display name cannot be empty." }
            val cleanStatus = statusMessage.trim().take(160)
            val updates = mutableMapOf<String, Any>(
                "displayName" to cleanName,
                "statusMessage" to cleanStatus,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (avatarBase64 != null) {
                updates["avatarBase64"] = avatarBase64
            }
            db.collection("public_profiles").document(uid).update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun updatePrivacyAndNotificationSettings(
        readReceiptsEnabled: Boolean? = null,
        typingIndicatorsEnabled: Boolean? = null,
        lastSeenVisible: Boolean? = null,
        notificationsEnabled: Boolean? = null,
        messagePreviewEnabled: Boolean? = null,
        callNotificationsEnabled: Boolean? = null,
        themeMode: String? = null
    ): Result<Unit> {
        val path = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val updates = mutableMapOf<String, Any>("updatedAt" to FieldValue.serverTimestamp())
            readReceiptsEnabled?.let { updates["readReceiptsEnabled"] = it }
            typingIndicatorsEnabled?.let { updates["typingIndicatorsEnabled"] = it }
            lastSeenVisible?.let { updates["lastSeenVisible"] = it }
            notificationsEnabled?.let { updates["notificationsEnabled"] = it }
            messagePreviewEnabled?.let { updates["messagePreviewEnabled"] = it }
            callNotificationsEnabled?.let { updates["callNotificationsEnabled"] = it }
            themeMode?.let {
                require(it in listOf("SYSTEM", "LIGHT", "DARK")) { "Invalid theme mode" }
                updates["themeMode"] = it
            }
            db.collection("users").document(uid).update(updates).await()
            if (lastSeenVisible != null) {
                db.collection("public_profiles").document(uid).update(
                    mapOf(
                        "lastSeenVisible" to lastSeenVisible,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    // -------------------------------------------------------------------------
    // User Search by Exact @username, Contacts, Devices, Blocked, Reports
    // -------------------------------------------------------------------------

    suspend fun findUserByUsername(rawUsername: String): Result<PublicProfile?> {
        val normalized = rawUsername.trim().lowercase().removePrefix("@")
        if (!USERNAME_REGEX.matches(normalized)) {
            return Result.failure(IllegalArgumentException("Enter a valid username (3–24 chars: a-z, 0-9, _)."))
        }
        val path = "usernames/$normalized"
        return try {
            requireUserId()
            val claimSnap = db.collection("usernames").document(normalized).get().await()
            if (!claimSnap.exists()) return Result.success(null)
            val targetUid = claimSnap.getString("userId") ?: return Result.success(null)
            val profileSnap = db.collection("public_profiles").document(targetUid).get().await()
            val profile = if (profileSnap.exists()) {
                profileSnap.toObject(PublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            } else null
            Result.success(profile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    fun observeContacts(uid: String): Flow<List<UserContact>> = flow {
        val path = "users/$uid/contacts"
        emitAll(
            db.collection("users").document(uid).collection("contacts")
                .snapshots()
                .map { snap -> snap.toObjects(UserContact::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .catch { error ->
                    logStreamErrorIfActive(uid, error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    suspend fun addContact(profile: PublicProfile): Result<Unit> {
        val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("Not signed in"))
        val path = "users/$uid/contacts/${profile.userId}"
        return try {
            requireUserId()
            val payload = mapOf(
                "contactUid" to profile.userId,
                "username" to profile.username,
                "displayName" to profile.displayName.take(60),
                "createdAt" to FieldValue.serverTimestamp()
            )
            db.collection("users").document(uid)
                .collection("contacts").document(profile.userId)
                .set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    fun observeDevices(uid: String): Flow<List<UserDevice>> = flow {
        val path = "users/$uid/devices"
        emitAll(
            db.collection("users").document(uid).collection("devices")
                .snapshots()
                .map { snap -> snap.toObjects(UserDevice::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .catch { error ->
                    logStreamErrorIfActive(uid, error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    fun observeBlockedUsers(uid: String): Flow<List<BlockedUser>> = flow {
        val path = "users/$uid/blocked"
        emitAll(
            db.collection("users").document(uid).collection("blocked")
                .snapshots()
                .map { snap -> snap.toObjects(BlockedUser::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .catch { error ->
                    logStreamErrorIfActive(uid, error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    suspend fun blockUser(blockedUid: String, username: String): Result<Unit> {
        val path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/blocked/$blockedUid"
        return try {
            val uid = requireUserId()
            val payload = mapOf(
                "blockedUid" to blockedUid,
                "username" to username.lowercase(),
                "createdAt" to FieldValue.serverTimestamp()
            )
            db.collection("users").document(uid)
                .collection("blocked").document(blockedUid)
                .set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun unblockUser(blockedUid: String): Result<Unit> {
        val path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/blocked/$blockedUid"
        return try {
            val uid = requireUserId()
            db.collection("users").document(uid)
                .collection("blocked").document(blockedUid)
                .delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun reportUser(reportedUid: String, reason: String, conversationId: String?): Result<Unit> {
        val reportId = "rep_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val path = "reports/$reportId"
        return try {
            val uid = requireUserId()
            val cleanReason = reason.trim().take(500)
            require(cleanReason.length >= 3) { "Please provide at least 3 characters describing the issue." }
            val payload = mapOf<String, Any?>(
                "reporterUid" to uid,
                "reportedUid" to reportedUid,
                "reason" to cleanReason,
                "conversationId" to conversationId,
                "createdAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }
            db.collection("reports").document(reportId).set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    // -------------------------------------------------------------------------
    // Trusted Instant Voice Callers
    // -------------------------------------------------------------------------

    fun observeTrustedCallers(uid: String): Flow<Map<String, TrustedCaller>> = flow {
        val path = "users/$uid/trusted_callers"
        emitAll(
            db.collection("users").document(uid).collection("trusted_callers")
                .snapshots()
                .map { snap ->
                    snap.toObjects(TrustedCaller::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .associateBy { it.allowedCallerUid.ifBlank { it.id } }
                }
                .catch { error ->
                    logStreamErrorIfActive(uid, error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    fun observeMyInstantAccessFromPeer(ownerUid: String, myUid: String): Flow<Boolean> = flow {
        if (ownerUid.isBlank() || ownerUid == myUid) {
            emit(false)
            return@flow
        }
        val path = "users/$ownerUid/trusted_callers/$myUid"
        emitAll(
            db.collection("users").document(ownerUid)
                .collection("trusted_callers").document(myUid)
                .snapshots()
                .map { snap ->
                    snap.exists() && snap.getBoolean("enabled") == true
                }
                .catch { error ->
                    logStreamErrorIfActive(myUid, error, OperationType.GET, path)
                    emit(false)
                }
        )
    }

    suspend fun setTrustedCallerAccess(callerUid: String, enabled: Boolean): Result<Unit> {
        val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("Not signed in"))
        if (callerUid.isBlank() || callerUid == uid) {
            return Result.failure(IllegalArgumentException("Invalid contact for instant voice access."))
        }
        val path = "users/$uid/trusted_callers/$callerUid"
        return try {
            requireUserId()
            val docRef = db.collection("users").document(uid)
                .collection("trusted_callers").document(callerUid)
            val existing = docRef.get().await()
            if (!existing.exists()) {
                docRef.set(
                    mapOf(
                        "ownerUid" to uid,
                        "allowedCallerUid" to callerUid,
                        "enabled" to enabled,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                docRef.update(
                    mapOf(
                        "enabled" to enabled,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    // -------------------------------------------------------------------------
    // Conversations & Per-User Chat Preferences (Pin, Archive, Mute, Clear, Delete)
    // -------------------------------------------------------------------------

    fun conversationIdFor(uidA: String, uidB: String): String {
        return if (uidA == uidB) "self_$uidA"
        else listOf(uidA, uidB).sorted().joinToString("_")
    }

    suspend fun ensureConversationExists(
        myUid: String,
        peerUid: String,
        skipIfKnown: Boolean = false
    ): Result<String> {
        val convId = conversationIdFor(myUid, peerUid)
        if (skipIfKnown && knownConversations.contains("$myUid:$convId")) {
            return Result.success(convId)
        }
        val path = "conversations/$convId"
        return try {
            requireUserId()
            val docRef = db.collection("conversations").document(convId)
            val snap = docRef.get().await()
            if (!snap.exists()) {
                val participants = if (myUid == peerUid) listOf(myUid) else listOf(myUid, peerUid).sorted()
                val payload = mapOf(
                    "participantUids" to participants,
                    "createdBy" to myUid,
                    "lastMessageKind" to "NONE",
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(payload).await()
            }
            // Unhide conversation if previously hidden
            upsertChatPreference(convId, hidden = false)
            knownConversations.add("$myUid:$convId")
            Result.success(convId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    private suspend fun awaitQuery(query: Query, preferServer: Boolean): QuerySnapshot {
        if (!preferServer) return query.get(Source.DEFAULT).await()
        return try {
            query.get(Source.SERVER).await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            query.get(Source.DEFAULT).await()
        }
    }

    suspend fun getConversationsOnce(
        uid: String,
        preferServer: Boolean = true
    ): Result<List<Conversation>> = withContext(Dispatchers.IO) {
        val path = "conversations"
        try {
            requireUserId()
            val query = db.collection("conversations")
                .whereArrayContains("participantUids", uid)
            val snap = awaitQuery(query, preferServer)
            val list = snap.toObjects(
                Conversation::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ).also { convs ->
                convs.forEach { conv -> knownConversations.add("$uid:${conv.id}") }
            }
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    fun observeConversations(uid: String): Flow<List<Conversation>> = flow {
        val path = "conversations"
        emitAll(
            db.collection("conversations")
                .whereArrayContains("participantUids", uid)
                .snapshots()
                .map { snap ->
                    snap.toObjects(Conversation::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .also { list ->
                            list.forEach { conv -> knownConversations.add("$uid:${conv.id}") }
                        }
                }
                .catch { error ->
                    logStreamErrorIfActive(uid, error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    fun observeChatPreferences(uid: String): Flow<Map<String, ChatPreference>> = flow {
        val path = "users/$uid/chat_prefs"
        emitAll(
            db.collection("users").document(uid).collection("chat_prefs")
                .snapshots()
                .map { snap ->
                    snap.documents.mapNotNull { doc ->
                        val pref = doc.toObject(ChatPreference::class.java) ?: return@mapNotNull null
                        val effectiveId = pref.conversationId.ifBlank { doc.id }
                        pref.copy(id = effectiveId, conversationId = effectiveId)
                    }.associateBy { it.conversationId }
                }
                .catch { error ->
                    logStreamErrorIfActive(uid, error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    suspend fun upsertChatPreference(
        conversationId: String,
        pinned: Boolean? = null,
        archived: Boolean? = null,
        muted: Boolean? = null,
        hidden: Boolean? = null,
        unreadCount: Long? = null,
        clearedAtMillis: Long? = null,
        disappearingSeconds: Long? = null
    ): Result<Unit> {
        val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("Not signed in"))
        val path = "users/$uid/chat_prefs/$conversationId"
        return try {
            requireUserId()
            val ref = db.collection("users").document(uid).collection("chat_prefs").document(conversationId)
            val existing = ref.get().await()
            if (!existing.exists()) {
                val payload = mapOf(
                    "conversationId" to conversationId,
                    "pinned" to (pinned ?: false),
                    "archived" to (archived ?: false),
                    "muted" to (muted ?: false),
                    "hidden" to (hidden ?: false),
                    "unreadCount" to (unreadCount ?: 0L),
                    "clearedAtMillis" to (clearedAtMillis ?: 0L),
                    "disappearingSeconds" to (disappearingSeconds ?: 0L),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                ref.set(payload).await()
            } else {
                val updates = mutableMapOf<String, Any>(
                    "conversationId" to conversationId,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                pinned?.let { updates["pinned"] = it }
                archived?.let { updates["archived"] = it }
                muted?.let { updates["muted"] = it }
                disappearingSeconds?.let { updates["disappearingSeconds"] = it.coerceAtLeast(0L) }
                hidden?.let {
                    updates["hidden"] = it
                    if (it) knownConversations.remove("$uid:$conversationId")
                }
                unreadCount?.let { updates["unreadCount"] = it.coerceAtLeast(0L) }
                clearedAtMillis?.let { updates["clearedAtMillis"] = it.coerceAtLeast(0L) }
                ref.update(updates).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun setDisappearingMessages(conversationId: String, seconds: Long): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = auth.currentUser?.uid ?: return@withContext Result.failure(IllegalStateException("Not signed in"))
        val path = "conversations/$conversationId"
        try {
            requireUserId()
            db.collection("conversations").document(conversationId).update(
                mapOf(
                    "disappearingSeconds" to seconds,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun updateTypingStatus(conversationId: String, isTyping: Boolean): Result<Unit> {
        val uid = auth.currentUser?.uid ?: return Result.success(Unit)
        val path = "conversations/$conversationId"
        return try {
            db.collection("conversations").document(conversationId).update(
                mapOf(
                    "typingUid" to if (isTyping) uid else "",
                    "typingUpdatedAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    // -------------------------------------------------------------------------
    // End-to-End Encrypted Messaging & Encrypted Attachments
    // -------------------------------------------------------------------------

    suspend fun warmConversation(myUid: String, peerUid: String) {
        withContext(Dispatchers.IO) {
            try {
                e2ee.getOrCreateLocalIdentity(myUid)
                getPublicKeyBundle(peerUid, allowCache = true)
            } catch (_: Exception) {
                // Best-effort warmup
            }
        }
    }

    suspend fun getPublicKeyBundle(uid: String, allowCache: Boolean = false): Result<PublicKeyBundle?> {
        if (allowCache) {
            peerBundleCache[uid]?.let { (bundle, cachedAt) ->
                if ((System.currentTimeMillis() - cachedAt) < BUNDLE_CACHE_TTL_MS) {
                    return Result.success(bundle)
                }
            }
        }
        val path = "public_keys/$uid"
        return try {
            requireUserId()
            val snap = db.collection("public_keys").document(uid).get().await()
            val bundle = if (snap.exists()) {
                snap.toObject(PublicKeyBundle::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            } else null
            if (bundle != null) {
                peerBundleCache[uid] = bundle to System.currentTimeMillis()
            }
            Result.success(bundle)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    fun clearPeerBundleCache(uid: String) {
        peerBundleCache.remove(uid)
    }

    suspend fun resyncChatSecurity(conversationId: String, peerUid: String): Result<String> = withContext(Dispatchers.IO) {
        val myUid = requireUserId()
        e2ee.resetSession(myUid, conversationId)
        clearPeerBundleCache(peerUid)
        ensureLocalKeysPublished()
        sendEncryptedMessage(
            conversationId = conversationId,
            peerUid = peerUid,
            payload = MessagePayload(text = "🔄 E2EE Security Keys Resynchronized"),
            messageKind = "TEXT"
        )
    }

    private suspend fun claimOneTimePreKey(peerUid: String, myUid: String): Pair<String, String>? {
        return try {
            val snap = db.collection("public_keys").document(peerUid)
                .collection("one_time_prekeys")
                .whereEqualTo("consumed", false)
                .limit(1)
                .get()
                .await()
            val doc = snap.documents.firstOrNull() ?: return null
            val prekeyId = doc.getString("prekeyId") ?: return null
            val pubKey = doc.getString("publicKey") ?: return null
            doc.reference.update(
                mapOf(
                    "consumed" to true,
                    "consumedBy" to myUid
                )
            ).await()
            prekeyId to pubKey
        } catch (_: Exception) {
            null
        }
    }

    fun observeEncryptedMessages(conversationId: String, myUid: String): Flow<List<EncryptedMessage>> = flow {
        val path = "conversations/$conversationId/messages"
        emitAll(
            db.collection("conversations").document(conversationId).collection("messages")
                .whereArrayContains("participantUids", myUid)
                .snapshots()
                .map { snap ->
                    snap.toObjects(EncryptedMessage::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .sortedBy { it.createdAt?.toDate()?.time ?: Long.MAX_VALUE }
                }
                .catch { error ->
                    logStreamErrorIfActive(myUid, error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    suspend fun getMessagesForConversation(
        conversationId: String,
        myUid: String,
        preferServer: Boolean = false
    ): Result<List<EncryptedMessage>> = withContext(Dispatchers.IO) {
        val path = "conversations/$conversationId/messages"
        try {
            requireUserId()
            val query = db.collection("conversations").document(conversationId).collection("messages")
                .whereArrayContains("participantUids", myUid)
            val snap = awaitQuery(query, preferServer)
            val sorted = snap.toObjects(
                EncryptedMessage::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ).sortedBy { it.createdAt?.toDate()?.time ?: Long.MAX_VALUE }
            Result.success(sorted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    suspend fun sendEncryptedMessage(
        conversationId: String,
        peerUid: String,
        payload: MessagePayload,
        messageKind: String = "TEXT",
        msgIdOverride: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val msgId = msgIdOverride ?: "msg_${UUID.randomUUID().toString().replace("-", "").take(18)}"
        val path = "conversations/$conversationId/messages/$msgId"
        try {
            val myUid = requireUserId()
            val hasSession = e2ee.hasSession(myUid, conversationId)
            // If we don't have an established session yet, always bypass cache to fetch freshest peer keys
            var peerBundle = getPublicKeyBundle(peerUid, allowCache = hasSession).getOrNull()
            if (peerBundle == null && myUid == peerUid) {
                ensureLocalKeysPublished()
                peerBundle = getPublicKeyBundle(peerUid, allowCache = false).getOrNull()
            }
            if (peerBundle == null) {
                // Try fresh fetch without cache
                peerBundle = getPublicKeyBundle(peerUid, allowCache = false).getOrNull()
            }
            if (peerBundle == null) {
                return@withContext Result.failure(IllegalStateException("Recipient has not initialized encryption keys yet."))
            }

            // Standard Signal 3-DH X3DH (No OPK dependency to avoid cross-device desynchronization)
            val envelope = try {
                e2ee.encryptOutgoingMessage(
                    myUid = myUid,
                    peerUid = peerUid,
                    conversationId = conversationId,
                    payload = payload,
                    peerBundle = peerBundle,
                    peerOneTimePreKeyId = null,
                    peerOneTimePreKeyPub = null
                )
            } catch (e: Exception) {
                peerBundleCache.remove(peerUid)
                throw e
            }

            // Cache our own plaintext locally inside Android Keystore vault before uploading ciphertext
            e2ee.cacheOwnSentMessage(myUid, conversationId, msgId, envelope.ciphertextBase64, payload)
            val previewLabel = when (messageKind) {
                "IMAGE" -> if (payload.text.isNotBlank()) "Photo: ${payload.text}" else "Encrypted photo"
                "FILE" -> "File: ${payload.attachment?.fileName ?: "Document"}"
                else -> payload.text
            }
            e2ee.setLastCachedPreview(myUid, conversationId, previewLabel)

            val participants = if (myUid == peerUid) listOf(myUid) else listOf(myUid, peerUid).sorted()
            val msgMap = mapOf<String, Any?>(
                "conversationId" to conversationId,
                "senderUid" to myUid,
                "recipientUid" to peerUid,
                "participantUids" to participants,
                "ciphertext" to envelope.ciphertextBase64,
                "iv" to envelope.ivBase64,
                "senderRatchetPubKey" to envelope.senderRatchetPubKey,
                "senderIdentityPubKey" to envelope.senderIdentityPubKey,
                "senderEphemeralPubKey" to envelope.senderEphemeralPubKey,
                "usedOneTimePreKeyId" to envelope.usedOneTimePreKeyId,
                "messageNumber" to envelope.messageNumber,
                "chainIndex" to envelope.chainIndex,
                "protocolVersion" to 1,
                "messageKind" to messageKind,
                "status" to if (myUid == peerUid) "READ" else "SENT",
                "edited" to false,
                "deleted" to false,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }

            val batch = db.batch()
            val msgRef = db.collection("conversations").document(conversationId)
                .collection("messages").document(msgId)
            batch.set(msgRef, msgMap)
            batch.update(
                db.collection("conversations").document(conversationId),
                mapOf(
                    "lastMessageSenderUid" to myUid,
                    "lastMessageKind" to messageKind,
                    "lastMessageAt" to FieldValue.serverTimestamp(),
                    "typingUid" to "",
                    "typingUpdatedAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            batch.commit().await()
            knownConversations.add("$myUid:$conversationId")
            Result.success(msgId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun uploadEncryptedAttachment(
        conversationId: String,
        peerUid: String,
        media: PreparedMedia,
        onProgress: (Float) -> Unit
    ): Result<AttachmentMeta> {
        val attachmentId = "att_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val path = "conversations/$conversationId/attachments/$attachmentId"
        return try {
            val myUid = requireUserId()
            onProgress(0.2f)
            val encrypted = e2ee.encryptMediaBytes(media.bytes)
            onProgress(0.55f)
            val participants = if (myUid == peerUid) listOf(myUid) else listOf(myUid, peerUid).sorted()
            val docMap = mapOf(
                "conversationId" to conversationId,
                "uploaderUid" to myUid,
                "participantUids" to participants,
                "encryptedPayloadBase64" to encrypted.encryptedPayloadBase64,
                "iv" to encrypted.ivBase64,
                "ciphertextSha256" to encrypted.ciphertextSha256,
                "sizeBytes" to encrypted.sizeBytes,
                "createdAt" to FieldValue.serverTimestamp()
            )
            db.collection("conversations").document(conversationId)
                .collection("attachments").document(attachmentId)
                .set(docMap)
                .await()
            onProgress(1.0f)
            Result.success(
                AttachmentMeta(
                    attachmentId = attachmentId,
                    fileName = media.fileName,
                    mimeType = media.mimeType,
                    sizeBytes = encrypted.sizeBytes,
                    fileKeyBase64 = encrypted.fileKeyBase64,
                    ivBase64 = encrypted.ivBase64,
                    ciphertextSha256 = encrypted.ciphertextSha256
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun downloadAndDecryptAttachment(
        conversationId: String,
        meta: AttachmentMeta,
        onProgress: (Float) -> Unit = {}
    ): Result<ByteArray> {
        val path = "conversations/$conversationId/attachments/${meta.attachmentId}"
        return try {
            requireUserId()
            onProgress(0.25f)
            val snap = db.collection("conversations").document(conversationId)
                .collection("attachments").document(meta.attachmentId)
                .get()
                .await()
            val doc = snap.toObject(EncryptedAttachment::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?: return Result.failure(IllegalStateException("Encrypted attachment not found"))
            onProgress(0.7f)
            val decrypted = e2ee.decryptMediaBytes(
                encryptedPayloadBase64 = doc.encryptedPayloadBase64,
                ivBase64 = meta.ivBase64,
                fileKeyBase64 = meta.fileKeyBase64,
                expectedSha256 = meta.ciphertextSha256
            )
            onProgress(1.0f)
            Result.success(decrypted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    suspend fun editEncryptedMessage(
        conversationId: String,
        peerUid: String,
        messageId: String,
        newText: String,
        existingPayload: MessagePayload
    ): Result<Unit> {
        val path = "conversations/$conversationId/messages/$messageId"
        return try {
            val myUid = requireUserId()
            val peerBundle = getPublicKeyBundle(peerUid).getOrNull()
                ?: return Result.failure(IllegalStateException("Peer keys unavailable"))
            val updatedPayload = existingPayload.copy(text = newText.trim())
            val envelope = e2ee.encryptOutgoingMessage(
                myUid = myUid,
                peerUid = peerUid,
                conversationId = conversationId,
                payload = updatedPayload,
                peerBundle = peerBundle
            )
            e2ee.cacheOwnSentMessage(myUid, conversationId, messageId, envelope.ciphertextBase64, updatedPayload)
            db.collection("conversations").document(conversationId)
                .collection("messages").document(messageId)
                .update(
                    mapOf(
                        "ciphertext" to envelope.ciphertextBase64,
                        "iv" to envelope.ivBase64,
                        "senderRatchetPubKey" to envelope.senderRatchetPubKey,
                        "messageNumber" to envelope.messageNumber,
                        "edited" to true,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteEncryptedMessage(conversationId: String, messageId: String): Result<Unit> {
        val path = "conversations/$conversationId/messages/$messageId"
        return try {
            requireUserId()
            db.collection("conversations").document(conversationId)
                .collection("messages").document(messageId)
                .update(
                    mapOf(
                        "ciphertext" to "REVMRVRFRF9DSVBIRVJURVhU",
                        "messageKind" to "DELETED",
                        "deleted" to true,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateMessageStatus(conversationId: String, messageId: String, status: String): Result<Unit> {
        val path = "conversations/$conversationId/messages/$messageId"
        return try {
            requireUserId()
            db.collection("conversations").document(conversationId)
                .collection("messages").document(messageId)
                .update(
                    mapOf(
                        "status" to status,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun markMessagesAsDelivered(conversationId: String, messageIds: List<String>): Result<Unit> =
        batchUpdateMessageStatus(conversationId, messageIds, "DELIVERED")

    suspend fun markMessagesAsRead(conversationId: String, messageIds: List<String>): Result<Unit> =
        batchUpdateMessageStatus(conversationId, messageIds, "READ")

    private suspend fun batchUpdateMessageStatus(
        conversationId: String,
        messageIds: List<String>,
        status: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (messageIds.isEmpty()) return@withContext Result.success(Unit)
        val path = "conversations/$conversationId/messages"
        try {
            requireUserId()
            val msgCollection = db.collection("conversations").document(conversationId).collection("messages")
            messageIds.chunked(400).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { msgId ->
                    val updateMap = mutableMapOf<String, Any>(
                        "status" to status,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    if (status == "READ") {
                        updateMap["readAt"] = FieldValue.serverTimestamp()
                    }
                    batch.update(msgCollection.document(msgId), updateMap)
                }
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun setMessageReaction(conversationId: String, messageId: String, emoji: String?): Result<Unit> {
        val path = "conversations/$conversationId/messages/$messageId"
        return try {
            requireUserId()
            db.collection("conversations").document(conversationId)
                .collection("messages").document(messageId)
                .update(
                    mapOf(
                        "reaction" to (emoji ?: ""),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    // -------------------------------------------------------------------------
    // Audio & Video Call Signaling + Call History
    // -------------------------------------------------------------------------

    suspend fun getCallsOnce(
        uid: String,
        preferServer: Boolean = true
    ): Result<List<CallSession>> = withContext(Dispatchers.IO) {
        val path = "calls"
        try {
            requireUserId()
            val query = db.collection("calls")
                .whereArrayContains("participantUids", uid)
            val snap = awaitQuery(query, preferServer)
            val list = snap.toObjects(
                CallSession::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ).sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    fun observeCalls(uid: String): Flow<List<CallSession>> = flow {
        val path = "calls"
        emitAll(
            db.collection("calls")
                .whereArrayContains("participantUids", uid)
                .snapshots()
                .map { snap ->
                    snap.toObjects(CallSession::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
                }
                .catch { error ->
                    logStreamErrorIfActive(uid, error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    fun observeCallSession(callId: String, uid: String): Flow<CallSession?> = flow {
        val path = "calls/$callId"
        emitAll(
            db.collection("calls").document(callId)
                .snapshots()
                .map { snap ->
                    if (snap.exists()) snap.toObject(CallSession::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    else null
                }
                .catch { error ->
                    logStreamErrorIfActive(uid, error, OperationType.GET, path)
                    throw error
                }
        )
    }

    suspend fun startCallSession(
        conversationId: String,
        calleeUid: String,
        callType: String,
        offerSdp: String? = null
    ): Result<CallSession> {
        val callId = "call_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val path = "calls/$callId"
        return try {
            val myUid = requireUserId()
            val identity = e2ee.getOrCreateLocalIdentity(myUid)
            val participants = if (myUid == calleeUid) listOf(myUid) else listOf(myUid, calleeUid).sorted()

            val payload = mutableMapOf<String, Any>(
                "conversationId" to conversationId,
                "callerUid" to myUid,
                "calleeUid" to calleeUid,
                "participantUids" to participants,
                "callType" to callType,
                "status" to "RINGING",
                "callerKeyFingerprint" to identity.keyFingerprint,
                "durationSeconds" to 0L,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (!offerSdp.isNullOrBlank()) {
                payload["offerSdp"] = offerSdp.take(32000)
            }
            db.collection("calls").document(callId).set(payload).await()
            Result.success(
                CallSession(
                    id = callId,
                    conversationId = conversationId,
                    callerUid = myUid,
                    calleeUid = calleeUid,
                    participantUids = participants,
                    callType = callType,
                    status = "RINGING",
                    offerSdp = offerSdp,
                    callerKeyFingerprint = identity.keyFingerprint,
                    durationSeconds = 0L
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateCallOfferSdp(callId: String, offerSdp: String): Result<Unit> {
        val path = "calls/$callId"
        return try {
            requireUserId()
            db.collection("calls").document(callId).update(
                mapOf(
                    "offerSdp" to offerSdp.take(32000),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun acceptCallSession(callId: String, answerSdp: String): Result<Unit> {
        val path = "calls/$callId"
        return try {
            requireUserId()
            db.collection("calls").document(callId).update(
                mapOf(
                    "status" to "ACTIVE",
                    "answerSdp" to answerSdp.take(32000),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun addIceCandidate(
        callId: String,
        participantUids: List<String>,
        sdpMid: String,
        sdpMLineIndex: Int,
        candidate: String
    ): Result<Unit> {
        val candId = "ice_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val path = "calls/$callId/ice_candidates/$candId"
        return try {
            val myUid = requireUserId()
            val payload = mapOf(
                "callId" to callId,
                "senderUid" to myUid,
                "participantUids" to participantUids,
                "sdpMid" to sdpMid.take(64),
                "sdpMLineIndex" to sdpMLineIndex.coerceIn(0, 16),
                "candidate" to candidate.take(2000),
                "createdAt" to FieldValue.serverTimestamp()
            )
            db.collection("calls").document(callId)
                .collection("ice_candidates").document(candId)
                .set(payload)
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    fun observeIceCandidates(callId: String, myUid: String): Flow<List<IceCandidateDoc>> = flow {
        val path = "calls/$callId/ice_candidates"
        emitAll(
            db.collection("calls").document(callId).collection("ice_candidates")
                .whereArrayContains("participantUids", myUid)
                .snapshots()
                .map { snap ->
                    snap.toObjects(IceCandidateDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    logStreamErrorIfActive(myUid, error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    suspend fun finishCallSession(
        callId: String,
        terminalStatus: String,
        durationSeconds: Long
    ): Result<Unit> {
        val path = "calls/$callId"
        return try {
            requireUserId()
            require(terminalStatus in listOf("ENDED", "DECLINED", "MISSED"))
            db.collection("calls").document(callId).update(
                mapOf(
                    "status" to terminalStatus,
                    "durationSeconds" to durationSeconds.coerceIn(0L, 86400L),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    private fun logStreamErrorIfActive(
        uid: String,
        error: Throwable,
        operationType: OperationType,
        path: String
    ) {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) return
        val ex = firestoreError ?: (error as? Exception)
        if (ex != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(ex, operationType, path)
        }
    }

    companion object {
        val USERNAME_REGEX = Regex("^[a-z0-9_]{3,24}$")
        private const val BUNDLE_CACHE_TTL_MS = 120_000L
    }

    // -------------------------------------------------------------------------
    // Bulk Message Deletion (wipe all messages on server for all conversations)
    // -------------------------------------------------------------------------

    /**
     * Deletes every message document from Firestore across all supplied conversation IDs.
     * Contacts, profile, and conversation metadata are preserved.
     * Uses batched deletes (max 400 per batch) to stay within Firestore limits.
     */
    suspend fun deleteAllServerMessages(conversationIds: List<String>): Result<Int> = withContext(Dispatchers.IO) {
        val path = "conversations/*/messages"
        return@withContext try {
            requireUserId()
            var totalDeleted = 0
            for (convId in conversationIds) {
                var lastDoc: com.google.firebase.firestore.DocumentSnapshot? = null
                while (true) {
                    val query = db.collection("conversations").document(convId).collection("messages")
                        .limit(400)
                        .let { q -> if (lastDoc != null) q.startAfter(lastDoc!!) else q }
                    val snap = query.get().await()
                    if (snap.isEmpty) break
                    val batch = db.batch()
                    snap.documents.forEach { doc -> batch.delete(doc.reference) }
                    batch.commit().await()
                    totalDeleted += snap.size()
                    lastDoc = snap.documents.last()
                    if (snap.size() < 400) break
                }
            }
            Result.success(totalDeleted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }
}
