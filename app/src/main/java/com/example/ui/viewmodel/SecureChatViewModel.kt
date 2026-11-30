package com.example.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.crypto.LocalIdentityState
import com.example.data.AttachmentMeta
import com.example.data.BlockedUser
import com.example.data.CallHistoryItem
import com.example.data.CallSession
import com.example.data.ChatPreference
import com.example.data.Conversation
import com.example.data.ConversationListItem
import com.example.data.DecryptedMessage
import com.example.data.EncryptedMessage
import com.example.data.MediaCryptoHelper
import com.example.data.MessagePayload
import com.example.data.PublicKeyBundle
import com.example.data.PublicProfile
import com.example.data.UiState
import com.example.data.UserContact
import com.example.data.UserDevice
import com.example.data.UserPrivate
import com.example.service.SecureBackgroundService
import com.example.session.SecureChatSessionCoordinator
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.webrtc.EglBase
import org.webrtc.VideoTrack
import java.util.UUID

enum class MainTab { CHATS, CALLS, CONTACTS, SETTINGS }
enum class ChatFilter { ALL, UNREAD, ARCHIVED }

typealias ActiveCallUiState = com.example.data.ActiveCallUiState

data class SafetyNumberInfo(
    val peerName: String,
    val peerUsername: String,
    val safetyNumber: String,
    val algorithm: String,
    val peerKeyFingerprint: String,
    val verifiedSignature: Boolean
)

