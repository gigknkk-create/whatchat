package com.example.session

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.crypto.LocalIdentityState
import com.example.data.ActiveCallUiState
import com.example.data.BlockedUser
import com.example.data.CallHistoryItem
import com.example.data.CallSession
import com.example.data.ChatPreference
import com.example.data.Conversation
import com.example.data.EncryptedMessage
import com.example.data.LocalAppCacheStore
import com.example.data.MessagePayload
import com.example.data.PublicProfile
import com.example.data.SecureChatRepository
import com.example.data.UiState
import com.example.data.UserContact
import com.example.data.UserDevice
import com.example.data.UserPrivate
import com.example.notifications.NotificationMessageItem
import com.example.notifications.SecureNotificationHelper
import com.example.service.CallForegroundService
import com.example.service.SecureBackgroundService
import com.example.service.TelecomCallHelper
import com.example.webrtc.CallTonePlayer
import com.example.webrtc.WebRtcCallManager
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.IceCandidate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure policy helper for deciding whether an incoming encrypted message should raise
 * a local notification while avoiding duplicates and respecting privacy/mute/foreground state.
 */
object BackgroundNotificationPolicy {
    fun shouldNotifyForMessage(
        messageId: String,
        senderUid: String,
        myUid: String,
        status: String,
        deleted: Boolean,
        createdAtMillis: Long,
        clearedAtMillis: Long,
        isConversationVisibleInForeground: Boolean,
        isSenderBlocked: Boolean,
        isConversationMuted: Boolean,
        notificationsEnabled: Boolean,
        alreadyNotifiedIds: Set<String>
    ): Boolean {
        if (senderUid == myUid || senderUid.isBlank()) return false
        if (deleted) return false
        if (status == "READ") return false
        if (clearedAtMillis > 0L && createdAtMillis <= clearedAtMillis) return false
        if (isConversationVisibleInForeground) return false
        if (isSenderBlocked || isConversationMuted || !notificationsEnabled) return false
        if (alreadyNotifiedIds.contains(messageId)) return false
        return true
    }

    fun formatMessageNotificationPreview(
        messageKind: String,
        plaintext: String,
        attachmentFileName: String?
    ): String = when (messageKind) {
        "IMAGE" -> if (plaintext.isNotBlank()) "Photo: $plaintext" else "Encrypted photo"
        "FILE" -> "File: ${attachmentFileName ?: "Document"}"
        else -> plaintext.ifBlank { "New encrypted message" }
    }
}

/**
 * Process-scoped coordinator shared by SecureBackgroundService, CallForegroundService,
 * BroadcastReceivers, and SecureChatViewModel.
 *
 * Keeping one coordinator inside the Application process guarantees:
 * 1. Firestore listeners for messages, calls, and Instant Voice stay active when the UI closes.
 * 2. Exactly one E2eeProtocolEngine & Double Ratchet state exists per user (zero ratchet desync).
 * 3. WebRTC calls and ringtones survive Activity recreation, lockscreen transitions, and PiP.
 */