class SecureChatViewModel(
    private val appContext: Context,
    private val coordinator: SecureChatSessionCoordinator,
    val currentUserId: String
) : ViewModel() {

    private val repository = coordinator.repository
    private val webRtcManager = coordinator.webRtcManager

    val eglBaseContext: EglBase.Context
        get() = webRtcManager.eglBaseContext
    val localVideoTrack: StateFlow<VideoTrack?> = webRtcManager.localVideoTrack
    val remoteVideoTrack: StateFlow<VideoTrack?> = webRtcManager.remoteVideoTrack
    val callIceStatus: StateFlow<String> = webRtcManager.iceConnectionState

    private val _selectedTab = MutableStateFlow(MainTab.CHATS)
    val selectedTab: StateFlow<MainTab> = _selectedTab.asStateFlow()

    private val _chatFilter = MutableStateFlow(ChatFilter.ALL)
    val chatFilter: StateFlow<ChatFilter> = _chatFilter.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedConversationId = MutableStateFlow<String?>(null)
    val selectedConversationId: StateFlow<String?> = _selectedConversationId.asStateFlow()

    private val _optimisticConversation = MutableStateFlow<ConversationListItem?>(null)
    val optimisticConversation: StateFlow<ConversationListItem?> = _optimisticConversation.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    val localIdentity: StateFlow<LocalIdentityState?> = coordinator.localIdentity
    val profileCache: StateFlow<Map<String, PublicProfile>> = coordinator.profileCache
    val presenceClockMillis: StateFlow<Long> = coordinator.presenceClockMillis
    val isBackgroundServiceRunning: StateFlow<Boolean> = coordinator.isBackgroundServiceRunning
    val isNetworkAvailable: StateFlow<Boolean> = coordinator.isNetworkAvailable

    // Attachment decrypted cache & transfer progress
    private val _decryptedMediaCache = MutableStateFlow<Map<String, ByteArray>>(emptyMap())
    val decryptedMediaCache: StateFlow<Map<String, ByteArray>> = _decryptedMediaCache.asStateFlow()

    private val _uploadProgress = MutableStateFlow<Float?>(null)
    val uploadProgress: StateFlow<Float?> = _uploadProgress.asStateFlow()

    private val _downloadingAttachmentIds = MutableStateFlow<Map<String, Float>>(emptyMap())
    val downloadingAttachmentIds: StateFlow<Map<String, Float>> = _downloadingAttachmentIds.asStateFlow()

    // Username search result
    private val _usernameSearchResult = MutableStateFlow<PublicProfile?>(null)
    val usernameSearchResult: StateFlow<PublicProfile?> = _usernameSearchResult.asStateFlow()

    private val _usernameSearchStatus = MutableStateFlow<String?>(null)
    val usernameSearchStatus: StateFlow<String?> = _usernameSearchStatus.asStateFlow()

    private val _isSearchingUsername = MutableStateFlow(false)
    val isSearchingUsername: StateFlow<Boolean> = _isSearchingUsername.asStateFlow()

    // Profile onboarding submission state
    private val _isSavingProfile = MutableStateFlow(false)
    val isSavingProfile: StateFlow<Boolean> = _isSavingProfile.asStateFlow()

    // Active conversation messages + optimistic outgoing queue
    private val _activeMessages = MutableStateFlow<UiState<List<DecryptedMessage>>>(UiState.Success(emptyList()))
    val activeMessages: StateFlow<UiState<List<DecryptedMessage>>> = _activeMessages.asStateFlow()

    private val _pendingMessages = MutableStateFlow<Map<String, List<DecryptedMessage>>>(emptyMap())
    private val _optimisticVanishStates = MutableStateFlow<Map<String, Long>>(emptyMap())

    private var messagesJob: Job? = null
    private var disappearingSweepJob: Job? = null
    private var typingIdleJob: Job? = null
    private var lastTypingConvId: String? = null
    private var lastTypingSentState: Boolean = false
    private var lastTypingSentAtMs: Long = 0L

    val activeCall: StateFlow<ActiveCallUiState?> = coordinator.activeCall
    val incomingCall: StateFlow<CallHistoryItem?> = coordinator.incomingCall

    private val _safetyNumberInfo = MutableStateFlow<SafetyNumberInfo?>(null)
    val safetyNumberInfo: StateFlow<SafetyNumberInfo?> = _safetyNumberInfo.asStateFlow()

    val userPrivateState: StateFlow<UiState<UserPrivate?>> = coordinator.userPrivateState
    val myPublicProfile: StateFlow<PublicProfile?> = coordinator.myPublicProfile
    val contacts: StateFlow<List<UserContact>> = coordinator.contacts
    val devices: StateFlow<List<UserDevice>> = coordinator.devices
    val blockedUsers: StateFlow<List<BlockedUser>> = coordinator.blockedUsers
    val trustedCallerUids: StateFlow<Set<String>> = coordinator.trustedCallerUids

    private val rawConversations: StateFlow<UiState<List<Conversation>>> = coordinator.rawConversations
    private val chatPreferences: StateFlow<Map<String, ChatPreference>> = coordinator.chatPreferences
    private val rawCalls: StateFlow<List<CallSession>> = coordinator.rawCalls

    val conversationItems: StateFlow<UiState<List<ConversationListItem>>> = combine(
        rawConversations,
        chatPreferences,
        profileCache,
        _optimisticVanishStates
    ) { convState, prefs, profiles, optimisticVanish ->
        when (convState) {
            is UiState.Loading -> UiState.Loading
            is UiState.Error -> UiState.Error(convState.message)
            is UiState.Success -> {
                val now = System.currentTimeMillis()
                val items = convState.data.mapNotNull { rawConv ->
                    val conv = optimisticVanish[rawConv.id]?.let { ov ->
                        rawConv.copy(disappearingSeconds = ov)
                    } ?: rawConv
                    val pref = prefs[conv.id] ?: ChatPreference(conversationId = conv.id)
                    if (pref.hidden) return@mapNotNull null
                    val peerUid = conv.participantUids.firstOrNull { it != currentUserId } ?: currentUserId
                    val isSelf = peerUid == currentUserId
                    val peerProfile = profiles[peerUid]
                    if (!isSelf) {
                        coordinator.fetchPeerProfileIfNeeded(peerUid)
                    }
                    val typingFresh = !conv.typingUid.isNullOrBlank() &&
                        conv.typingUid != currentUserId &&
                        (now - (conv.typingUpdatedAt?.toDate()?.time ?: 0L)) < 8000L

                    val cachedPreview = repository.e2ee.getLastCachedPreview(currentUserId, conv.id)
                    val previewText = when {
                        typingFresh -> "typing..."
                        cachedPreview != null -> cachedPreview
                        conv.lastMessageKind == "IMAGE" -> "Photo"
                        conv.lastMessageKind == "FILE" -> "Document"
                        conv.lastMessageKind == "DELETED" -> "Message deleted"
                        conv.lastMessageKind == "TEXT" -> "Message"
                        isSelf -> "Personal notes"
                        else -> "No messages yet"
                    }
                    val ts = conv.lastMessageAt?.toDate()?.time
                        ?: conv.updatedAt?.toDate()?.time
                        ?: conv.createdAt?.toDate()?.time
                        ?: 0L

                    ConversationListItem(
                        conversation = conv,
                        peerProfile = peerProfile,
                        preference = pref,
                        isSelfNotes = isSelf,
                        previewText = previewText,
                        isPeerTyping = typingFresh,
                        lastTimestampMillis = ts
                    )
                }.sortedWith(
                    compareByDescending<ConversationListItem> { it.preference.pinned }
                        .thenByDescending { it.lastTimestampMillis }
                )
                UiState.Success(items)
            }
        }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), UiState.Loading)

    val totalUnreadCount: StateFlow<Int> = conversationItems
        .map { state ->
            (state as? UiState.Success)?.data
                ?.filter { !it.preference.archived && !it.preference.muted }
                ?.sumOf { it.preference.unreadCount.toInt() } ?: 0
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), 0)

    val callHistory: StateFlow<List<CallHistoryItem>> = combine(
        rawCalls,
        profileCache
    ) { calls, profiles ->
        calls.map { call ->
            val isOutgoing = call.callerUid == currentUserId
            val peerUid = if (isOutgoing) call.calleeUid else call.callerUid
            if (peerUid != currentUserId) {
                coordinator.fetchPeerProfileIfNeeded(peerUid)
            }
            CallHistoryItem(
                call = call,
                peerProfile = profiles[peerUid],
                isOutgoing = isOutgoing,
                timestampMillis = call.createdAt?.toDate()?.time ?: 0L
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val canStartInstantVoiceWithPeer: StateFlow<Boolean> = combine(
        selectedConversationId,
        conversationItems
    ) { convId, state ->
        if (convId == null || convId.startsWith("self_")) null
        else (state as? UiState.Success)?.data
            ?.firstOrNull { it.conversation.id == convId }
            ?.conversation?.participantUids
            ?.firstOrNull { it != currentUserId }
    }
        .distinctUntilChanged()
        .flatMapLatest { peerUid ->
            if (peerUid.isNullOrBlank()) flowOf(false)
            else repository.observeMyInstantAccessFromPeer(peerUid, currentUserId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

    init {
        coordinator.ensureListeningForCurrentUser()
        viewModelScope.launch {
            coordinator.snackbarEvents.collect { msg ->
                _snackbarMessage.value = msg
            }
        }
    }

    fun onAppForegroundStateChanged(inForeground: Boolean) {
        coordinator.onAppForegroundStateChanged(inForeground)
    }

    fun ensureBackgroundServiceRunning() {
        SecureBackgroundService.start(appContext)
    }

    fun retryConnection() {
        coordinator.retryConnection()
    }

    fun setInstantVoiceAccess(peerUid: String, enabled: Boolean) {
        if (peerUid == currentUserId) return
        viewModelScope.launch {
            repository.setTrustedCallerAccess(peerUid, enabled)
                .onSuccess {
                    showSnackbar(
                        if (enabled) "Instant voice enabled for this contact"
                        else "Instant voice turned off for this contact"
                    )
                }
                .onFailure { err ->
                    showSnackbar(friendlyError(err, "Could not update instant voice access"))
                }
        }
    }

    // -------------------------------------------------------------------------
    // Navigation & UI State Controls
    // -------------------------------------------------------------------------

    fun selectTab(tab: MainTab) {
        _selectedTab.value = tab
    }

    fun setChatFilter(filter: ChatFilter) {
        _chatFilter.value = filter
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    fun showSnackbar(message: String) {
        _snackbarMessage.value = message
    }

    fun closeConversation() {
        val prevId = _selectedConversationId.value
        _selectedConversationId.value = null
        coordinator.setVisibleConversationId(null)
        messagesJob?.cancel()
        messagesJob = null
        disappearingSweepJob?.cancel()
        disappearingSweepJob = null
        typingIdleJob?.cancel()
        typingIdleJob = null
        if (prevId != null && lastTypingConvId == prevId && lastTypingSentState) {
            lastTypingSentState = false
            viewModelScope.launch(Dispatchers.IO) { repository.updateTypingStatus(prevId, false) }
        }
        lastTypingConvId = null
        lastTypingSentState = false
    }

    fun openConversation(conversationId: String) {
        if (_selectedConversationId.value == conversationId && messagesJob?.isActive == true) {
            coordinator.setVisibleConversationId(conversationId)
            return
        }
        _selectedConversationId.value = conversationId
        _selectedTab.value = MainTab.CHATS
        coordinator.setVisibleConversationId(conversationId)
        coordinator.markConversationAsReadInMemory(conversationId)
        messagesJob?.cancel()

        val memoryCached = coordinator.localCache?.getMemoryMessages(currentUserId, conversationId)
        _activeMessages.value = if (memoryCached != null) {
            UiState.Success(memoryCached)
        } else {
            UiState.Loading
        }

        val peerUidHint = (conversationItems.value as? UiState.Success)?.data
            ?.firstOrNull { it.conversation.id == conversationId }
            ?.conversation?.participantUids?.firstOrNull { it != currentUserId }

        coordinator.markConversationAsReadInMemory(conversationId)
        viewModelScope.launch(Dispatchers.IO) {
            // Let the 240ms slide-in transition finish uninterrupted before background Firestore writes
            delay(260L)
            repository.upsertChatPreference(conversationId, unreadCount = 0L, hidden = false)
            if (peerUidHint != null) {
                repository.warmConversation(currentUserId, peerUidHint)
            }
        }

        messagesJob = viewModelScope.launch {
            val initialLocal = if (memoryCached != null) {
                memoryCached
            } else {
                withContext(Dispatchers.IO) {
                    coordinator.localCache?.loadMessages(currentUserId, conversationId).orEmpty()
                }.also { diskCached ->
                    if (diskCached.isNotEmpty() && _activeMessages.value is UiState.Loading) {
                        val pendingNow = _pendingMessages.value[conversationId].orEmpty()
                        val existingIds = diskCached.mapTo(HashSet(diskCached.size)) { it.id }
                        val extraPending = pendingNow.filterNot { existingIds.contains(it.id) }
                        _activeMessages.value = UiState.Success(diskCached + extraPending)
                    }
                }
            }

            if (initialLocal.isNotEmpty()) {
                // Keep cached frames 100% calm during slide-in animation before starting live Firestore diff
                delay(260L)
            }

            val incrementalCache = HashMap<String, Pair<String, DecryptedMessage>>()
            val markedReadIds = HashSet<String>()

            val decryptedServerFlow = repository.observeEncryptedMessages(conversationId, currentUserId)
                .map<List<EncryptedMessage>, UiState<List<DecryptedMessage>>> { encryptedList ->
                    val pref = chatPreferences.value[conversationId]
                    val clearedAt = pref?.clearedAtMillis ?: 0L
                    val readReceiptsOn = (userPrivateState.value as? UiState.Success)?.data?.readReceiptsEnabled ?: true
                    val canMarkReadNow = coordinator.isAppInForeground.value &&
                        coordinator.visibleConversationId.value == conversationId
                    val unreadToBatch = mutableListOf<String>()

                    val decrypted = encryptedList.mapNotNull { enc ->
                        val ts = enc.createdAt?.toDate()?.time ?: System.currentTimeMillis()
                        if (clearedAt > 0L && ts <= clearedAt) return@mapNotNull null

                        if (canMarkReadNow &&
                            enc.senderUid != currentUserId &&
                            enc.status != "READ" &&
                            readReceiptsOn &&
                            markedReadIds.add(enc.id)
                        ) {
                            unreadToBatch.add(enc.id)
                        }

                        val sig = "${enc.ciphertext.hashCode()}|${enc.deleted}|${enc.edited}|${enc.status}|${enc.reaction}|${enc.readAt?.seconds}|${enc.createdAt?.seconds}"
                        val cached = incrementalCache[enc.id]
                        if (cached != null && cached.first == sig) {
                            return@mapNotNull cached.second
                        }

                        var ok = true
                        val payload = try {
                            repository.e2ee.decryptMessage(currentUserId, enc)
                        } catch (e: Exception) {
                            Log.w(TAG, "Decryption warning for msg ${enc.id}: ${e.message}")
                            ok = false
                            MessagePayload(text = "Unable to decrypt message (session key mismatch)")
                        }

                        val readAtMs = enc.readAt?.toDate()?.time ?: if (enc.status == "READ") (enc.updatedAt?.toDate()?.time ?: ts) else null

                        DecryptedMessage(
                            id = enc.id,
                            conversationId = enc.conversationId,
                            senderUid = enc.senderUid,
                            recipientUid = enc.recipientUid,
                            text = payload.text,
                            messageKind = enc.messageKind,
                            status = enc.status,
                            edited = enc.edited,
                            deleted = enc.deleted,
                            forwarded = payload.forwarded,
                            replyToMessageId = payload.replyToMessageId,
                            replyToPreview = payload.replyToPreview,
                            attachment = payload.attachment,
                            reaction = enc.reaction?.takeIf { it.isNotEmpty() },
                            messageNumber = enc.messageNumber,
                            chainIndex = enc.chainIndex,
                            decryptedSuccessfully = ok && !payload.text.startsWith("🔒") && !payload.text.startsWith("Unable to decrypt"),
                            readAtMillis = readAtMs,
                            timestampMillis = ts,
                            isDisappearing = payload.isDisappearing,
                            vanishSessionId = payload.vanishSessionId
                        ).also { item ->
                            if (item.decryptedSuccessfully) {
                                incrementalCache[enc.id] = sig to item
                            }
                        }
                    }

                    if (unreadToBatch.isNotEmpty()) {
                        viewModelScope.launch(Dispatchers.IO) {
                            repository.markMessagesAsRead(conversationId, unreadToBatch)
                            repository.upsertChatPreference(conversationId, unreadCount = 0L, hidden = false)
                        }
                    }

                    decrypted.lastOrNull { !it.isDisappearing && !it.deleted }?.let { last ->
                        val preview = when {
                            last.messageKind == "IMAGE" -> if (last.text.isNotBlank()) "Photo: ${last.text}" else "Encrypted photo"
                            last.messageKind == "FILE" -> "File: ${last.attachment?.fileName ?: "Document"}"
                            else -> last.text
                        }
                        repository.e2ee.setLastCachedPreview(currentUserId, conversationId, preview)
                    }
                    coordinator.localCache?.saveMessages(currentUserId, conversationId, decrypted)
                    UiState.Success(decrypted)
                }
                .retryWhen { cause, attempt ->
                    val firestoreError = generateSequence(cause) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && cause is CancellationException) return@retryWhen false
                    val code = firestoreError?.code
                    if ((code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                            code == FirebaseFirestoreException.Code.INVALID_ARGUMENT) && attempt >= 1L
                    ) {
                        return@retryWhen false
                    }
                    val backoffMs = (1_000L shl attempt.toInt().coerceAtMost(4)).coerceAtMost(15_000L)
                    delay(backoffMs)
                    true
                }
                .flowOn(Dispatchers.Default)
                .onStart {
                    if (initialLocal.isNotEmpty()) {
                        emit(UiState.Success(initialLocal))
                    }
                }
                .catch { error ->
                    if (_activeMessages.value !is UiState.Success) {
                        emit(unwrapFirestoreFlowError(error, "Failed to load encrypted messages"))
                    }
                }

            combine(decryptedServerFlow, _pendingMessages) { serverState, pendingMap ->
                if (serverState !is UiState.Success) {
                    serverState
                } else {
                    val serverList = serverState.data
                    val pendingForConv = pendingMap[conversationId]
                    if (pendingForConv.isNullOrEmpty()) {
                        serverState
                    } else {
                        val serverIds = HashSet<String>(serverList.size)
                        serverList.forEach { serverIds.add(it.id) }
                        val stillPending = pendingForConv.filterNot { serverIds.contains(it.id) }
                        if (stillPending.size != pendingForConv.size) {
                            _pendingMessages.update { map ->
                                if (stillPending.isEmpty()) map - conversationId
                                else map + (conversationId to stillPending)
                            }
                        }
                        if (stillPending.isEmpty()) {
                            serverState
                        } else {
                            UiState.Success(serverList + stillPending)
                        }
                    }
                }
            }.collect { state ->
                _activeMessages.value = state
            }
        }

        disappearingSweepJob?.cancel()
        disappearingSweepJob = null
    }

    fun openSelfNotes() {
        val convId = repository.conversationIdFor(currentUserId, currentUserId)
        val selfProfile = myPublicProfile.value
        _optimisticConversation.value = ConversationListItem(
            conversation = Conversation(
                id = convId,
                participantUids = listOf(currentUserId),
                createdBy = currentUserId,
                lastMessageKind = "NONE"
            ),
            peerProfile = selfProfile,
            preference = ChatPreference(conversationId = convId),
            isSelfNotes = true,
            previewText = "Personal notes",
            isPeerTyping = false,
            lastTimestampMillis = System.currentTimeMillis()
        )
        openConversation(convId)
        viewModelScope.launch(Dispatchers.IO) {
            repository.ensureConversationExists(currentUserId, currentUserId)
                .onFailure { showSnackbar(friendlyError(it, "Could not sync Saved Notes")) }
        }
    }

    fun startChatWithProfile(profile: PublicProfile) {
        val convId = repository.conversationIdFor(currentUserId, profile.userId)
        val isSelf = profile.userId == currentUserId
        coordinator.cacheProfile(profile)
        _optimisticConversation.value = ConversationListItem(
            conversation = Conversation(
                id = convId,
                participantUids = if (isSelf) listOf(currentUserId) else listOf(currentUserId, profile.userId).sorted(),
                createdBy = currentUserId,
                lastMessageKind = "NONE"
            ),
            peerProfile = profile,
            preference = ChatPreference(conversationId = convId),
            isSelfNotes = isSelf,
            previewText = if (isSelf) "Personal notes" else "",
            isPeerTyping = false,
            lastTimestampMillis = System.currentTimeMillis()
        )
        // Open conversation immediately (0ms lag) while syncing contact & conversation in background
        openConversation(convId)
        viewModelScope.launch(Dispatchers.IO) {
            repository.addContact(profile)
            repository.ensureConversationExists(currentUserId, profile.userId)
                .onFailure { showSnackbar(friendlyError(it, "Could not sync chat")) }
        }
    }

    // -------------------------------------------------------------------------
    // Profile Setup & Updates
    // -------------------------------------------------------------------------

    fun completeProfileSetup(
        username: String,
        displayName: String,
        statusMessage: String,
        avatarBase64: String?
    ) {
        viewModelScope.launch {
            _isSavingProfile.value = true
            repository.completeProfileSetup(username, displayName, statusMessage, avatarBase64)
                .onSuccess { identity ->
                    coordinator.setLocalIdentity(identity)
                    SecureBackgroundService.start(appContext)
                    showSnackbar("SecureChat ID & encryption keys ready")
                }
                .onFailure { err ->
                    showSnackbar(err.message ?: "Profile setup failed")
                }
            _isSavingProfile.value = false
        }
    }

    fun updateProfile(displayName: String, statusMessage: String, avatarBase64: String? = null) {
        viewModelScope.launch {
            repository.updateProfile(displayName, statusMessage, avatarBase64)
                .onSuccess { showSnackbar("Profile updated") }
                .onFailure { showSnackbar(it.message ?: "Failed to update profile") }
        }
    }

    fun updateAvatarFromUri(context: Context, uri: Uri, currentName: String, currentStatus: String) {
        viewModelScope.launch {
            MediaCryptoHelper.prepareAvatarBase64(context, uri)
                .onSuccess { b64 ->
                    updateProfile(currentName, currentStatus, b64)
                }
                .onFailure { showSnackbar(it.message ?: "Could not process photo") }
        }
    }

    // -------------------------------------------------------------------------
    // Messaging Actions (Encrypt, Reply, Edit, Delete, Forward, React, Typing)
    // -------------------------------------------------------------------------

    fun sendMessage(
        conversationId: String,
        peerUid: String,
        text: String,
        replyTo: DecryptedMessage? = null
    ) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (blockedUsers.value.any { it.blockedUid == peerUid }) {
            showSnackbar("Unblock this user to send messages.")
            return
        }

        typingIdleJob?.cancel()
        typingIdleJob = null
        if (lastTypingConvId == conversationId) {
            lastTypingSentState = false
        }

        val vanishSessionId = activeVanishSessionId(conversationId)
        val isDisappearing = vanishSessionId > 0L

        val msgId = "msg_${UUID.randomUUID().toString().replace("-", "").take(18)}"
        val optimistic = DecryptedMessage(
            id = msgId,
            conversationId = conversationId,
            senderUid = currentUserId,
            recipientUid = peerUid,
            text = trimmed,
            messageKind = "TEXT",
            status = "SENDING",
            edited = false,
            deleted = false,
            forwarded = false,
            replyToMessageId = replyTo?.id,
            replyToPreview = replyTo?.text?.take(80),
            attachment = null,
            reaction = null,
            messageNumber = 0,
            chainIndex = 0,
            decryptedSuccessfully = true,
            timestampMillis = System.currentTimeMillis(),
            isDisappearing = isDisappearing,
            vanishSessionId = vanishSessionId
        )
        _pendingMessages.update { map ->
            val current = map[conversationId].orEmpty()
            map + (conversationId to (current + optimistic))
        }

        viewModelScope.launch(Dispatchers.IO) {
            val ensureResult = repository.ensureConversationExists(currentUserId, peerUid, skipIfKnown = true)
            if (ensureResult.isFailure) {
                _pendingMessages.update { map ->
                    val filtered = map[conversationId].orEmpty().filterNot { it.id == msgId }
                    if (filtered.isEmpty()) map - conversationId else map + (conversationId to filtered)
                }
                showSnackbar(friendlyError(ensureResult.exceptionOrNull(), "Could not prepare conversation"))
                return@launch
            }
            val payload = MessagePayload(
                text = trimmed,
                replyToMessageId = replyTo?.id,
                replyToPreview = replyTo?.text?.take(80),
                isDisappearing = isDisappearing,
                vanishSessionId = vanishSessionId
            )
            repository.sendEncryptedMessage(
                conversationId = conversationId,
                peerUid = peerUid,
                payload = payload,
                messageKind = "TEXT",
                msgIdOverride = msgId
            ).onFailure { err ->
                _pendingMessages.update { map ->
                    val filtered = map[conversationId].orEmpty().filterNot { it.id == msgId }
                    if (filtered.isEmpty()) map - conversationId else map + (conversationId to filtered)
                }
                showSnackbar(friendlyError(err, "Failed to encrypt and send message"))
            }
        }
    }

    fun editMessage(conversationId: String, peerUid: String, original: DecryptedMessage, newText: String) {
        if (newText.isBlank()) return
        viewModelScope.launch {
            val existingPayload = MessagePayload(
                text = original.text,
                replyToMessageId = original.replyToMessageId,
                replyToPreview = original.replyToPreview,
                forwarded = original.forwarded,
                attachment = original.attachment,
                isDisappearing = original.isDisappearing,
                vanishSessionId = original.vanishSessionId
            )
            repository.editEncryptedMessage(conversationId, peerUid, original.id, newText, existingPayload)
                .onSuccess { showSnackbar("Message updated") }
                .onFailure { showSnackbar(it.message ?: "Failed to edit message") }
        }
    }

    fun deleteMessage(conversationId: String, messageId: String) {
        viewModelScope.launch {
            repository.deleteEncryptedMessage(conversationId, messageId)
                .onFailure { showSnackbar(it.message ?: "Failed to delete message") }
        }
    }

    private fun activeVanishSessionId(conversationId: String): Long {
        val override = _optimisticVanishStates.value[conversationId]
        if (override != null) return override
        val convItem = (conversationItems.value as? UiState.Success)?.data?.find { it.conversation.id == conversationId }
        return (convItem?.conversation?.disappearingSeconds ?: 0L).coerceAtLeast(0L)
    }

    fun cleanupVanishMessages(conversationId: String) {
        val currentList = (_activeMessages.value as? UiState.Success)?.data ?: return
        val ownVanishMsgs = currentList.filter { it.isDisappearing && !it.deleted && it.senderUid == currentUserId }
        if (ownVanishMsgs.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            cleanupVanishListInBackground(conversationId, ownVanishMsgs)
        }
    }

    private suspend fun cleanupVanishListInBackground(conversationId: String, msgs: List<DecryptedMessage>) {
        if (msgs.isEmpty()) return
        runCatching {
            coroutineScope {
                msgs.map { msg ->
                    async { repository.deleteEncryptedMessage(conversationId, msg.id) }
                }.awaitAll()
            }
        }
    }

    fun setDisappearingMessages(conversationId: String, durationSeconds: Long) {
        val targetValue = if (durationSeconds > 0L) {
            kotlin.random.Random.nextInt(1, 300_000_000).toLong()
        } else {
            0L
        }
        _optimisticVanishStates.update { it + (conversationId to targetValue) }
        val cleanupList = if (targetValue == 0L) {
            (_activeMessages.value as? UiState.Success)?.data
                ?.filter { it.isDisappearing && !it.deleted && it.senderUid == currentUserId }
                .orEmpty()
        } else {
            emptyList()
        }

        viewModelScope.launch(Dispatchers.IO) {
            val hadClearedAt = (chatPreferences.value[conversationId]?.clearedAtMillis ?: 0L) > 0L
            val result = repository.setDisappearingMessages(conversationId, targetValue)
            if (result.isSuccess) {
                if (targetValue == 0L) {
                    if (hadClearedAt) {
                        repository.upsertChatPreference(conversationId, clearedAtMillis = 0L, disappearingSeconds = 0L)
                    }
                    viewModelScope.launch(Dispatchers.IO) {
                        cleanupVanishListInBackground(conversationId, cleanupList)
                    }
                }
                showSnackbar(if (targetValue == 0L) "Vanish mode off" else "Vanish mode on")
            } else {
                showSnackbar(result.exceptionOrNull()?.message ?: "Failed to update Vanish mode")
            }
            val deadline = System.currentTimeMillis() + 1_500L
            while (System.currentTimeMillis() < deadline && result.isSuccess) {
                val currentServer = (rawConversations.value as? UiState.Success)?.data
                    ?.firstOrNull { it.id == conversationId }?.disappearingSeconds
                if (currentServer == targetValue) break
                delay(40L)
            }
            _optimisticVanishStates.update { map ->
                if (map[conversationId] == targetValue) map - conversationId else map
            }
        }
    }

    fun forwardMessage(targetConversationId: String, targetPeerUid: String, message: DecryptedMessage) {
        viewModelScope.launch {
            val payload = MessagePayload(
                text = message.text,
                forwarded = true,
                attachment = null
            )
            val forwardText = if (message.text.isNotBlank()) message.text else "[Forwarded ${message.messageKind.lowercase()}]"
            repository.sendEncryptedMessage(
                conversationId = targetConversationId,
                peerUid = targetPeerUid,
                payload = payload.copy(text = forwardText),
                messageKind = "TEXT"
            ).onSuccess {
                showSnackbar("Forwarded with fresh end-to-end encryption")
            }.onFailure {
                showSnackbar(it.message ?: "Forward failed")
            }
        }
    }

    fun reactToMessage(conversationId: String, messageId: String, emoji: String?) {
        viewModelScope.launch {
            repository.setMessageReaction(conversationId, messageId, emoji)
        }
    }

    fun onTypingChanged(conversationId: String, hasText: Boolean) {
        val typingEnabled = (userPrivateState.value as? UiState.Success)?.data?.typingIndicatorsEnabled ?: true
        if (!typingEnabled) return
        if (hasText) {
            typingIdleJob?.cancel()
            typingIdleJob = viewModelScope.launch(Dispatchers.IO) {
                delay(TYPING_IDLE_TIMEOUT_MS)
                if (lastTypingConvId == conversationId && lastTypingSentState) {
                    lastTypingSentState = false
                    repository.updateTypingStatus(conversationId, false)
                }
            }
            val now = System.currentTimeMillis()
            val shouldSend = lastTypingConvId != conversationId ||
                !lastTypingSentState ||
                (now - lastTypingSentAtMs) >= TYPING_THROTTLE_MS
            if (shouldSend) {
                lastTypingConvId = conversationId
                lastTypingSentState = true
                lastTypingSentAtMs = now
                viewModelScope.launch(Dispatchers.IO) {
                    repository.updateTypingStatus(conversationId, true)
                }
            }
        } else {
            typingIdleJob?.cancel()
            typingIdleJob = null
            if (lastTypingConvId == conversationId && lastTypingSentState) {
                lastTypingSentState = false
                viewModelScope.launch(Dispatchers.IO) {
                    repository.updateTypingStatus(conversationId, false)
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Encrypted Image & Document Sharing
    // -------------------------------------------------------------------------

    fun sendEncryptedImage(context: Context, conversationId: String, peerUid: String, uri: Uri, caption: String = "") {
        viewModelScope.launch {
            _uploadProgress.value = 0.08f
            val prepared = MediaCryptoHelper.prepareImageFromUri(context, uri).getOrElse {
                _uploadProgress.value = null
                showSnackbar(it.message ?: "Could not compress image")
                return@launch
            }
            val meta = repository.uploadEncryptedAttachment(conversationId, peerUid, prepared) { p ->
                _uploadProgress.value = p
            }.getOrElse {
                _uploadProgress.value = null
                showSnackbar(it.message ?: "Encrypted image upload failed")
                return@launch
            }
            _decryptedMediaCache.update { it + (meta.attachmentId to prepared.bytes) }
            val vanishSessionId = activeVanishSessionId(conversationId)
            val payload = MessagePayload(text = caption.trim(), attachment = meta, isDisappearing = vanishSessionId > 0L, vanishSessionId = vanishSessionId)
            repository.sendEncryptedMessage(conversationId, peerUid, payload, "IMAGE")
                .onFailure { showSnackbar(it.message ?: "Failed to send encrypted photo") }
            _uploadProgress.value = null
        }
    }

    fun sendEncryptedDocument(context: Context, conversationId: String, peerUid: String, uri: Uri) {
        viewModelScope.launch {
            _uploadProgress.value = 0.08f
            val prepared = MediaCryptoHelper.prepareDocumentFromUri(context, uri).getOrElse {
                _uploadProgress.value = null
                showSnackbar(it.message ?: "Could not read file")
                return@launch
            }
            val meta = repository.uploadEncryptedAttachment(conversationId, peerUid, prepared) { p ->
                _uploadProgress.value = p
            }.getOrElse {
                _uploadProgress.value = null
                showSnackbar(it.message ?: "Encrypted file upload failed")
                return@launch
            }
            _decryptedMediaCache.update { it + (meta.attachmentId to prepared.bytes) }
            val vanishSessionId = activeVanishSessionId(conversationId)
            val payload = MessagePayload(text = prepared.fileName, attachment = meta, isDisappearing = vanishSessionId > 0L, vanishSessionId = vanishSessionId)
            repository.sendEncryptedMessage(conversationId, peerUid, payload, "FILE")
                .onFailure { showSnackbar(it.message ?: "Failed to send encrypted file") }
            _uploadProgress.value = null
        }
    }

    fun sendVoiceNote(context: Context, conversationId: String, peerUid: String, prepared: com.example.data.PreparedMedia) {
        viewModelScope.launch {
            _uploadProgress.value = 0.1f
            val meta = repository.uploadEncryptedAttachment(conversationId, peerUid, prepared) { p ->
                _uploadProgress.value = p
            }.getOrElse {
                _uploadProgress.value = null
                showSnackbar(it.message ?: "Voice note upload failed")
                return@launch
            }
            _decryptedMediaCache.update { it + (meta.attachmentId to prepared.bytes) }
            runCatching {
                val localFile = com.example.media.VoiceNoteManager.getLocalVoiceFile(context, meta.attachmentId)
                java.io.FileOutputStream(localFile).use { it.write(prepared.bytes) }
            }
            val vanishSessionId = activeVanishSessionId(conversationId)
            val payload = MessagePayload(text = "🎤 Voice Note", attachment = meta, isDisappearing = vanishSessionId > 0L, vanishSessionId = vanishSessionId)
            repository.sendEncryptedMessage(conversationId, peerUid, payload, "AUDIO")
                .onFailure { showSnackbar(it.message ?: "Failed to send voice note") }
            _uploadProgress.value = null
        }
    }

    fun loadEncryptedAttachment(conversationId: String, meta: AttachmentMeta) {
        if (_decryptedMediaCache.value.containsKey(meta.attachmentId)) return
        if (_downloadingAttachmentIds.value.containsKey(meta.attachmentId)) return
        viewModelScope.launch {
            _downloadingAttachmentIds.update { it + (meta.attachmentId to 0.1f) }
            repository.downloadAndDecryptAttachment(conversationId, meta) { progress ->
                _downloadingAttachmentIds.update { it + (meta.attachmentId to progress) }
            }.onSuccess { bytes ->
                _decryptedMediaCache.update { it + (meta.attachmentId to bytes) }
            }.onFailure { err ->
                showSnackbar(err.message ?: "Failed to decrypt attachment")
            }
            _downloadingAttachmentIds.update { it - meta.attachmentId }
        }
    }

    fun downloadAttachmentToDevice(context: Context, conversationId: String, meta: AttachmentMeta) {
        viewModelScope.launch {
            val bytes = _decryptedMediaCache.value[meta.attachmentId]
                ?: repository.downloadAndDecryptAttachment(conversationId, meta).getOrElse {
                    showSnackbar(it.message ?: "Failed to decrypt attachment")
                    return@launch
                }.also { decoded ->
                    _decryptedMediaCache.update { it + (meta.attachmentId to decoded) }
                }
            MediaCryptoHelper.saveDecryptedFileToDownloads(context, meta.fileName, meta.mimeType, bytes)
                .onSuccess { msg -> showSnackbar(msg) }
                .onFailure { err -> showSnackbar(err.message ?: "Save failed") }
        }
    }

    // -------------------------------------------------------------------------
    // Audio & Video Calling Controls (Delegated to Process Coordinator)
    // -------------------------------------------------------------------------

    fun startCall(conversationId: String, peerUid: String, callType: String) {
        coordinator.startCall(conversationId, peerUid, callType)
    }

    fun acceptIncomingCall(item: CallHistoryItem) {
        coordinator.acceptIncomingCall(item)
    }

    fun acceptCallById(callId: String) {
        viewModelScope.launch {
            coordinator.acceptCallById(callId)
        }
    }

    fun declineIncomingCall(item: CallHistoryItem) {
        coordinator.declineIncomingCall(item)
    }

    fun declineCallById(callId: String) {
        viewModelScope.launch {
            coordinator.declineCallById(callId)
        }
    }

    fun endActiveCall() {
        coordinator.endActiveCall()
    }

    fun toggleCallMute() {
        coordinator.toggleCallMute()
    }

    fun toggleCallSpeaker() {
        coordinator.toggleCallSpeaker()
    }

    fun toggleCallCamera() {
        coordinator.toggleCallCamera()
    }

    fun switchCallCamera() {
        coordinator.switchCallCamera()
    }

    fun toggleCallPip() {
        coordinator.toggleCallPip()
    }

    // -------------------------------------------------------------------------
    // Contacts, Conversation Controls, Safety Number, Block, Report, Keys
    // -------------------------------------------------------------------------

    fun searchUsername(query: String) {
        viewModelScope.launch {
            _isSearchingUsername.value = true
            _usernameSearchStatus.value = null
            _usernameSearchResult.value = null
            repository.findUserByUsername(query)
                .onSuccess { profile ->
                    _usernameSearchResult.value = profile
                    if (profile == null) {
                        _usernameSearchStatus.value = "No SecureChat account found for @${query.trim().lowercase().removePrefix("@")}"
                    }
                }
                .onFailure { err ->
                    _usernameSearchStatus.value = err.message ?: "Search failed"
                }
            _isSearchingUsername.value = false
        }
    }

    fun togglePin(conversationId: String, currentPinned: Boolean) {
        viewModelScope.launch {
            repository.upsertChatPreference(conversationId, pinned = !currentPinned)
                .onSuccess { showSnackbar(if (!currentPinned) "Conversation pinned" else "Conversation unpinned") }
        }
    }

    fun toggleArchive(conversationId: String, currentArchived: Boolean) {
        viewModelScope.launch {
            repository.upsertChatPreference(conversationId, archived = !currentArchived)
                .onSuccess { showSnackbar(if (!currentArchived) "Conversation archived" else "Conversation unarchived") }
        }
    }

    fun toggleMute(conversationId: String, currentMuted: Boolean) {
        viewModelScope.launch {
            repository.upsertChatPreference(conversationId, muted = !currentMuted)
                .onSuccess { showSnackbar(if (!currentMuted) "Notifications muted" else "Notifications unmuted") }
        }
    }

    fun clearChatHistory(conversationId: String) {
        viewModelScope.launch {
            repository.upsertChatPreference(conversationId, clearedAtMillis = System.currentTimeMillis())
                .onSuccess {
                    repository.e2ee.setLastCachedPreview(currentUserId, conversationId, "Chat cleared")
                    showSnackbar("Chat history cleared on this device")
                }
        }
    }

    fun deleteConversationForMe(conversationId: String) {
        viewModelScope.launch {
            repository.upsertChatPreference(
                conversationId = conversationId,
                hidden = true,
                clearedAtMillis = System.currentTimeMillis()
            ).onSuccess {
                if (_selectedConversationId.value == conversationId) closeConversation()
                showSnackbar("Conversation deleted")
            }
        }
    }

    fun blockUser(peerUid: String, username: String) {
        viewModelScope.launch {
            repository.blockUser(peerUid, username)
                .onSuccess { showSnackbar("Blocked @$username") }
                .onFailure { showSnackbar(it.message ?: "Failed to block user") }
        }
    }

    fun unblockUser(peerUid: String) {
        viewModelScope.launch {
            repository.unblockUser(peerUid)
                .onSuccess { showSnackbar("User unblocked") }
                .onFailure { showSnackbar(it.message ?: "Failed to unblock user") }
        }
    }

    fun deleteAllServerMessages() {
        viewModelScope.launch(Dispatchers.IO) {
            showSnackbar("Deleting all messages from server...")
            val convIds = (conversationItems.value as? UiState.Success)?.data
                ?.map { it.conversation.id }
                .orEmpty()
            val result = repository.deleteAllServerMessages(convIds)
            if (result.isSuccess) {
                showSnackbar("All messages deleted from server (${result.getOrDefault(0)} removed).")
            } else {
                showSnackbar("Failed to delete messages: ${result.exceptionOrNull()?.message ?: "Unknown error"}")
            }
        }
    }

    fun reportUser(reportedUid: String, reason: String, conversationId: String?) {
        viewModelScope.launch {
            repository.reportUser(reportedUid, reason, conversationId)
                .onSuccess { showSnackbar("Report submitted. Thank you for keeping SecureChat safe.") }
                .onFailure { showSnackbar(it.message ?: "Could not submit report") }
        }
    }

    fun resyncChatSecurity(conversationId: String, peerUid: String) {
        viewModelScope.launch(Dispatchers.IO) {
            showSnackbar("Resynchronizing encryption keys...")
            val result = repository.resyncChatSecurity(conversationId, peerUid)
            if (result.isSuccess) {
                coordinator.localCache?.saveMessages(currentUserId, conversationId, emptyList())
                withContext(Dispatchers.Main) {
                    if (_selectedConversationId.value == conversationId) {
                        openConversation(conversationId)
                    }
                }
                showSnackbar("Chat security keys successfully resynchronized!")
            } else {
                showSnackbar("Failed to resync: ${result.exceptionOrNull()?.message ?: "Unknown error"}")
            }
        }
    }

    fun inspectSafetyNumber(peerUid: String, peerName: String, peerUsername: String) {
        viewModelScope.launch {
            val bundle: PublicKeyBundle? = repository.getPublicKeyBundle(peerUid).getOrNull()
            if (bundle == null) {
                showSnackbar("Could not fetch peer's cryptographic identity key.")
                return@launch
            }
            val verifiedSig = repository.e2ee.verifyPeerKeyBundle(bundle)
            val safetyNumber = repository.e2ee.computeConversationSafetyNumber(currentUserId, bundle.identityPublicKey)
            _safetyNumberInfo.value = SafetyNumberInfo(
                peerName = peerName,
                peerUsername = peerUsername,
                safetyNumber = safetyNumber,
                algorithm = bundle.algorithm,
                peerKeyFingerprint = bundle.keyFingerprint,
                verifiedSignature = verifiedSig
            )
        }
    }

    fun dismissSafetyNumber() {
        _safetyNumberInfo.value = null
    }

    fun rotateSignedPreKey() {
        viewModelScope.launch {
            repository.rotateSignedPreKeyAndPublish()
                .onSuccess { identity ->
                    coordinator.setLocalIdentity(identity)
                    showSnackbar("Signed PreKey rotated to #${identity.signedPreKeyId}")
                }
                .onFailure { showSnackbar(it.message ?: "Failed to rotate prekey") }
        }
    }

    fun replenishOneTimePreKeys() {
        viewModelScope.launch {
            repository.replenishPreKeysAndPublish()
                .onSuccess { count ->
                    coordinator.setLocalIdentity(repository.e2ee.getOrCreateLocalIdentity(currentUserId))
                    showSnackbar("Published $count fresh one-time prekeys")
                }
                .onFailure { showSnackbar(it.message ?: "Failed to replenish prekeys") }
        }
    }

    fun updateSettings(
        readReceiptsEnabled: Boolean? = null,
        typingIndicatorsEnabled: Boolean? = null,
        lastSeenVisible: Boolean? = null,
        notificationsEnabled: Boolean? = null,
        messagePreviewEnabled: Boolean? = null,
        callNotificationsEnabled: Boolean? = null,
        themeMode: String? = null
    ) {
        viewModelScope.launch {
            repository.updatePrivacyAndNotificationSettings(
                readReceiptsEnabled = readReceiptsEnabled,
                typingIndicatorsEnabled = typingIndicatorsEnabled,
                lastSeenVisible = lastSeenVisible,
                notificationsEnabled = notificationsEnabled,
                messagePreviewEnabled = messagePreviewEnabled,
                callNotificationsEnabled = callNotificationsEnabled,
                themeMode = themeMode
            ).onFailure { showSnackbar(it.message ?: "Failed to save setting") }
        }
    }

    suspend fun prepareForSignOut() {
        messagesJob?.cancel()
        typingIdleJob?.cancel()
        coordinator.prepareForSignOut()
    }

    override fun onCleared() {
        super.onCleared()
        coordinator.setVisibleConversationId(null)
        messagesJob?.cancel()
        typingIdleJob?.cancel()
        repository.e2ee.flushVault()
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
        private const val TAG = "SecureChatVM"
        private const val STOP_TIMEOUT_MS = 5000L
        private const val TYPING_THROTTLE_MS = 3000L
        private const val TYPING_IDLE_TIMEOUT_MS = 4500L
    }
}