class SecureChatSessionCoordinator(
    private val appContext: Context,
    val repository: SecureChatRepository,
    val notificationHelper: SecureNotificationHelper,
    val webRtcManager: WebRtcCallManager,
    val callTonePlayer: CallTonePlayer,
    private val auth: FirebaseAuth = Firebase.auth,
    val localCache: LocalAppCacheStore? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val convSyncMutexes = ConcurrentHashMap<String, Mutex>()
    private val observedPeerProfileJobs = ConcurrentHashMap<String, Job>()

    private var activeUserUid: String? = null
    private var userSessionJob: Job? = null
    private var presenceHeartbeatJob: Job? = null
    private var callTimerJob: Job? = null
    private var outgoingCallJob: Job? = null
    private var outgoingRingTimeoutJob: Job? = null
    private var callSignalingJob: Job? = null
    private var iceObserverJob: Job? = null
    private val isStartingCall = AtomicBoolean(false)
    @Volatile
    private var activeStartingToken: String? = null
    private val processedRemoteIceIds = mutableSetOf<String>()
    private var remoteAnswerApplied = false

    private val notifiedCallIds = ConcurrentHashMap.newKeySet<String>()
    private val activeIncomingRingingCallIds = ConcurrentHashMap.newKeySet<String>()
    private val locallyDismissedCallIds = ConcurrentHashMap.newKeySet<String>()
    private val autoAcceptedCallIds = ConcurrentHashMap.newKeySet<String>()
    private val cleanedStaleCallIds = ConcurrentHashMap.newKeySet<String>()
    private val initialSyncedConvIds = ConcurrentHashMap.newKeySet<String>()

    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val _isNetworkAvailable = MutableStateFlow(checkCurrentNetworkAvailable())
    val isNetworkAvailable: StateFlow<Boolean> = _isNetworkAvailable.asStateFlow()

    private val _currentUserId = MutableStateFlow<String?>(auth.currentUser?.uid)
    val currentUserId: StateFlow<String?> = _currentUserId.asStateFlow()

    private val _isAppInForeground = MutableStateFlow(false)
    val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

    private val _visibleConversationId = MutableStateFlow<String?>(null)
    val visibleConversationId: StateFlow<String?> = _visibleConversationId.asStateFlow()

    private val _isBackgroundServiceRunning = MutableStateFlow(false)
    val isBackgroundServiceRunning: StateFlow<Boolean> = _isBackgroundServiceRunning.asStateFlow()

    private val _localIdentity = MutableStateFlow<LocalIdentityState?>(null)
    val localIdentity: StateFlow<LocalIdentityState?> = _localIdentity.asStateFlow()

    private val _userPrivateState = MutableStateFlow<UiState<UserPrivate?>>(UiState.Loading)
    val userPrivateState: StateFlow<UiState<UserPrivate?>> = _userPrivateState.asStateFlow()

    private val _myPublicProfile = MutableStateFlow<PublicProfile?>(null)
    val myPublicProfile: StateFlow<PublicProfile?> = _myPublicProfile.asStateFlow()

    private val _contacts = MutableStateFlow<List<UserContact>>(emptyList())
    val contacts: StateFlow<List<UserContact>> = _contacts.asStateFlow()

    private val _devices = MutableStateFlow<List<UserDevice>>(emptyList())
    val devices: StateFlow<List<UserDevice>> = _devices.asStateFlow()

    private val _blockedUsers = MutableStateFlow<List<BlockedUser>>(emptyList())
    val blockedUsers: StateFlow<List<BlockedUser>> = _blockedUsers.asStateFlow()

    private val _trustedCallerUids = MutableStateFlow<Set<String>>(emptySet())
    val trustedCallerUids: StateFlow<Set<String>> = _trustedCallerUids.asStateFlow()

    private val _trustedLoaded = MutableStateFlow(false)
    private val _blockedLoaded = MutableStateFlow(false)

    private val _rawConversations = MutableStateFlow<UiState<List<Conversation>>>(UiState.Loading)
    val rawConversations: StateFlow<UiState<List<Conversation>>> = _rawConversations.asStateFlow()

    private val _chatPreferences = MutableStateFlow<Map<String, ChatPreference>>(emptyMap())
    val chatPreferences: StateFlow<Map<String, ChatPreference>> = _chatPreferences.asStateFlow()

    private val _rawCalls = MutableStateFlow<List<CallSession>>(emptyList())
    val rawCalls: StateFlow<List<CallSession>> = _rawCalls.asStateFlow()

    private val _profileCache = MutableStateFlow<Map<String, PublicProfile>>(emptyMap())
    val profileCache: StateFlow<Map<String, PublicProfile>> = _profileCache.asStateFlow()

    private val _activeCall = MutableStateFlow<ActiveCallUiState?>(null)
    val activeCall: StateFlow<ActiveCallUiState?> = _activeCall.asStateFlow()

    private val _incomingCall = MutableStateFlow<CallHistoryItem?>(null)
    val incomingCall: StateFlow<CallHistoryItem?> = _incomingCall.asStateFlow()

    private val _presenceClockMillis = MutableStateFlow(System.currentTimeMillis())
    val presenceClockMillis: StateFlow<Long> = _presenceClockMillis.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    private val authListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
        val uid = firebaseAuth.currentUser?.uid
        scope.launch {
            handleAuthUserChanged(uid)
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        @Volatile
        private var lastLostAtMillis: Long = 0L

        override fun onAvailable(network: Network) {
            val wasOffline = !_isNetworkAvailable.value
            _isNetworkAvailable.value = true
            if (wasOffline) {
                val offlineDurationMs = if (lastLostAtMillis > 0L) System.currentTimeMillis() - lastLostAtMillis else 0L
                scope.launch {
                    repository.refreshNetworkConnection()
                    val uid = activeUserUid ?: return@launch
                    launch(Dispatchers.IO) {
                        runCatching { repository.ensureLocalKeysPublished() }
                    }
                    val needsRestart = _userPrivateState.value is UiState.Error ||
                        _rawConversations.value is UiState.Error ||
                        userSessionJob?.isActive != true ||
                        offlineDurationMs > 5_000L
                    if (_activeCall.value == null && needsRestart) {
                        restartSessionListeners(uid)
                    } else if (_isAppInForeground.value) {
                        launch(Dispatchers.IO) { repository.updatePresence(true) }
                    }
                }
            }
        }

        override fun onLost(network: Network) {
            val online = checkCurrentNetworkAvailable()
            if (!online) {
                lastLostAtMillis = System.currentTimeMillis()
            }
            _isNetworkAvailable.value = online
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val online = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val wasOffline = !_isNetworkAvailable.value
            if (!online && !wasOffline) {
                lastLostAtMillis = System.currentTimeMillis()
            }
            _isNetworkAvailable.value = online
            if (online && wasOffline) {
                val offlineDurationMs = if (lastLostAtMillis > 0L) System.currentTimeMillis() - lastLostAtMillis else 0L
                scope.launch {
                    repository.refreshNetworkConnection()
                    val uid = activeUserUid ?: return@launch
                    launch(Dispatchers.IO) {
                        runCatching { repository.ensureLocalKeysPublished() }
                    }
                    val needsRestart = _userPrivateState.value is UiState.Error ||
                        _rawConversations.value is UiState.Error ||
                        userSessionJob?.isActive != true ||
                        offlineDurationMs > 5_000L
                    if (_activeCall.value == null && needsRestart) {
                        restartSessionListeners(uid)
                    }
                }
            }
        }
    }

    init {
        runCatching { connectivityManager?.registerDefaultNetworkCallback(networkCallback) }
        auth.addAuthStateListener(authListener)
        scope.launch {
            handleAuthUserChanged(auth.currentUser?.uid)
        }
    }

    private fun checkCurrentNetworkAvailable(): Boolean {
        val cm = connectivityManager ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun ensureListeningForCurrentUser(forceRefreshNetwork: Boolean = false) {
        val uid = auth.currentUser?.uid
        scope.launch {
            if (forceRefreshNetwork && uid != null) {
                repository.refreshNetworkConnection()
            }
            handleAuthUserChanged(uid)
            if (forceRefreshNetwork && uid != null && _activeCall.value == null &&
                (userSessionJob?.isActive != true ||
                    _userPrivateState.value is UiState.Error ||
                    _rawConversations.value is UiState.Error)
            ) {
                restartSessionListeners(uid)
            }
        }
    }

    fun retryConnection() {
        val uid = auth.currentUser?.uid ?: return
        scope.launch {
            repository.refreshNetworkConnection()
            restartSessionListeners(uid)
        }
    }

    private suspend fun restartSessionListeners(uid: String) {
        activeUserUid = null
        handleAuthUserChanged(uid)
    }

    fun onBackgroundServiceStateChanged(running: Boolean) {
        _isBackgroundServiceRunning.value = running
    }

    fun setVisibleConversationId(conversationId: String?) {
        _visibleConversationId.value = conversationId
        if (conversationId != null) {
            notificationHelper.cancelConversationNotification(conversationId)
            markConversationAsReadInMemory(conversationId)
        }
    }

    fun markConversationAsReadInMemory(conversationId: String) {
        val uid = activeUserUid ?: auth.currentUser?.uid ?: return
        val currentPrefs = _chatPreferences.value.toMutableMap()
        val existing = currentPrefs[conversationId]
        if (existing != null && existing.unreadCount > 0L) {
            currentPrefs[conversationId] = existing.copy(unreadCount = 0L)
            _chatPreferences.value = currentPrefs
            localCache?.saveChatPreferences(uid, currentPrefs)
        }
    }

    suspend fun markConversationAsRead(conversationId: String) {
        val uid = activeUserUid ?: auth.currentUser?.uid ?: return
        markConversationAsReadInMemory(conversationId)
        val messages = repository.getMessagesForConversation(conversationId, uid).getOrNull().orEmpty()
        val unreadIds = messages.filter { it.senderUid != uid && it.status != "READ" && !it.deleted }.map { it.id }
        if (unreadIds.isNotEmpty()) {
            repository.markMessagesAsRead(conversationId, unreadIds)
        }
        repository.upsertChatPreference(conversationId, unreadCount = 0L, hidden = false)
        notificationHelper.cancelConversationNotification(conversationId)
    }

    suspend fun sendDirectReply(conversationId: String, peerUid: String, replyText: String): Boolean {
        val uid = activeUserUid ?: auth.currentUser?.uid ?: return false
        val ensure = repository.ensureConversationExists(uid, peerUid, skipIfKnown = true)
        if (ensure.isFailure) return false
        val payload = MessagePayload(text = replyText)
        val result = repository.sendEncryptedMessage(
            conversationId = conversationId,
            peerUid = peerUid,
            payload = payload,
            messageKind = "TEXT"
        )
        if (result.isSuccess) {
            markConversationAsRead(conversationId)
            return true
        }
        return false
    }

    fun onAppForegroundStateChanged(inForeground: Boolean) {
        _isAppInForeground.value = inForeground
        presenceHeartbeatJob?.cancel()
        presenceHeartbeatJob = null

            val uid = activeUserUid
        if (inForeground) {
            _presenceClockMillis.value = System.currentTimeMillis()
            if (uid != null) {
                SecureBackgroundService.start(appContext)
                _visibleConversationId.value?.let { visibleConvId ->
                    scope.launch {
                        markConversationAsRead(visibleConvId)
                    }
                }
                presenceHeartbeatJob = scope.launch(Dispatchers.IO) {
                    while (isActive) {
                        repository.updatePresence(true)
                        delay(PRESENCE_HEARTBEAT_MS)
                    }
                }
            }
            val currentCall = _activeCall.value
            if (currentCall != null) {
                webRtcManager.refreshLocalMicrophoneIfNeeded(muted = currentCall.isMuted)
                if (currentCall.call.status == "ACTIVE") {
                    CallForegroundService.start(
                        context = appContext,
                        callId = currentCall.call.id,
                        peerName = currentCall.peerProfile?.displayName ?: "Contact",
                        isVideo = currentCall.call.callType == "VIDEO",
                        isInstantVoice = currentCall.call.callType == "INSTANT_AUDIO"
                    )
                }
            }
        } else {
            if (uid != null) {
                scope.launch(Dispatchers.IO) {
                    repository.updatePresence(false)
                }
            }
        }
    }

    private suspend fun handleAuthUserChanged(uid: String?) {
        if (uid == activeUserUid) {
            if (uid != null && _isAppInForeground.value && !_isBackgroundServiceRunning.value) {
                SecureBackgroundService.start(appContext)
            }
            return
        }

        // Tear down prior user listeners cleanly
        userSessionJob?.cancel()
        userSessionJob = null
        outgoingCallJob?.cancel()
        outgoingCallJob = null
        outgoingRingTimeoutJob?.cancel()
        outgoingRingTimeoutJob = null
        isStartingCall.set(false)
        presenceHeartbeatJob?.cancel()
        presenceHeartbeatJob = null
        observedPeerProfileJobs.values.forEach { it.cancel() }
        observedPeerProfileJobs.clear()
        cleanupActiveCallResources()
        _activeCall.value = null
        _incomingCall.value = null
        notifiedCallIds.clear()
        uid?.let { notifiedCallIds.addAll(loadNotifiedCallIds(it)) }
        activeIncomingRingingCallIds.clear()
        locallyDismissedCallIds.clear()
        autoAcceptedCallIds.clear()
        cleanedStaleCallIds.clear()
        initialSyncedConvIds.clear()

        val prevActiveUid = activeUserUid  // capture before reassignment for FCM token cleanup
        activeUserUid = uid
        _currentUserId.value = uid

        if (uid == null) {
            _localIdentity.value = null
            _userPrivateState.value = UiState.Loading
            _myPublicProfile.value = null
            _contacts.value = emptyList()
            _devices.value = emptyList()
            _blockedUsers.value = emptyList()
            _trustedCallerUids.value = emptySet()
            _trustedLoaded.value = false
            _blockedLoaded.value = false
            _rawConversations.value = UiState.Loading
            _chatPreferences.value = emptyMap()
            _rawCalls.value = emptyList()
            _profileCache.value = emptyMap()
            SecureBackgroundService.stop(appContext)
            CallForegroundService.stop(appContext)
            notificationHelper.clearAllMessageNotifications()
            // Clear FCM token so stale token doesn't deliver notifications for signed-out user
            if (!prevActiveUid.isNullOrBlank()) {
                runCatching { repository.clearFcmToken(prevActiveUid) }
            }
            return
        }

        TelecomCallHelper.ensurePhoneAccountRegistered(appContext)
        _userPrivateState.value = UiState.Loading
        _rawConversations.value = UiState.Loading
        _trustedLoaded.value = false
        _blockedLoaded.value = false

        if (_isAppInForeground.value) {
            SecureBackgroundService.start(appContext)
        }

        // Register this device's FCM token with Firestore so Cloud Functions can
        // send high-priority push messages to wake this device (WhatsApp-style).
        scope.launch(Dispatchers.IO) {
            runCatching {
                FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                    scope.launch(Dispatchers.IO) {
                        repository.saveFcmToken(uid, token)
                    }
                }
            }
        }

        userSessionJob = scope.launch {
            launch {
                val cache = localCache
                if (cache != null) {
                    val snap = withContext(Dispatchers.IO) {
                        CachedStartupSnapshot(
                            userPrivate = cache.loadUserPrivate(uid),
                            myProfile = cache.loadMyProfile(uid),
                            profiles = cache.loadProfileCache(uid),
                            contacts = cache.loadContacts(uid),
                            prefs = cache.loadChatPreferences(uid),
                            convs = cache.loadConversations(uid)
                        )
                    }
                    if (snap.profiles.isNotEmpty()) {
                        _profileCache.update { snap.profiles + it }
                    }
                    if (snap.myProfile != null && _myPublicProfile.value == null) {
                        _myPublicProfile.value = snap.myProfile
                    }
                    if (snap.contacts.isNotEmpty() && _contacts.value.isEmpty()) {
                        _contacts.value = snap.contacts
                    }
                    if (snap.prefs.isNotEmpty() && _chatPreferences.value.isEmpty()) {
                        _chatPreferences.value = snap.prefs
                    }
                    if (snap.convs.isNotEmpty() && _rawConversations.value is UiState.Loading) {
                        _rawConversations.value = UiState.Success(snap.convs)
                    }
                    if (snap.userPrivate != null && _userPrivateState.value is UiState.Loading) {
                        _userPrivateState.value = UiState.Success(snap.userPrivate)
                    }
                }
            }

            launch(Dispatchers.IO) {
                val identity = runCatching { repository.e2ee.getOrCreateLocalIdentity(uid) }.getOrNull()
                _localIdentity.value = identity
                if (identity != null) {
                    val prefs = appContext.getSharedPreferences("whatchat_crypto_migration", Context.MODE_PRIVATE)
                    if (!prefs.getBoolean("migrated_v16_sessions_clean", false)) {
                        Log.i(TAG, "Migrating crypto sessions to clean v16 baseline...")
                        repository.e2ee.resetAllSessions(uid)
                        prefs.edit().putBoolean("migrated_v16_sessions_clean", true).apply()
                    }
                    runCatching { repository.ensureLocalKeysPublished() }.onFailure { e ->
                        Log.w(TAG, "Failed to publish public keys on session start: ${e.message}")
                    }
                }
            }

            launch(Dispatchers.Default) {
                webRtcManager.warmUpFactory()
            }

            launch {
                while (isActive) {
                    delay(PRESENCE_UI_TICK_MS)
                    _presenceClockMillis.value = System.currentTimeMillis()
                }
            }

            launch {
                repository.observeUserPrivate(uid)
                    .retryWithBackoff("observeUserPrivate")
                    .catch { err ->
                        if (_userPrivateState.value !is UiState.Success) {
                            _userPrivateState.value = unwrapFirestoreFlowError(err, "Failed to load account profile")
                        }
                    }
                    .collect { profile ->
                        _userPrivateState.value = UiState.Success(profile)
                        if (profile != null) {
                            localCache?.saveUserPrivate(uid, profile)
                        }
                    }
            }

            launch {
                repository.observePublicProfile(uid)
                    .retryWithBackoff("observePublicProfile")
                    .catch { err -> unwrapFirestoreFlowError<PublicProfile?>(err, "Failed to observe profile") }
                    .collect { profile ->
                        _myPublicProfile.value = profile
                        if (profile != null) {
                            localCache?.saveMyProfile(uid, profile)
                        }
                    }
            }

            launch {
                repository.observeContacts(uid)
                    .retryWithBackoff("observeContacts")
                    .catch { err -> unwrapFirestoreFlowError<List<UserContact>>(err, "Failed to observe contacts") }
                    .collect { list ->
                        _contacts.value = list
                        localCache?.saveContacts(uid, list)
                        list.forEach { contact ->
                            if (contact.contactUid.isNotBlank() && contact.contactUid != uid) {
                                fetchPeerProfileIfNeeded(contact.contactUid)
                            }
                        }
                    }
            }

            launch {
                repository.observeDevices(uid)
                    .retryWithBackoff("observeDevices")
                    .catch { err -> unwrapFirestoreFlowError<List<UserDevice>>(err, "Failed to observe devices") }
                    .collect { _devices.value = it }
            }

            launch {
                repository.observeBlockedUsers(uid)
                    .retryWithBackoff("observeBlockedUsers")
                    .catch { err -> unwrapFirestoreFlowError<List<BlockedUser>>(err, "Failed to observe blocked users") }
                    .collect { list ->
                        _blockedUsers.value = list
                        _blockedLoaded.value = true
                    }
            }

            launch {
                repository.observeTrustedCallers(uid)
                    .retryWithBackoff("observeTrustedCallers")
                    .catch { err -> unwrapFirestoreFlowError<Any>(err, "Failed to observe trusted callers") }
                    .collect { map ->
                        _trustedCallerUids.value = map.filterValues { it.enabled }.keys
                        _trustedLoaded.value = true
                    }
            }

            launch {
                repository.observeChatPreferences(uid)
                    .retryWithBackoff("observeChatPreferences")
                    .catch { err -> unwrapFirestoreFlowError<Map<String, ChatPreference>>(err, "Failed to load preferences") }
                    .collect { prefsMap ->
                        _chatPreferences.value = prefsMap
                        localCache?.saveChatPreferences(uid, prefsMap)
                    }
            }

            launch {
                repository.observeConversations(uid)
                    .retryWithBackoff("observeConversations")
                    .catch { err ->
                        if (_rawConversations.value !is UiState.Success) {
                            _rawConversations.value = unwrapFirestoreFlowError(err, "Failed to load conversations")
                        }
                    }
                    .collect { list ->
                        _rawConversations.value = UiState.Success(list)
                        localCache?.saveConversations(uid, list)
                        val cache = localCache
                        if (cache != null) {
                            launch(Dispatchers.IO) {
                                list.take(12).forEach { conv ->
                                    if (cache.getMemoryMessages(uid, conv.id) == null) {
                                        cache.loadMessages(uid, conv.id)
                                    }
                                }
                            }
                        }
                        handleConversationUpdates(uid, list)
                    }
            }

            launch {
                repository.observeCalls(uid)
                    .retryWithBackoff("observeCalls")
                    .catch { err -> unwrapFirestoreFlowError<List<CallSession>>(err, "Failed to load calls") }
                    .collect { _rawCalls.value = it }
            }

            // Always-on incoming call, Instant Voice, and missed-call signal loop
            launch {
                combine(
                    _rawCalls,
                    _trustedCallerUids,
                    _blockedUsers,
                    _trustedLoaded,
                    _blockedLoaded
                ) { calls, trustedUids, blockedList, trustedReady, blockedReady ->
                    CallEvaluationInput(calls, trustedUids, blockedList, trustedReady, blockedReady)
                }.collect { input ->
                    processCallSignals(uid, input)
                }
            }
        }
    }

    private data class CallEvaluationInput(
        val calls: List<CallSession>,
        val trustedUids: Set<String>,
        val blockedList: List<BlockedUser>,
        val trustedReady: Boolean,
        val blockedReady: Boolean
    )

    private data class CachedStartupSnapshot(
        val userPrivate: UserPrivate?,
        val myProfile: PublicProfile?,
        val profiles: Map<String, PublicProfile>,
        val contacts: List<UserContact>,
        val prefs: Map<String, ChatPreference>,
        val convs: List<Conversation>
    )

    // -------------------------------------------------------------------------
    // Background Encrypted Message Decryption, Delivery Acks & Notifications
    // -------------------------------------------------------------------------

    private fun handleConversationUpdates(uid: String, conversations: List<Conversation>) {
        conversations.forEach { conv ->
            val peerUid = conv.participantUids.firstOrNull { it != uid } ?: uid
            if (peerUid != uid) {
                fetchPeerProfileIfNeeded(peerUid)
            }
            val senderUid = conv.lastMessageSenderUid
            if (senderUid.isNullOrBlank() || senderUid == uid) return@forEach

            val lastMsgMs = conv.lastMessageAt?.toDate()?.time
                ?: conv.updatedAt?.toDate()?.time
                ?: 0L
            if (lastMsgMs <= 0L) return@forEach

            val isVisible = _isAppInForeground.value && _visibleConversationId.value == conv.id
            if (isVisible) {
                setLastSyncedMessageTs(uid, conv.id, lastMsgMs)
                return@forEach
            }

            val isFirstSyncInSession = initialSyncedConvIds.add(conv.id)
            if (lastMsgMs > getLastSyncedMessageTs(uid, conv.id) || isFirstSyncInSession) {
                scope.launch(Dispatchers.IO) {
                    syncUnreadMessagesForConversation(
                        uid = uid,
                        conversationId = conv.id,
                        peerUid = peerUid,
                        latestConvTs = lastMsgMs,
                        forceCheck = isFirstSyncInSession
                    )
                }
            }
        }
    }

    suspend fun syncPendingNotificationsOnce() {
        val uid = activeUserUid ?: auth.currentUser?.uid ?: return
        runWithShortWakeLock("WatchdogSync") {
            repository.refreshNetworkConnection()
            withTimeoutOrNull(2_000L) {
                _userPrivateState.first { it is UiState.Success }
            }
            val convs = repository.getConversationsOnce(uid, preferServer = true).getOrNull()
            convs?.forEach { conv ->
                val peerUid = conv.participantUids.firstOrNull { it != uid } ?: uid
                if (peerUid != uid) fetchPeerProfileIfNeeded(peerUid)
                val senderUid = conv.lastMessageSenderUid
                if (senderUid.isNullOrBlank() || senderUid == uid) return@forEach

                val lastMsgMs = conv.lastMessageAt?.toDate()?.time
                    ?: conv.updatedAt?.toDate()?.time
                    ?: System.currentTimeMillis()
                val isVisible = _isAppInForeground.value && _visibleConversationId.value == conv.id
                if (!isVisible) {
                    syncUnreadMessagesForConversation(
                        uid = uid,
                        conversationId = conv.id,
                        peerUid = peerUid,
                        latestConvTs = lastMsgMs,
                        forceCheck = true
                    )
                }
            }

            withTimeoutOrNull(2_000L) {
                _trustedLoaded.first { it }
                _blockedLoaded.first { it }
            }
            val calls = repository.getCallsOnce(uid, preferServer = true).getOrNull()
            if (calls != null) {
                _rawCalls.value = calls
                processCallSignals(
                    uid = uid,
                    input = CallEvaluationInput(
                        calls = calls,
                        trustedUids = _trustedCallerUids.value,
                        blockedList = _blockedUsers.value,
                        trustedReady = _trustedLoaded.value,
                        blockedReady = _blockedLoaded.value
                    )
                )
            }
        }
    }

    fun triggerBackgroundNotificationCatchup() {
        if (auth.currentUser == null) return
        scope.launch(Dispatchers.IO) {
            syncPendingNotificationsOnce()
        }
    }

    // -------------------------------------------------------------------------
    // FCM Callbacks (called by WhatChatMessagingService on high-priority push)
    // -------------------------------------------------------------------------

    /**
     * Called when FCM data message type="new_message" arrives.
     * Does a targeted server-pull for just this conversation (fast path).
     */
    fun onFcmMessageArrived(conversationId: String, senderUid: String = "", senderName: String = "") {
        val uid = auth.currentUser?.uid ?: return
        scope.launch(Dispatchers.IO) {
            runWithShortWakeLock("FCM_msg") {
                ensureListeningForCurrentUser()
                if (conversationId.isNotBlank()) {
                    if (senderUid.isNotBlank() && senderUid != uid) {
                        // Ultra fast path: bypass getConversationsOnce() roundtrip
                        syncUnreadMessagesForConversation(uid, conversationId, senderUid, System.currentTimeMillis(), forceCheck = true)
                    } else {
                        // Force-check this specific conversation from server
                        val convResult = repository.getConversationsOnce(uid)
                        val conv = convResult.getOrNull()?.firstOrNull { it.id == conversationId }
                        if (conv != null) {
                            val peerUid = conv.participantUids.firstOrNull { it != uid } ?: return@runWithShortWakeLock
                            val latestTs = conv.lastMessageAt?.toDate()?.time ?: System.currentTimeMillis()
                            syncUnreadMessagesForConversation(uid, conversationId, peerUid, latestTs, forceCheck = true)
                        } else {
                            // Conversation not loaded yet — do full sync
                            syncPendingNotificationsOnce()
                        }
                    }
                } else {
                    syncPendingNotificationsOnce()
                }
            }
        }
    }

    /**
     * Called when FCM data message type="incoming_call" / "instant_call" arrives.
     * Triggers call notification for the specified call doc.
     */
    fun onFcmCallArrived(callId: String, conversationId: String) {
        val uid = auth.currentUser?.uid ?: return
        scope.launch(Dispatchers.IO) {
            runWithShortWakeLock("FCM_call") {
                ensureListeningForCurrentUser()
                // The coordinator's existing call listeners will pick up the RINGING call.
                // Trigger an immediate catchup to avoid any delay.
                syncPendingNotificationsOnce()
            }
        }
    }

    /**
     * Called when FCM data message type="missed_call" arrives.
     * Shows a missed call notification even if the call doc is already MISSED status.
     */
    fun onFcmMissedCall(callId: String, conversationId: String, callerUid: String, isVideo: Boolean = false) {
        val uid = auth.currentUser?.uid ?: return
        scope.launch(Dispatchers.IO) {
            runWithShortWakeLock("FCM_missed") {
                val alreadyNotified = loadNotifiedCallIds(uid)
                if (alreadyNotified.contains(callId)) return@runWithShortWakeLock
                val peerName = resolvePeerDisplayName(callerUid)
                notificationHelper.showMissedCallNotification(
                    callId = callId,
                    callerName = peerName,
                    isVideo = isVideo
                )
                alreadyNotified.add(callId)
                saveNotifiedCallIds(uid, alreadyNotified)
            }
        }
    }

    private suspend fun syncUnreadMessagesForConversation(
        uid: String,
        conversationId: String,
        peerUid: String,
        latestConvTs: Long,
        forceCheck: Boolean = false
    ) {
        val mutex = convSyncMutexes.getOrPut(conversationId) { Mutex() }
        mutex.withLock {
            if (!forceCheck && latestConvTs <= getLastSyncedMessageTs(uid, conversationId)) return
            val messages = repository.getMessagesForConversation(
                conversationId = conversationId,
                myUid = uid,
                preferServer = true
            ).getOrNull() ?: return

            val pref = _chatPreferences.value[conversationId]
            val clearedAt = pref?.clearedAtMillis ?: 0L
            val settings = (_userPrivateState.value as? UiState.Success)?.data
            val notificationsEnabled = settings?.notificationsEnabled != false
            val showPreview = settings?.messagePreviewEnabled == true
            val isBlocked = _blockedUsers.value.any { it.blockedUid == peerUid }
            val isMuted = pref?.muted == true
            val alreadyNotified = loadNotifiedMessageIds(uid)

            val toMarkDelivered = mutableListOf<String>()
            val newlyNotifiable = mutableListOf<Pair<EncryptedMessage, MessagePayload>>()
            var totalUnread = 0

            messages.forEach { enc ->
                val ts = enc.createdAt?.toDate()?.time ?: System.currentTimeMillis()
                if (clearedAt > 0L && ts <= clearedAt) return@forEach

                val isIncoming = enc.senderUid != uid
                if (isIncoming && !enc.deleted && enc.status != "READ") {
                    totalUnread++
                }

                // Decrypt sequentially using the single shared E2eeProtocolEngine
                val payload = try {
                    repository.e2ee.decryptMessage(uid, enc)
                } catch (e: Exception) {
                    Log.w(TAG, "Background decrypt failed for ${enc.id}: ${e.message}")
                    MessagePayload(text = "New encrypted message")
                }

                if (isIncoming && enc.status == "SENT") {
                    toMarkDelivered.add(enc.id)
                }

                val isVisibleNow = _isAppInForeground.value && _visibleConversationId.value == conversationId
                if (BackgroundNotificationPolicy.shouldNotifyForMessage(
                        messageId = enc.id,
                        senderUid = enc.senderUid,
                        myUid = uid,
                        status = enc.status,
                        deleted = enc.deleted,
                        createdAtMillis = ts,
                        clearedAtMillis = clearedAt,
                        isConversationVisibleInForeground = isVisibleNow,
                        isSenderBlocked = isBlocked,
                        isConversationMuted = isMuted,
                        notificationsEnabled = notificationsEnabled,
                        alreadyNotifiedIds = alreadyNotified
                    )
                ) {
                    newlyNotifiable.add(enc to payload)
                    alreadyNotified.add(enc.id)
                }
            }

            messages.lastOrNull()?.let { last ->
                val lastPayload = runCatching { repository.e2ee.decryptMessage(uid, last) }.getOrNull()
                val preview = when {
                    last.deleted -> "Message deleted"
                    last.messageKind == "IMAGE" -> if (!lastPayload?.text.isNullOrBlank()) "Photo: ${lastPayload.text}" else "Encrypted photo"
                    last.messageKind == "FILE" -> "File: ${lastPayload?.attachment?.fileName ?: "Document"}"
                    else -> lastPayload?.text ?: "Message"
                }
                repository.e2ee.setLastCachedPreview(uid, conversationId, preview)
            }

            if (toMarkDelivered.isNotEmpty()) {
                repository.markMessagesAsDelivered(conversationId, toMarkDelivered)
            }

            val targetUnread = totalUnread.toLong()
            val currentPref = _chatPreferences.value[conversationId] ?: pref
            val currentUnread = currentPref?.unreadCount ?: 0L
            if (currentUnread != targetUnread) {
                val currentPrefs = _chatPreferences.value.toMutableMap()
                val existingPref = currentPrefs[conversationId] ?: ChatPreference(id = conversationId, conversationId = conversationId)
                val updatedPref = existingPref.copy(unreadCount = targetUnread)
                currentPrefs[conversationId] = updatedPref
                _chatPreferences.value = currentPrefs
                localCache?.saveChatPreferences(uid, currentPrefs)

                repository.upsertChatPreference(
                    conversationId = conversationId,
                    unreadCount = targetUnread,
                    hidden = false
                )
            }

            if (newlyNotifiable.isNotEmpty()) {
                saveNotifiedMessageIds(uid, alreadyNotified)

                if (!(_isAppInForeground.value && _visibleConversationId.value == conversationId)) {
                    val senderName = resolvePeerDisplayName(peerUid)
                    val notificationItems = newlyNotifiable.map { (enc, payload) ->
                        val preview = BackgroundNotificationPolicy.formatMessageNotificationPreview(
                            messageKind = enc.messageKind,
                            plaintext = payload.text,
                            attachmentFileName = payload.attachment?.fileName
                        )
                        NotificationMessageItem(
                            text = preview,
                            timestampMillis = enc.createdAt?.toDate()?.time ?: System.currentTimeMillis()
                        )
                    }
                    notificationHelper.showNewMessageNotification(
                        conversationId = conversationId,
                        senderName = senderName,
                        decryptedPreview = notificationItems.last().text,
                        showPreview = showPreview,
                        peerUid = peerUid,
                        unreadCount = targetUnread.toInt().coerceAtLeast(1),
                        newMessages = notificationItems
                    )
                }
            }

            val maxIncomingMsgTs = messages
                .filter { it.senderUid != uid }
                .mapNotNull { it.createdAt?.toDate()?.time }
                .maxOrNull() ?: 0L
            // Only advance watermark up to what we actually verified in messages so stale caches never skip alerts
            val confirmedWatermark = when {
                maxIncomingMsgTs >= latestConvTs - 5_000L -> maxOf(latestConvTs, maxIncomingMsgTs)
                maxIncomingMsgTs > 0L -> maxIncomingMsgTs
                else -> 0L
            }
            if (confirmedWatermark > 0L) {
                setLastSyncedMessageTs(uid, conversationId, confirmedWatermark)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Incoming Calls, Instant Voice & Signaling
    // -------------------------------------------------------------------------

    private suspend fun processCallSignals(uid: String, input: CallEvaluationInput) {
        val calls = input.calls
        val settings = (_userPrivateState.value as? UiState.Success)?.data
        val nowMs = System.currentTimeMillis()

        // 0. Auto-close stale unclosed outgoing RINGING calls left from a prior killed session
        calls.filter {
            val ageMs = nowMs - (it.createdAt?.toDate()?.time ?: nowMs)
            it.callerUid == uid &&
                it.status == "RINGING" &&
                ageMs > STALE_OUTGOING_CALL_CLEANUP_MS &&
                _activeCall.value?.call?.id != it.id &&
                cleanedStaleCallIds.add(it.id)
        }.forEach { stale ->
            scope.launch(Dispatchers.IO) {
                repository.finishCallSession(stale.id, "MISSED", 0L)
            }
        }

        // 1. Incoming ringing calls (newest fresh call only, suppressed if already in a call)
        val ringingIncoming = if (_activeCall.value != null) {
            null
        } else {
            calls.filter {
                val ageMs = nowMs - (it.createdAt?.toDate()?.time ?: nowMs)
                it.calleeUid == uid &&
                    it.callerUid != uid &&
                    it.status == "RINGING" &&
                    ageMs < INCOMING_RING_MAX_AGE_MS &&
                    _activeCall.value?.call?.id != it.id
            }.maxByOrNull { it.createdAt?.toDate()?.time ?: 0L }
        }

        if (ringingIncoming != null) {
            val isInstantCall = ringingIncoming.callType == "INSTANT_AUDIO"
            if (isInstantCall && (!input.trustedReady || !input.blockedReady)) {
                // Wait for trusted_callers & blocked snapshots before deciding ring vs instant auto-connect
                return
            }

            val peer = resolvePeerProfile(ringingIncoming.callerUid)
            fetchPeerProfileIfNeeded(ringingIncoming.callerUid)

            val isTrustedCaller = input.trustedUids.contains(ringingIncoming.callerUid)
            val isBlockedCaller = input.blockedList.any { it.blockedUid == ringingIncoming.callerUid }
            val hasAudioPerm = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            if (isBlockedCaller) {
                // Silently ignore blocked callers
                return
            }

            if (isInstantCall) {
                val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                val isDeviceLocked = km?.isKeyguardLocked == true || km?.isDeviceLocked == true

                if (isDeviceLocked || !isTrustedCaller || !hasAudioPerm) {
                    Log.i(TAG, "Instant Voice declined without fallback: locked=$isDeviceLocked trusted=$isTrustedCaller perm=$hasAudioPerm")
                    scope.launch {
                        repository.finishCallSession(ringingIncoming.id, "DECLINED", 0L)
                    }
                    return
                }

                _incomingCall.value = null
                if (autoAcceptedCallIds.add(ringingIncoming.id) && _activeCall.value == null) {
                    callTonePlayer.playInstantDropInChime()
                    val callerName = peer?.displayName ?: "Trusted Contact"
                    notificationHelper.showInstantVoiceLaunchNotification(
                        callId = ringingIncoming.id,
                        callerName = callerName
                    )
                    scope.launch {
                        runWithShortWakeLock("InstantVoiceConnect") {
                            if (!_isAppInForeground.value) {
                                TelecomCallHelper.registerIncomingSelfManagedCall(
                                    context = appContext,
                                    callId = ringingIncoming.id,
                                    callerName = callerName,
                                    isVideo = false,
                                    isInstantVoice = true
                                )
                                withTimeoutOrNull(350L) {
                                    _isAppInForeground.first { it }
                                }
                            }
                            autoAcceptInstantVoiceCall(uid, ringingIncoming, peer)
                        }
                    }
                }
                return
            } else if (!autoAcceptedCallIds.contains(ringingIncoming.id)) {
                activeIncomingRingingCallIds.add(ringingIncoming.id)
                _incomingCall.value = CallHistoryItem(
                    call = ringingIncoming,
                    peerProfile = peer,
                    isOutgoing = false,
                    timestampMillis = ringingIncoming.createdAt?.toDate()?.time ?: nowMs
                )
                callTonePlayer.startIncomingRingtone()
                if (notifiedCallIds.add(ringingIncoming.id) && (settings?.callNotificationsEnabled != false)) {
                    notificationHelper.showIncomingCallNotification(
                        callId = ringingIncoming.id,
                        callerName = peer?.displayName ?: "WhatChat Contact",
                        isVideo = ringingIncoming.callType == "VIDEO"
                    )
                }
            }
        } else {
            val previousIncoming = _incomingCall.value
            if (previousIncoming != null) {
                notificationHelper.cancelCallNotification(previousIncoming.call.id)
                _incomingCall.value = null
                if (_activeCall.value == null) {
                    callTonePlayer.stopAll()
                }
            }
        }

        // 2. Sync active call status if remote answered or ended
        val currentActive = _activeCall.value
        if (currentActive != null) {
            val remote = calls.firstOrNull { it.id == currentActive.call.id }
            if (remote != null) {
                if (remote.status in listOf("ENDED", "DECLINED", "MISSED")) {
                    cleanupActiveCallResources()
                    _activeCall.value = null
                    if (remote.status == "DECLINED") {
                        if (remote.callType == "INSTANT_AUDIO") {
                            emitSnackbar("Phone is locked")
                        } else {
                            emitSnackbar("Call declined")
                        }
                    }
                } else if (remote.status != currentActive.call.status) {
                    if (remote.status == "ACTIVE") {
                        callTonePlayer.stopAll()
                        notificationHelper.cancelCallNotification(remote.id)
                        startCallTimer()
                        CallForegroundService.start(
                            context = appContext,
                            callId = remote.id,
                            peerName = currentActive.peerProfile?.displayName ?: "Contact",
                            isVideo = remote.callType == "VIDEO",
                            isInstantVoice = remote.callType == "INSTANT_AUDIO"
                        )
                    }
                    _activeCall.update { it?.copy(call = remote) }
                }
            }
        }

        // 3. Missed call notifications (for fresh incoming calls that were not answered or dismissed)
        val persistedNotifiedCalls = loadNotifiedCallIds(uid)
        calls.filter {
            val ageMs = nowMs - (it.createdAt?.toDate()?.time ?: nowMs)
            val wasTrackedOrFresh = activeIncomingRingingCallIds.remove(it.id) ||
                !autoAcceptedCallIds.contains(it.id)
            it.calleeUid == uid &&
                it.status == "MISSED" &&
                ageMs in 0L..60_000L &&
                wasTrackedOrFresh &&
                !locallyDismissedCallIds.contains(it.id) &&
                !persistedNotifiedCalls.contains("missed_${it.id}") &&
                notifiedCallIds.add("missed_${it.id}")
        }.forEach { missed ->
            persistedNotifiedCalls.add("missed_${missed.id}")
            saveNotifiedCallIds(uid, persistedNotifiedCalls)
            TelecomCallHelper.endCall(missed.id, localDisconnect = false)
            notificationHelper.cancelCallNotification(missed.id)
            val peerName = resolvePeerDisplayName(missed.callerUid)
            if (settings?.callNotificationsEnabled != false && !_isAppInForeground.value) {
                notificationHelper.showMissedCallNotification(
                    callId = missed.id,
                    callerName = peerName,
                    isVideo = missed.callType == "VIDEO"
                )
            }
        }
    }

    fun startCall(conversationId: String, peerUid: String, callType: String) {
        val uid = activeUserUid ?: return
        if (_activeCall.value != null || !isStartingCall.compareAndSet(false, true)) {
            return
        }

        val isVideo = callType == "VIDEO"
        val isInstantVoice = callType == "INSTANT_AUDIO"
        val speakerDefault = isVideo || isInstantVoice
        val pendingId = "pending_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        activeStartingToken = pendingId
        val participants = if (uid == peerUid) listOf(uid) else listOf(uid, peerUid).sorted()
        val optimisticSession = CallSession(
            id = pendingId,
            conversationId = conversationId,
            callerUid = uid,
            calleeUid = peerUid,
            participantUids = participants,
            callType = callType,
            status = "RINGING"
        )
        // Show ActiveCallScreen immediately on first tap so user never double/quadruple taps
        _activeCall.value = ActiveCallUiState(
            call = optimisticSession,
            peerProfile = _profileCache.value[peerUid],
            isOutgoing = true,
            isSpeakerOn = speakerDefault,
            isCameraEnabled = isVideo
        )

        outgoingCallJob = scope.launch {
            var createdCallId: String? = null
            try {
                cleanupActiveCallResources()
                val peer = resolvePeerProfile(peerUid)
                _activeCall.update { current ->
                    if (current?.call?.id == pendingId) current.copy(peerProfile = peer) else current
                }

                if (peerUid == uid) {
                    webRtcManager.startSelfPreview(isVideo = isVideo)
                    repository.startCallSession(conversationId, peerUid, callType, offerSdp = null)
                        .onSuccess { session ->
                            createdCallId = session.id
                            if (!isActive || _activeCall.value == null) {
                                repository.finishCallSession(session.id, "ENDED", 0L)
                                return@onSuccess
                            }
                            _activeCall.value = ActiveCallUiState(
                                call = session,
                                peerProfile = peer,
                                isOutgoing = true,
                                isSpeakerOn = speakerDefault,
                                isCameraEnabled = isVideo
                            )
                            delay(500L)
                            repository.acceptCallSession(session.id, "v=0\r\ns=SelfTest")
                            _activeCall.update { it?.copy(call = session.copy(status = "ACTIVE")) }
                            startCallTimer()
                            CallForegroundService.start(
                                context = appContext,
                                callId = session.id,
                                peerName = peer?.displayName ?: "Saved Notes",
                                isVideo = isVideo,
                                isInstantVoice = false
                            )
                        }
                        .onFailure {
                            cleanupActiveCallResources()
                            _activeCall.value = null
                            emitSnackbar(friendlyError(it, "Unable to start call"))
                        }
                    return@launch
                }

                val pendingLocalIce = mutableListOf<IceCandidate>()
                var activeCallId: String? = null
                val iceBufferLock = Any()

                val offerResult = withTimeoutOrNull(WEBRTC_SETUP_TIMEOUT_MS) {
                    webRtcManager.createOutgoingOffer(
                        isVideo = isVideo,
                        speakerDefault = speakerDefault
                    ) { candidate ->
                        val cid = synchronized(iceBufferLock) {
                            if (activeCallId == null) {
                                pendingLocalIce.add(candidate)
                                null
                            } else activeCallId
                        }
                        if (cid != null) {
                            scope.launch {
                                repository.addIceCandidate(
                                    callId = cid,
                                    participantUids = participants,
                                    sdpMid = candidate.sdpMid ?: "0",
                                    sdpMLineIndex = candidate.sdpMLineIndex,
                                    candidate = candidate.sdp
                                )
                            }
                        }
                    }
                } ?: Result.failure(IllegalStateException("Call media setup timed out. Please try again."))

                if (!isActive || _activeCall.value == null) {
                    cleanupActiveCallResources()
                    return@launch
                }

                val offerSdp = offerResult.getOrElse { err ->
                    cleanupActiveCallResources()
                    _activeCall.value = null
                    emitSnackbar(friendlyError(err, "Could not start call media"))
                    return@launch
                }

                repository.startCallSession(conversationId, peerUid, callType, offerSdp = offerSdp)
                    .onSuccess { session ->
                        createdCallId = session.id
                        if (!isActive || _activeCall.value == null) {
                            repository.finishCallSession(session.id, "MISSED", 0L)
                            cleanupActiveCallResources()
                            return@onSuccess
                        }
                        val toUpload = synchronized(iceBufferLock) {
                            activeCallId = session.id
                            val copy = pendingLocalIce.toList()
                            pendingLocalIce.clear()
                            copy
                        }
                        _activeCall.value = ActiveCallUiState(
                            call = session,
                            peerProfile = peer,
                            isOutgoing = true,
                            isSpeakerOn = speakerDefault,
                            isCameraEnabled = isVideo
                        )
                        if (isInstantVoice) {
                            callTonePlayer.playInstantDropInChime()
                        } else {
                            callTonePlayer.startOutgoingRingback()
                        }
                        CallForegroundService.start(
                            context = appContext,
                            callId = session.id,
                            peerName = peer?.displayName ?: "Contact",
                            isVideo = isVideo,
                            isInstantVoice = isInstantVoice
                        )
                        toUpload.forEach { candidate ->
                            scope.launch {
                                repository.addIceCandidate(
                                    callId = session.id,
                                    participantUids = participants,
                                    sdpMid = candidate.sdpMid ?: "0",
                                    sdpMLineIndex = candidate.sdpMLineIndex,
                                    candidate = candidate.sdp
                                )
                            }
                        }
                        startWebRtcSignalingObservers(uid, session.id, isCaller = true)
                        startOutgoingRingTimeout(session.id)
                    }
                    .onFailure { err ->
                        cleanupActiveCallResources()
                        _activeCall.value = null
                        emitSnackbar(friendlyError(err, "Unable to start call"))
                    }
            } catch (e: CancellationException) {
                createdCallId?.let { cid ->
                    scope.launch(Dispatchers.IO) {
                        repository.finishCallSession(cid, "MISSED", 0L)
                    }
                }
                cleanupActiveCallResources()
                _activeCall.value = null
                throw e
            } finally {
                if (activeStartingToken == pendingId) {
                    activeStartingToken = null
                    isStartingCall.set(false)
                }
            }
        }
    }

    private fun startOutgoingRingTimeout(callId: String) {
        outgoingRingTimeoutJob?.cancel()
        outgoingRingTimeoutJob = scope.launch {
            delay(OUTGOING_RING_TIMEOUT_MS)
            val current = _activeCall.value
            if (current != null && current.call.id == callId && current.call.status == "RINGING" && current.isOutgoing) {
                cleanupActiveCallResources()
                _activeCall.value = null
                repository.finishCallSession(callId, "MISSED", 0L)
                emitSnackbar("No answer")
            }
        }
    }

    private suspend fun autoAcceptInstantVoiceCall(
        uid: String,
        call: CallSession,
        peer: PublicProfile?
    ) {
        val peerName = peer?.displayName ?: "Trusted Contact"
        val inForeground = _isAppInForeground.value
        val hasTelecomSession = TelecomCallHelper.isCallActiveInTelecom(call.id)
        val fgsStarted = CallForegroundService.startAndAwaitRunning(
            context = appContext,
            callId = call.id,
            peerName = peerName,
            isVideo = false,
            isInstantVoice = true
        )

        // On Android 11+, if we're in the background AND CallForegroundService could not actually promote to foreground
        // (even if Telecom registered), avoid connecting a silently-muted call; fall back to ringing incoming call notification.
        if (!inForeground && !fgsStarted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Log.w(TAG, "Background mic/FGS unavailable for instant call ${call.id} (telecom=$hasTelecomSession); falling back to incoming ring")
            TelecomCallHelper.endCall(call.id, localDisconnect = false)
            notificationHelper.cancelCallNotification(call.id)
            activeIncomingRingingCallIds.add(call.id)
            _incomingCall.value = CallHistoryItem(
                call = call,
                peerProfile = peer,
                isOutgoing = false,
                timestampMillis = call.createdAt?.toDate()?.time ?: System.currentTimeMillis()
            )
            callTonePlayer.startIncomingRingtone()
            if (notifiedCallIds.add(call.id)) {
                notificationHelper.showIncomingCallNotification(
                    callId = call.id,
                    callerName = peerName,
                    isVideo = false
                )
            }
            return
        }

        cleanupActiveCallResources()
        _incomingCall.value = null

        _activeCall.value = ActiveCallUiState(
            call = call,
            peerProfile = peer,
            isOutgoing = false,
            isMuted = false,
            isSpeakerOn = true,
            isCameraEnabled = false
        )

        val participants = call.participantUids.ifEmpty {
            listOf(call.callerUid, call.calleeUid).sorted()
        }

        val offerSdp = call.offerSdp?.takeIf { it.contains("v=0") && it.contains("m=") }
            ?: withTimeoutOrNull(5000L) {
                repository.observeCallSession(call.id, uid)
                    .firstOrNull { session ->
                        val sdp = session?.offerSdp
                        !sdp.isNullOrBlank() && sdp.contains("m=")
                    }?.offerSdp
            }

        if (offerSdp.isNullOrBlank()) {
            cleanupActiveCallResources()
            _activeCall.value = null
            repository.finishCallSession(call.id, "MISSED", 0L)
            emitSnackbar("Instant voice offer expired or unavailable.")
            return
        }

        val answerResult = webRtcManager.acceptIncomingOffer(
            offerSdp = offerSdp,
            isVideo = false,
            speakerDefault = true
        ) { candidate ->
            scope.launch {
                repository.addIceCandidate(
                    callId = call.id,
                    participantUids = participants,
                    sdpMid = candidate.sdpMid ?: "0",
                    sdpMLineIndex = candidate.sdpMLineIndex,
                    candidate = candidate.sdp
                )
            }
        }

        val answerSdp = answerResult.getOrElse { err ->
            cleanupActiveCallResources()
            _activeCall.value = null
            emitSnackbar(friendlyError(err, "Could not connect instant voice"))
            return
        }

        repository.acceptCallSession(call.id, answerSdp)
            .onSuccess {
                TelecomCallHelper.markCallActive(call.id)
                _activeCall.update { current ->
                    current?.copy(
                        call = call.copy(status = "ACTIVE", answerSdp = answerSdp),
                        isSpeakerOn = true
                    )
                }
                startWebRtcSignalingObservers(uid, call.id, isCaller = false)
                startCallTimer()
                if (!fgsStarted || !CallForegroundService.isServiceRunning) {
                    CallForegroundService.start(
                        context = appContext,
                        callId = call.id,
                        peerName = peerName,
                        isVideo = false,
                        isInstantVoice = true
                    )
                }
            }
            .onFailure { err ->
                cleanupActiveCallResources()
                _activeCall.value = null
                emitSnackbar(friendlyError(err, "Could not connect instant voice"))
            }
    }

    fun acceptIncomingCall(item: CallHistoryItem) {
        val uid = activeUserUid ?: return
        scope.launch {
            callTonePlayer.stopAll()
            cleanupActiveCallResources()
            notificationHelper.cancelCallNotification(item.call.id)
            val isVideo = item.call.callType == "VIDEO"
            val isInstantVoice = item.call.callType == "INSTANT_AUDIO"
            val speakerDefault = isVideo || isInstantVoice
            val callId = item.call.id
            val participants = item.call.participantUids.ifEmpty {
                listOf(item.call.callerUid, item.call.calleeUid).sorted()
            }

            val offerSdp = item.call.offerSdp?.takeIf { it.contains("v=0") && it.contains("m=") }
                ?: withTimeoutOrNull(5000L) {
                    repository.observeCallSession(callId, uid)
                        .firstOrNull { session ->
                            val sdp = session?.offerSdp
                            !sdp.isNullOrBlank() && sdp.contains("m=")
                        }?.offerSdp
                }

            if (offerSdp.isNullOrBlank()) {
                emitSnackbar("Call offer expired or unavailable.")
                repository.finishCallSession(callId, "MISSED", 0L)
                _incomingCall.value = null
                return@launch
            }

            val answerResult = webRtcManager.acceptIncomingOffer(
                offerSdp = offerSdp,
                isVideo = isVideo,
                speakerDefault = speakerDefault
            ) { candidate ->
                scope.launch {
                    repository.addIceCandidate(
                        callId = callId,
                        participantUids = participants,
                        sdpMid = candidate.sdpMid ?: "0",
                        sdpMLineIndex = candidate.sdpMLineIndex,
                        candidate = candidate.sdp
                    )
                }
            }

            val answerSdp = answerResult.getOrElse { err ->
                cleanupActiveCallResources()
                emitSnackbar(friendlyError(err, "Could not connect call audio/video"))
                return@launch
            }

            repository.acceptCallSession(callId, answerSdp)
                .onSuccess {
                    _incomingCall.value = null
                    _activeCall.value = ActiveCallUiState(
                        call = item.call.copy(status = "ACTIVE", answerSdp = answerSdp),
                        peerProfile = item.peerProfile,
                        isOutgoing = false,
                        isSpeakerOn = speakerDefault,
                        isCameraEnabled = isVideo
                    )
                    startWebRtcSignalingObservers(uid, callId, isCaller = false)
                    startCallTimer()
                    CallForegroundService.start(
                        context = appContext,
                        callId = callId,
                        peerName = item.peerProfile?.displayName ?: "Contact",
                        isVideo = isVideo,
                        isInstantVoice = isInstantVoice
                    )
                }
                .onFailure { err ->
                    cleanupActiveCallResources()
                    emitSnackbar(friendlyError(err, "Could not accept call"))
                }
        }
    }

    suspend fun acceptCallById(callId: String) {
        val uid = activeUserUid ?: auth.currentUser?.uid ?: return
        val existingIncoming = _incomingCall.value?.takeIf { it.call.id == callId }
        if (existingIncoming != null) {
            acceptIncomingCall(existingIncoming)
            return
        }
        val session = _rawCalls.value.firstOrNull { it.id == callId }
            ?: withTimeoutOrNull(3000L) {
                repository.observeCallSession(callId, uid).firstOrNull { it != null }
            } ?: return
        if (session.status != "RINGING" || session.calleeUid != uid) return
        val peer = resolvePeerProfile(session.callerUid)
        acceptIncomingCall(
            CallHistoryItem(
                call = session,
                peerProfile = peer,
                isOutgoing = false,
                timestampMillis = session.createdAt?.toDate()?.time ?: System.currentTimeMillis()
            )
        )
    }

    suspend fun declineCallById(callId: String) {
        callTonePlayer.stopAll()
        TelecomCallHelper.endCall(callId, localDisconnect = true)
        notificationHelper.cancelCallNotification(callId)
        locallyDismissedCallIds.add(callId)
        activeIncomingRingingCallIds.remove(callId)
        repository.finishCallSession(callId, "DECLINED", 0L)
        if (_incomingCall.value?.call?.id == callId) {
            _incomingCall.value = null
        }
    }

    suspend fun endActiveCallById(callId: String) {
        val current = _activeCall.value
        if (current != null && current.call.id == callId) {
            endActiveCall()
        } else {
            callTonePlayer.stopAll()
            TelecomCallHelper.endCall(callId, localDisconnect = true)
            notificationHelper.cancelCallNotification(callId)
            locallyDismissedCallIds.add(callId)
            activeIncomingRingingCallIds.remove(callId)
            CallForegroundService.stop(appContext)
            repository.finishCallSession(callId, "ENDED", 0L)
        }
    }

    fun declineIncomingCall(item: CallHistoryItem) {
        scope.launch {
            declineCallById(item.call.id)
        }
    }

    fun endActiveCall() {
        val current = _activeCall.value ?: return
        outgoingCallJob?.cancel()
        outgoingCallJob = null
        outgoingRingTimeoutJob?.cancel()
        outgoingRingTimeoutJob = null
        activeStartingToken = null
        isStartingCall.set(false)
        cleanupActiveCallResources()
        _activeCall.value = null
        if (!current.call.id.startsWith("pending_")) {
            locallyDismissedCallIds.add(current.call.id)
            activeIncomingRingingCallIds.remove(current.call.id)
            scope.launch {
                val terminal = if (current.call.status == "RINGING" && current.isOutgoing) "MISSED" else "ENDED"
                repository.finishCallSession(current.call.id, terminal, current.elapsedSeconds)
            }
        }
    }

    fun toggleCallMute() {
        val nextMuted = !(_activeCall.value?.isMuted ?: false)
        webRtcManager.setMicrophoneMuted(nextMuted)
        _activeCall.update { it?.copy(isMuted = nextMuted) }
    }

    fun toggleCallSpeaker() {
        val nextSpeaker = !(_activeCall.value?.isSpeakerOn ?: false)
        webRtcManager.setSpeakerphoneEnabled(nextSpeaker)
        _activeCall.update { it?.copy(isSpeakerOn = nextSpeaker) }
    }

    fun toggleCallCamera() {
        val nextEnabled = !(_activeCall.value?.isCameraEnabled ?: true)
        webRtcManager.setCameraEnabled(nextEnabled)
        _activeCall.update { it?.copy(isCameraEnabled = nextEnabled) }
    }

    fun switchCallCamera() {
        webRtcManager.switchCamera { isFront ->
            _activeCall.update { it?.copy(isFrontCamera = isFront) }
        }
    }

    fun toggleCallPip() {
        _activeCall.update { it?.copy(isPipMinimized = !it.isPipMinimized) }
    }

    private fun startWebRtcSignalingObservers(uid: String, callId: String, isCaller: Boolean) {
        callSignalingJob?.cancel()
        iceObserverJob?.cancel()
        processedRemoteIceIds.clear()
        remoteAnswerApplied = !isCaller

        callSignalingJob = scope.launch {
            repository.observeCallSession(callId, uid)
                .retryWithBackoff("observeCallSession")
                .catch { error ->
                    unwrapFirestoreFlowError<CallSession?>(error, "Call signaling stream interrupted")
                }
                .collect { remote ->
                    if (remote == null) return@collect
                    if (isCaller && !remoteAnswerApplied && !remote.answerSdp.isNullOrBlank()) {
                        remoteAnswerApplied = true
                        outgoingRingTimeoutJob?.cancel()
                        callTonePlayer.stopAll()
                        webRtcManager.applyRemoteAnswer(remote.answerSdp)
                    }
                    if (remote.status in listOf("ENDED", "DECLINED", "MISSED")) {
                        outgoingRingTimeoutJob?.cancel()
                        cleanupActiveCallResources()
                        _activeCall.value = null
                        if (remote.status == "DECLINED") {
                            if (remote.callType == "INSTANT_AUDIO") {
                                emitSnackbar("Phone is locked")
                            } else {
                                emitSnackbar("Call declined")
                            }
                        }
                    } else {
                        _activeCall.update { current ->
                            if (current?.call?.id == remote.id) current.copy(call = remote) else current
                        }
                        if (remote.status == "ACTIVE") {
                            outgoingRingTimeoutJob?.cancel()
                            callTonePlayer.stopAll()
                            notificationHelper.cancelCallNotification(remote.id)
                            if (callTimerJob == null) startCallTimer()
                        }
                    }
                }
        }

        iceObserverJob = scope.launch {
            repository.observeIceCandidates(callId, uid)
                .retryWithBackoff("observeIceCandidates")
                .catch { error ->
                    unwrapFirestoreFlowError<List<com.example.data.IceCandidateDoc>>(error, "ICE stream interrupted")
                }
                .collect { candidates ->
                    candidates.forEach { cand ->
                        if (cand.senderUid != uid && processedRemoteIceIds.add(cand.id)) {
                            webRtcManager.addRemoteIceCandidate(
                                sdpMid = cand.sdpMid,
                                sdpMLineIndex = cand.sdpMLineIndex,
                                candidate = cand.candidate
                            )
                        }
                    }
                }
        }
    }

    private fun startCallTimer() {
        if (callTimerJob?.isActive == true) return
        callTimerJob = scope.launch {
            while (true) {
                delay(1000L)
                _activeCall.update { it?.copy(elapsedSeconds = it.elapsedSeconds + 1L) }
            }
        }
    }

    private fun stopCallTimer() {
        callTimerJob?.cancel()
        callTimerJob = null
    }

    private fun cleanupActiveCallResources() {
        val currentCallId = _activeCall.value?.call?.id
        outgoingRingTimeoutJob?.cancel()
        outgoingRingTimeoutJob = null
        callTonePlayer.stopAll()
        stopCallTimer()
        callSignalingJob?.cancel()
        callSignalingJob = null
        iceObserverJob?.cancel()
        iceObserverJob = null
        processedRemoteIceIds.clear()
        remoteAnswerApplied = false
        webRtcManager.endSession()
        CallForegroundService.stop(appContext)
        if (currentCallId != null) {
            TelecomCallHelper.endCall(currentCallId, localDisconnect = true)
            notificationHelper.cancelCallNotification(currentCallId)
        }
    }

    // -------------------------------------------------------------------------
    // Profile Helpers & Sign-Out Cleanup
    // -------------------------------------------------------------------------

    fun cacheProfile(profile: PublicProfile) {
        _profileCache.update { updated ->
            (updated + (profile.userId to profile)).also { map ->
                activeUserUid?.let { localCache?.saveProfileCache(it, map) }
            }
        }
    }

    fun fetchPeerProfileIfNeeded(peerUid: String) {
        val uid = activeUserUid ?: return
        if (peerUid.isBlank() || peerUid == uid) return
        observedPeerProfileJobs.computeIfAbsent(peerUid) {
            scope.launch(Dispatchers.IO) {
                repository.observePublicProfile(peerUid)
                    .retryWithBackoff("observePeerProfile")
                    .catch { }
                    .collect { profile ->
                        if (profile != null) {
                            _profileCache.update { updated ->
                                (updated + (peerUid to profile)).also { map ->
                                    localCache?.saveProfileCache(uid, map)
                                }
                            }
                        }
                    }
            }
        }
    }

    private suspend fun resolvePeerProfile(peerUid: String): PublicProfile? {
        return _profileCache.value[peerUid]
            ?: repository.getPublicProfile(peerUid).getOrNull()?.also { p ->
                _profileCache.update { it + (p.userId to p) }
            }
    }

    private suspend fun resolvePeerDisplayName(peerUid: String): String {
        val cached = _profileCache.value[peerUid]?.displayName
        if (!cached.isNullOrBlank()) return cached
        return resolvePeerProfile(peerUid)?.displayName ?: "SecureChat Contact"
    }

    fun setLocalIdentity(identity: LocalIdentityState) {
        _localIdentity.value = identity
    }

    suspend fun prepareForSignOut() {
        val uid = activeUserUid
        presenceHeartbeatJob?.cancel()
        presenceHeartbeatJob = null
        observedPeerProfileJobs.values.forEach { it.cancel() }
        observedPeerProfileJobs.clear()
        cleanupActiveCallResources()
        _activeCall.value = null
        _incomingCall.value = null
        localCache?.clearMemory(uid)
        repository.clearSessionCaches(uid)
        repository.updatePresence(false)
        SecureBackgroundService.stop(appContext)
    }

    // -------------------------------------------------------------------------
    // Local Persistence for Dedup & Background Sync Watermarks
    // -------------------------------------------------------------------------

    private fun getLastSyncedMessageTs(uid: String, conversationId: String): Long =
        prefs.getLong("last_ts_${uid}_$conversationId", 0L)

    private fun setLastSyncedMessageTs(uid: String, conversationId: String, ts: Long) {
        val prev = getLastSyncedMessageTs(uid, conversationId)
        if (ts > prev) {
            prefs.edit().putLong("last_ts_${uid}_$conversationId", ts).apply()
        }
    }

    private fun loadNotifiedMessageIds(uid: String): MutableSet<String> {
        val raw = prefs.getString("notified_ids_$uid", "").orEmpty()
        return if (raw.isBlank()) mutableSetOf()
        else raw.split(',').filter { it.isNotBlank() }.toMutableSet()
    }

    private fun saveNotifiedMessageIds(uid: String, ids: Set<String>) {
        val trimmed = ids.toList().takeLast(MAX_PERSISTED_NOTIFIED_IDS)
        prefs.edit().putString("notified_ids_$uid", trimmed.joinToString(",")).apply()
    }

    private fun loadNotifiedCallIds(uid: String): MutableSet<String> {
        val raw = prefs.getString("notified_calls_$uid", "").orEmpty()
        return if (raw.isBlank()) mutableSetOf()
        else raw.split(',').filter { it.isNotBlank() }.toMutableSet()
    }

    private fun saveNotifiedCallIds(uid: String, ids: Set<String>) {
        val trimmed = ids.toList().takeLast(200)
        prefs.edit().putString("notified_calls_$uid", trimmed.joinToString(",")).apply()
    }

    private suspend inline fun runWithShortWakeLock(tag: String, crossinline block: suspend () -> Unit) {
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SecureChat:$tag")?.apply {
                setReferenceCounted(false)
                acquire(10_000L)
            }
        }.getOrNull()
        try {
            block()
        } finally {
            runCatching {
                if (wakeLock?.isHeld == true) wakeLock.release()
            }
        }
    }

    private fun emitSnackbar(message: String) {
        _snackbarEvents.tryEmit(message)
    }

    private fun friendlyError(error: Throwable?, fallback: String): String {
        val msg = error?.message ?: return fallback
        return when {
            msg.contains("PERMISSION_DENIED", ignoreCase = true) ->
                "Unable to access this conversation right now. Please sign out and sign in again if this persists."
            msg.contains("UNAVAILABLE", ignoreCase = true) || msg.contains("Unable to resolve host", ignoreCase = true) ->
                "No internet connection. Please check your network and try again."
            else -> msg
        }
    }

    private fun <T> Flow<T>.retryWithBackoff(streamName: String): Flow<T> = retryWhen { cause, attempt ->
        val firestoreError = generateSequence(cause) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && cause is CancellationException) return@retryWhen false

        val code = firestoreError?.code
        val isHardDenied = code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
            code == FirebaseFirestoreException.Code.INVALID_ARGUMENT
        if (isHardDenied && attempt >= 1L) return@retryWhen false

        val backoffMs = (1_000L shl attempt.toInt().coerceAtMost(4)).coerceAtMost(15_000L)
        Log.w(TAG, "Stream $streamName interrupted ($code), retrying in ${backoffMs}ms (attempt=$attempt)")
        delay(backoffMs)
        true
    }

    private fun <T> unwrapFirestoreFlowError(error: Throwable, fallback: String): UiState<T> {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val rootError = firestoreError ?: error
        Log.w(TAG, fallback, rootError)
        return UiState.Error(friendlyError(rootError, fallback))
    }

    companion object {
        private const val TAG = "SessionCoordinator"
        private const val PREFS_NAME = "securechat_bg_state"
        private const val MAX_PERSISTED_NOTIFIED_IDS = 250
        private const val PRESENCE_HEARTBEAT_MS = 30_000L
        private const val PRESENCE_UI_TICK_MS = 15_000L
        private const val WEBRTC_SETUP_TIMEOUT_MS = 8_000L
        private const val OUTGOING_RING_TIMEOUT_MS = 45_000L
        private const val INCOMING_RING_MAX_AGE_MS = 60_000L
        private const val STALE_OUTGOING_CALL_CLEANUP_MS = 10_000L
    }
}
