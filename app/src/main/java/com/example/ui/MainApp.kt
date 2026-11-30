package com.example.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import androidx.core.content.ContextCompat
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.SecureChatApplication
import com.example.auth.authStateFlow
import com.example.auth.performSecureSignOut
import com.example.data.AttachmentMeta
import com.example.data.DecryptedMessage
import com.example.data.UiState
import com.example.notifications.SecureNotificationHelper
import com.example.service.SecureBackgroundService
import com.example.ui.components.EmptyStateView
import com.example.ui.components.InAppUpdateDialogHost
import com.example.update.AppUpdateManager
import com.example.ui.screens.ActiveCallScreen
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.CallHistoryScreen
import com.example.ui.screens.ChatListScreen
import com.example.ui.screens.ContactsScreen
import com.example.ui.screens.ConversationScreen
import com.example.ui.screens.ForwardMessageDialog
import com.example.ui.screens.FullScreenImageViewer
import com.example.ui.screens.IncomingCallOverlay
import com.example.ui.screens.ProfileSetupScreen
import com.example.ui.screens.SafetyNumberDialog
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.SecureChatTheme
import com.example.ui.viewmodel.MainTab
import com.example.ui.viewmodel.SecureChatViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth

data class DeepLinkLaunchEvent(
    val action: String,
    val conversationId: String? = null,
    val callId: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

private data class AuthRootUser(
    val uid: String,
    val displayName: String,
    val email: String?
)

@Composable
fun SecureChatApp(
    launchEvent: DeepLinkLaunchEvent? = null,
    onConsumeLaunchEvent: () -> Unit = {},
    auth: FirebaseAuth = Firebase.auth
) {
    LaunchedEffect(Unit) {
        AppUpdateManager.checkForUpdates(manual = false)
    }

    val currentUser by auth.authStateFlow().collectAsStateWithLifecycle(initialValue = auth.currentUser)
    val authRootUser = currentUser?.let {
        AuthRootUser(
            uid = it.uid,
            displayName = it.displayName ?: "",
            email = it.email
        )
    }

    Crossfade(
        targetState = authRootUser,
        animationSpec = tween(durationMillis = 220),
        label = "auth_root_transition"
    ) { user ->
        if (user == null) {
            SecureChatTheme {
                AuthScreen(onAuthSuccess = {})
                InAppUpdateDialogHost()
            }
        } else {
            key(user.uid) {
                AuthenticatedSecureChatHost(
                    currentUserId = user.uid,
                    googleDisplayName = user.displayName,
                    googleEmail = user.email,
                    launchEvent = launchEvent,
                    onConsumeLaunchEvent = onConsumeLaunchEvent
                )
            }
        }
    }
}

@Composable
private fun AuthenticatedSecureChatHost(
    currentUserId: String,
    googleDisplayName: String,
    googleEmail: String?,
    launchEvent: DeepLinkLaunchEvent?,
    onConsumeLaunchEvent: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val viewModel: SecureChatViewModel = viewModel(
        key = currentUserId,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) as SecureChatApplication
                SecureChatViewModel(
                    appContext = app,
                    coordinator = app.sessionCoordinator,
                    currentUserId = currentUserId
                )
            }
        }
    )

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            viewModel.onAppForegroundStateChanged(true)
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.onAppForegroundStateChanged(true)
                Lifecycle.Event.ON_STOP -> viewModel.onAppForegroundStateChanged(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onAppForegroundStateChanged(false)
        }
    }

    val userPrivateState by viewModel.userPrivateState.collectAsStateWithLifecycle()
    val myPublicProfile by viewModel.myPublicProfile.collectAsStateWithLifecycle()
    val localIdentity by viewModel.localIdentity.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val chatFilter by viewModel.chatFilter.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val selectedConversationId by viewModel.selectedConversationId.collectAsStateWithLifecycle()
    val optimisticConversation by viewModel.optimisticConversation.collectAsStateWithLifecycle()
    val conversationsState by viewModel.conversationItems.collectAsStateWithLifecycle()
    val totalUnreadCount by viewModel.totalUnreadCount.collectAsStateWithLifecycle()
    val activeMessagesState by viewModel.activeMessages.collectAsStateWithLifecycle()
    val decryptedMediaCache by viewModel.decryptedMediaCache.collectAsStateWithLifecycle()
    val uploadProgress by viewModel.uploadProgress.collectAsStateWithLifecycle()
    val downloadingAttachments by viewModel.downloadingAttachmentIds.collectAsStateWithLifecycle()
    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val profileCache by viewModel.profileCache.collectAsStateWithLifecycle()
    val devices by viewModel.devices.collectAsStateWithLifecycle()
    val blockedUsers by viewModel.blockedUsers.collectAsStateWithLifecycle()
    val trustedCallerUids by viewModel.trustedCallerUids.collectAsStateWithLifecycle()
    val canStartInstantVoiceWithPeer by viewModel.canStartInstantVoiceWithPeer.collectAsStateWithLifecycle()
    val presenceClockMillis by viewModel.presenceClockMillis.collectAsStateWithLifecycle()
    val isBackgroundServiceRunning by viewModel.isBackgroundServiceRunning.collectAsStateWithLifecycle()
    val isNetworkAvailable by viewModel.isNetworkAvailable.collectAsStateWithLifecycle()
    val callHistory by viewModel.callHistory.collectAsStateWithLifecycle()
    val activeCall by viewModel.activeCall.collectAsStateWithLifecycle()
    val incomingCall by viewModel.incomingCall.collectAsStateWithLifecycle()
    val localVideoTrack by viewModel.localVideoTrack.collectAsStateWithLifecycle()
    val remoteVideoTrack by viewModel.remoteVideoTrack.collectAsStateWithLifecycle()
    val callIceStatus by viewModel.callIceStatus.collectAsStateWithLifecycle()
    val safetyNumberInfo by viewModel.safetyNumberInfo.collectAsStateWithLifecycle()
    val usernameSearchResult by viewModel.usernameSearchResult.collectAsStateWithLifecycle()
    val usernameSearchStatus by viewModel.usernameSearchStatus.collectAsStateWithLifecycle()
    val isSearchingUsername by viewModel.isSearchingUsername.collectAsStateWithLifecycle()
    val isSavingProfile by viewModel.isSavingProfile.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var fullScreenImage by remember { mutableStateOf<Pair<AttachmentMeta, ByteArray>?>(null) }
    var forwardMessageTarget by remember { mutableStateOf<DecryptedMessage?>(null) }
    var requestedNotifPerm by remember(currentUserId) { mutableStateOf(false) }

    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        SecureBackgroundService.start(context)
    }

    // Ensure background listener service & notification permission are active once profile is ready
    val hasCompletedProfile = (userPrivateState as? UiState.Success)?.data != null
    LaunchedEffect(currentUserId, hasCompletedProfile) {
        if (hasCompletedProfile) {
            SecureBackgroundService.start(context)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !requestedNotifPerm) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    requestedNotifPerm = true
                    notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }

    // Keep screen awake during active or ringing call
    DisposableEffect(activeCall != null, incomingCall != null) {
        val activity = context as? Activity
        if (activeCall != null || incomingCall != null) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Pre-call runtime permission gate so RECORD_AUDIO / CAMERA are granted BEFORE SDP creation
    var pendingCallAction by remember { mutableStateOf<Pair<Boolean, () -> Unit>?>(null) }
    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val pending = pendingCallAction
        pendingCallAction = null
        if (pending == null) return@rememberLauncherForActivityResult
        val (isVideo, action) = pending
        val hasAudio = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val hasCamera = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        if (hasAudio) {
            if (isVideo && !hasCamera) {
                viewModel.showSnackbar("Camera permission denied; starting with audio.")
            }
            action()
        } else {
            viewModel.showSnackbar("Microphone permission is required for calls.")
        }
    }

    val runCallWithPermissions: (Boolean, () -> Unit) -> Unit = { isVideo, action ->
        if (activeCall != null || pendingCallAction != null) {
            // Ignore duplicate taps while call is active/starting or permission prompt is open
        } else {
            val required = if (isVideo) {
                arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
            } else {
                arrayOf(Manifest.permission.RECORD_AUDIO)
            }
            val allGranted = required.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
            if (allGranted) {
                action()
            } else {
                pendingCallAction = isVideo to action
                callPermissionLauncher.launch(required)
            }
        }
    }

    // Handle deep links from incoming call full-screen intents, Answer button, and chat notifications
    LaunchedEffect(launchEvent, hasCompletedProfile) {
        val event = launchEvent ?: return@LaunchedEffect
        if (!hasCompletedProfile) return@LaunchedEffect
        when (event.action) {
            SecureNotificationHelper.ACTION_OPEN_CHAT -> {
                event.conversationId?.let { convId ->
                    viewModel.openConversation(convId)
                }
                onConsumeLaunchEvent()
            }
            SecureNotificationHelper.ACTION_ANSWER_CALL -> {
                val cid = event.callId
                if (!cid.isNullOrBlank()) {
                    val matchedType = incomingCall?.takeIf { it.call.id == cid }?.call?.callType
                        ?: callHistory.firstOrNull { it.call.id == cid }?.call?.callType
                    val isVideo = matchedType == "VIDEO"
                    runCallWithPermissions(isVideo) {
                        viewModel.acceptCallById(cid)
                    }
                }
                onConsumeLaunchEvent()
            }
            SecureNotificationHelper.ACTION_OPEN_CALL_HISTORY -> {
                viewModel.selectTab(MainTab.CALLS)
                onConsumeLaunchEvent()
            }
            SecureNotificationHelper.ACTION_INCOMING_CALL,
            SecureNotificationHelper.ACTION_OPEN_CALL -> {
                onConsumeLaunchEvent()
            }
            else -> onConsumeLaunchEvent()
        }
    }

    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let { msg ->
            withTimeoutOrNull(1500L) {
                snackbarHostState.showSnackbar(message = msg, duration = SnackbarDuration.Short)
            }
            snackbarHostState.currentSnackbarData?.dismiss()
            viewModel.clearSnackbar()
        }
    }

    SecureChatTheme(themeMode = "DARK") {
        when (val privState = userPrivateState) {
            is UiState.Loading -> {
                var showSlowHint by remember { mutableStateOf(false) }
                LaunchedEffect(privState) {
                    showSlowHint = false
                    delay(5000L)
                    showSlowHint = true
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        CircularProgressIndicator()
                        if (showSlowHint || !isNetworkAvailable) {
                            Text(
                                text = if (!isNetworkAvailable) {
                                    "Waiting for internet connection..."
                                } else {
                                    "Taking longer than usual to sync..."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                OutlinedButton(onClick = { viewModel.retryConnection() }) {
                                    Text("Retry")
                                }
                                TextButton(
                                    onClick = {
                                        performSecureSignOut(
                                            credentialManager = credentialManager,
                                            scope = scope,
                                            beforeSignOut = { viewModel.prepareForSignOut() }
                                        )
                                    }
                                ) {
                                    Text("Sign Out")
                                }
                            }
                        }
                    }
                }
            }
            is UiState.Error -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        EmptyStateView(
                            icon = Icons.Filled.Lock,
                            title = "Unable to connect",
                            subtitle = privState.message
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = { viewModel.retryConnection() }) {
                                Text("Retry Connection")
                            }
                            OutlinedButton(
                                onClick = {
                                    performSecureSignOut(
                                        credentialManager = credentialManager,
                                        scope = scope,
                                        beforeSignOut = { viewModel.prepareForSignOut() }
                                    )
                                }
                            ) {
                                Text("Sign Out")
                            }
                        }
                    }
                }
            }
            is UiState.Success -> {
                val userPrivate = privState.data
                if (userPrivate == null) {
                    Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
                        Box(Modifier.padding(padding)) {
                            ProfileSetupScreen(
                                initialDisplayName = googleDisplayName,
                                initialEmail = googleEmail,
                                isSaving = isSavingProfile,
                                onSubmit = { username, displayName, status, avatarBase64 ->
                                    viewModel.completeProfileSetup(username, displayName, status, avatarBase64)
                                }
                            )
                        }
                    }
                } else {
                    val allConversations = (conversationsState as? UiState.Success)?.data ?: emptyList()
                    val selectedConversation = allConversations.firstOrNull { it.conversation.id == selectedConversationId }
                        ?: optimisticConversation?.takeIf { it.conversation.id == selectedConversationId }
                    val chatListState = rememberLazyListState()

                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                    ) {
                        val isExpandedDesktop = maxWidth >= 720.dp

                        val tabListContent: @Composable (Modifier) -> Unit = { contentMod ->
                            Box(modifier = contentMod) {
                                when (selectedTab) {
                                    MainTab.CHATS -> ChatListScreen(
                                        myProfile = myPublicProfile,
                                        conversationsState = conversationsState,
                                        presenceNowMillis = presenceClockMillis,
                                        selectedConversationId = selectedConversationId,
                                        searchQuery = searchQuery,
                                        activeFilter = chatFilter,
                                        onSearchQueryChange = viewModel::setSearchQuery,
                                        onFilterChange = viewModel::setChatFilter,
                                        onSelectConversation = viewModel::openConversation,
                                        onOpenNewChat = { viewModel.selectTab(MainTab.CONTACTS) },
                                        onOpenSelfNotes = viewModel::openSelfNotes,
                                        onTogglePin = viewModel::togglePin,
                                        onToggleArchive = viewModel::toggleArchive,
                                        onToggleMute = viewModel::toggleMute,
                                        onClearHistory = viewModel::clearChatHistory,
                                        onDeleteConversation = viewModel::deleteConversationForMe,
                                        listState = chatListState,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    MainTab.CALLS -> CallHistoryScreen(
                                        calls = callHistory,
                                        presenceNowMillis = presenceClockMillis,
                                        onCallBackAudio = { item ->
                                            val peerUid = if (item.isOutgoing) item.call.calleeUid else item.call.callerUid
                                            runCallWithPermissions(false) {
                                                viewModel.startCall(item.call.conversationId, peerUid, "AUDIO")
                                            }
                                        },
                                        onCallBackVideo = { item ->
                                            val peerUid = if (item.isOutgoing) item.call.calleeUid else item.call.callerUid
                                            runCallWithPermissions(true) {
                                                viewModel.startCall(item.call.conversationId, peerUid, "VIDEO")
                                            }
                                        },
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    MainTab.CONTACTS -> ContactsScreen(
                                        myUsername = userPrivate.username,
                                        contacts = contacts,
                                        profileCache = profileCache,
                                        presenceNowMillis = presenceClockMillis,
                                        searchResult = usernameSearchResult,
                                        searchStatus = usernameSearchStatus,
                                        isSearching = isSearchingUsername,
                                        onSearchUsername = viewModel::searchUsername,
                                        onStartChat = viewModel::startChatWithProfile,
                                        onStartAudioCall = { profile ->
                                            runCallWithPermissions(false) {
                                                viewModel.startChatWithProfile(profile)
                                                val convId = listOf(currentUserId, profile.userId).sorted().joinToString("_")
                                                viewModel.startCall(convId, profile.userId, "AUDIO")
                                            }
                                        },
                                        onStartVideoCall = { profile ->
                                            runCallWithPermissions(true) {
                                                viewModel.startChatWithProfile(profile)
                                                val convId = listOf(currentUserId, profile.userId).sorted().joinToString("_")
                                                viewModel.startCall(convId, profile.userId, "VIDEO")
                                            }
                                        },
                                        onVerifySafetyNumber = viewModel::inspectSafetyNumber,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    MainTab.SETTINGS -> SettingsScreen(
                                        userPrivate = userPrivate,
                                        publicProfile = myPublicProfile,
                                        presenceNowMillis = presenceClockMillis,
                                        isBackgroundServiceRunning = isBackgroundServiceRunning,
                                        localIdentity = localIdentity,
                                        devices = devices,
                                        blockedUsers = blockedUsers,
                                        onUpdateProfile = { name, status -> viewModel.updateProfile(name, status) },
                                        onUpdateAvatar = { uri ->
                                            viewModel.updateAvatarFromUri(
                                                context = context,
                                                uri = uri,
                                                currentName = myPublicProfile?.displayName ?: googleDisplayName,
                                                currentStatus = myPublicProfile?.statusMessage ?: ""
                                            )
                                        },
                                        onUpdateSettings = { r, t, l, n, p, c, tm ->
                                            viewModel.updateSettings(r, t, l, n, p, c, tm)
                                        },
                                        onEnsureBackgroundService = viewModel::ensureBackgroundServiceRunning,
                                        onRotateSignedPreKey = viewModel::rotateSignedPreKey,
                                        onReplenishPreKeys = viewModel::replenishOneTimePreKeys,
                                        onUnblockUser = viewModel::unblockUser,
                                        onDeleteAllServerMessages = viewModel::deleteAllServerMessages,
                                        onSignOut = {
                                            performSecureSignOut(
                                                credentialManager = credentialManager,
                                                scope = scope,
                                                beforeSignOut = { viewModel.prepareForSignOut() }
                                            )
                                        },
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }
                        }

                        if (isExpandedDesktop) {
                            Scaffold(
                                snackbarHost = { SnackbarHost(snackbarHostState) },
                                modifier = Modifier.fillMaxSize()
                            ) { innerPadding ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(innerPadding)
                                ) {
                                    NavigationRail(
                                        containerColor = MaterialTheme.colorScheme.surface
                                    ) {
                                        NavDestinations(totalUnreadCount).forEach { dest ->
                                            val selected = selectedTab == dest.tab
                                            NavigationRailItem(
                                                selected = selected,
                                                onClick = { viewModel.selectTab(dest.tab) },
                                                icon = { NavIconWithBadge(dest, selected) },
                                                label = { Text(dest.label) }
                                            )
                                        }
                                    }
                                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    Box(
                                        modifier = Modifier
                                            .width(340.dp)
                                            .fillMaxHeight()
                                    ) {
                                        tabListContent(Modifier.fillMaxSize())
                                    }
                                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                    ) {
                                        if (selectedConversation != null) {
                                            val peerUid = selectedConversation.conversation.participantUids
                                                .firstOrNull { it != currentUserId } ?: currentUserId
                                            val isBlocked = blockedUsers.any { it.blockedUid == peerUid }
                                            ConversationScreen(
                                                currentUserId = currentUserId,
                                                conversationItem = selectedConversation,
                                                messagesState = activeMessagesState,
                                                decryptedMediaCache = decryptedMediaCache,
                                                uploadProgress = uploadProgress,
                                                downloadingAttachmentIds = downloadingAttachments,
                                                isBlocked = isBlocked,
                                                presenceNowMillis = presenceClockMillis,
                                                isInstantVoiceAllowedForPeer = trustedCallerUids.contains(peerUid),
                                                canStartInstantVoice = canStartInstantVoiceWithPeer,
                                                showBackButton = false,
                                                onBack = viewModel::closeConversation,
                                                onResyncSecurity = { viewModel.resyncChatSecurity(selectedConversation.conversation.id, peerUid) },
                                                onSendMessage = { txt, reply ->
                                                    viewModel.sendMessage(selectedConversation.conversation.id, peerUid, txt, reply)
                                                },
                                                onEditMessage = { orig, txt ->
                                                    viewModel.editMessage(selectedConversation.conversation.id, peerUid, orig, txt)
                                                },
                                                onDeleteMessage = { msgId ->
                                                    viewModel.deleteMessage(selectedConversation.conversation.id, msgId)
                                                },
                                                onReactMessage = { msgId, emoji ->
                                                    viewModel.reactToMessage(selectedConversation.conversation.id, msgId, emoji)
                                                },
                                                onForwardMessage = { msg -> forwardMessageTarget = msg },
                                                onTypingChanged = { typing ->
                                                    viewModel.onTypingChanged(selectedConversation.conversation.id, typing)
                                                },
                                                onSendImage = { uri ->
                                                    viewModel.sendEncryptedImage(context, selectedConversation.conversation.id, peerUid, uri)
                                                },
                                                onSendDocument = { uri ->
                                                    viewModel.sendEncryptedDocument(context, selectedConversation.conversation.id, peerUid, uri)
                                                },
                                                onSendVoiceNote = { prepared ->
                                                    viewModel.sendVoiceNote(context, selectedConversation.conversation.id, peerUid, prepared)
                                                },
                                                onLoadAttachment = { att ->
                                                    viewModel.loadEncryptedAttachment(selectedConversation.conversation.id, att)
                                                },
                                                onViewFullImage = { att, bytes -> fullScreenImage = att to bytes },
                                                onDownloadAttachment = { att ->
                                                    viewModel.downloadAttachmentToDevice(context, selectedConversation.conversation.id, att)
                                                },
                                                onStartAudioCall = {
                                                    runCallWithPermissions(false) {
                                                        viewModel.startCall(selectedConversation.conversation.id, peerUid, "AUDIO")
                                                    }
                                                },
                                                onStartVideoCall = {
                                                    runCallWithPermissions(true) {
                                                        viewModel.startCall(selectedConversation.conversation.id, peerUid, "VIDEO")
                                                    }
                                                },
                                                onStartInstantVoice = {
                                                    runCallWithPermissions(false) {
                                                        viewModel.startCall(selectedConversation.conversation.id, peerUid, "INSTANT_AUDIO")
                                                    }
                                                },
                                                onToggleInstantVoice = { enabled ->
                                                    if (enabled) {
                                                        runCallWithPermissions(false) {
                                                            viewModel.setInstantVoiceAccess(peerUid, true)
                                                        }
                                                    } else {
                                                        viewModel.setInstantVoiceAccess(peerUid, false)
                                                    }
                                                },
                                                onInspectSafetyNumber = {
                                                    viewModel.inspectSafetyNumber(
                                                        peerUid = peerUid,
                                                        peerName = selectedConversation.peerProfile?.displayName ?: "Saved Notes",
                                                        peerUsername = selectedConversation.peerProfile?.username ?: userPrivate.username
                                                    )
                                                },
                                                onClearHistory = { viewModel.clearChatHistory(selectedConversation.conversation.id) },
                                                onToggleBlock = {
                                                    if (isBlocked) viewModel.unblockUser(peerUid)
                                                    else viewModel.blockUser(peerUid, selectedConversation.peerProfile?.username ?: "user")
                                                },
                                                onReportUser = { reason ->
                                                    viewModel.reportUser(peerUid, reason, selectedConversation.conversation.id)
                                                },
                                                onSetDisappearingMessages = { seconds ->
                                                    viewModel.setDisappearingMessages(selectedConversation.conversation.id, seconds)
                                                },
                                                onVanishModeExited = {
                                                    viewModel.cleanupVanishMessages(selectedConversation.conversation.id)
                                                }
                                            )
                                        } else {
                                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                EmptyStateView(
                                                    icon = Icons.AutoMirrored.Outlined.Chat,
                                                    title = "Select a chat"
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            AnimatedContent(
                                targetState = selectedConversation,
                                contentKey = { it?.conversation?.id ?: "__HOME__" },
                                transitionSpec = {
                                    val easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
                                    if (targetState != null && initialState == null) {
                                        // Solid opaque WhatsApp slide-over forward
                                        ContentTransform(
                                            targetContentEnter = slideInHorizontally(tween(240, easing = easing)) { it },
                                            initialContentExit = slideOutHorizontally(tween(240, easing = easing)) { -it / 5 },
                                            targetContentZIndex = 1f
                                        )
                                    } else if (targetState == null && initialState != null) {
                                        // Solid opaque WhatsApp slide-back
                                        ContentTransform(
                                            targetContentEnter = slideInHorizontally(tween(240, easing = easing)) { -it / 5 },
                                            initialContentExit = slideOutHorizontally(tween(240, easing = easing)) { it },
                                            targetContentZIndex = 0f
                                        )
                                    } else {
                                        fadeIn(tween(120)) togetherWith fadeOut(tween(120))
                                    }
                                },
                                label = "whatsapp_chat_navigation"
                            ) { targetConv ->
                                if (targetConv != null) {
                                    val peerUid = targetConv.conversation.participantUids
                                        .firstOrNull { it != currentUserId } ?: currentUserId
                                    val isBlocked = blockedUsers.any { it.blockedUid == peerUid }
                                    Scaffold(
                                        snackbarHost = { SnackbarHost(snackbarHostState) },
                                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                                        modifier = Modifier.fillMaxSize()
                                    ) { innerPadding ->
                                        ConversationScreen(
                                            currentUserId = currentUserId,
                                            conversationItem = targetConv,
                                            messagesState = activeMessagesState,
                                            decryptedMediaCache = decryptedMediaCache,
                                            uploadProgress = uploadProgress,
                                            downloadingAttachmentIds = downloadingAttachments,
                                            isBlocked = isBlocked,
                                            presenceNowMillis = presenceClockMillis,
                                            isInstantVoiceAllowedForPeer = trustedCallerUids.contains(peerUid),
                                            canStartInstantVoice = canStartInstantVoiceWithPeer,
                                            showBackButton = true,
                                            onBack = viewModel::closeConversation,
                                            onResyncSecurity = { viewModel.resyncChatSecurity(targetConv.conversation.id, peerUid) },
                                            onSendMessage = { txt, reply ->
                                                viewModel.sendMessage(targetConv.conversation.id, peerUid, txt, reply)
                                            },
                                            onEditMessage = { orig, txt ->
                                                viewModel.editMessage(targetConv.conversation.id, peerUid, orig, txt)
                                            },
                                            onDeleteMessage = { msgId ->
                                                viewModel.deleteMessage(targetConv.conversation.id, msgId)
                                            },
                                            onReactMessage = { msgId, emoji ->
                                                viewModel.reactToMessage(targetConv.conversation.id, msgId, emoji)
                                            },
                                            onForwardMessage = { msg -> forwardMessageTarget = msg },
                                            onTypingChanged = { typing ->
                                                viewModel.onTypingChanged(targetConv.conversation.id, typing)
                                            },
                                            onSendImage = { uri ->
                                                viewModel.sendEncryptedImage(context, targetConv.conversation.id, peerUid, uri)
                                            },
                                            onSendDocument = { uri ->
                                                viewModel.sendEncryptedDocument(context, targetConv.conversation.id, peerUid, uri)
                                            },
                                            onSendVoiceNote = { prepared ->
                                                viewModel.sendVoiceNote(context, targetConv.conversation.id, peerUid, prepared)
                                            },
                                            onLoadAttachment = { att ->
                                                viewModel.loadEncryptedAttachment(targetConv.conversation.id, att)
                                            },
                                            onViewFullImage = { att, bytes -> fullScreenImage = att to bytes },
                                            onDownloadAttachment = { att ->
                                                viewModel.downloadAttachmentToDevice(context, targetConv.conversation.id, att)
                                            },
                                            onStartAudioCall = {
                                                runCallWithPermissions(false) {
                                                    viewModel.startCall(targetConv.conversation.id, peerUid, "AUDIO")
                                                }
                                            },
                                            onStartVideoCall = {
                                                runCallWithPermissions(true) {
                                                    viewModel.startCall(targetConv.conversation.id, peerUid, "VIDEO")
                                                }
                                            },
                                            onStartInstantVoice = {
                                                runCallWithPermissions(false) {
                                                    viewModel.startCall(targetConv.conversation.id, peerUid, "INSTANT_AUDIO")
                                                }
                                            },
                                            onToggleInstantVoice = { enabled ->
                                                if (enabled) {
                                                    runCallWithPermissions(false) {
                                                        viewModel.setInstantVoiceAccess(peerUid, true)
                                                    }
                                                } else {
                                                    viewModel.setInstantVoiceAccess(peerUid, false)
                                                }
                                            },
                                            onInspectSafetyNumber = {
                                                viewModel.inspectSafetyNumber(
                                                    peerUid = peerUid,
                                                    peerName = targetConv.peerProfile?.displayName ?: "Saved Notes",
                                                    peerUsername = targetConv.peerProfile?.username ?: userPrivate.username
                                                )
                                            },
                                            onClearHistory = { viewModel.clearChatHistory(targetConv.conversation.id) },
                                            onToggleBlock = {
                                                if (isBlocked) viewModel.unblockUser(peerUid)
                                                else viewModel.blockUser(peerUid, targetConv.peerProfile?.username ?: "user")
                                            },
                                            onReportUser = { reason ->
                                                viewModel.reportUser(peerUid, reason, targetConv.conversation.id)
                                            },
                                            onSetDisappearingMessages = { seconds ->
                                                viewModel.setDisappearingMessages(targetConv.conversation.id, seconds)
                                            },
                                            onVanishModeExited = {
                                                viewModel.cleanupVanishMessages(targetConv.conversation.id)
                                            },
                                            modifier = Modifier.padding(innerPadding)
                                        )
                                    }
                                } else {
                                    Scaffold(
                                        snackbarHost = { SnackbarHost(snackbarHostState) },
                                        bottomBar = {
                                            NavigationBar(
                                                containerColor = MaterialTheme.colorScheme.surface,
                                                tonalElevation = 0.dp
                                            ) {
                                                NavDestinations(totalUnreadCount).forEach { dest ->
                                                    val selected = selectedTab == dest.tab
                                                    NavigationBarItem(
                                                        selected = selected,
                                                        onClick = { viewModel.selectTab(dest.tab) },
                                                        icon = { NavIconWithBadge(dest, selected) },
                                                        label = { Text(dest.label) },
                                                        modifier = Modifier.testTag("nav_${dest.tab.name.lowercase()}")
                                                    )
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxSize()
                                    ) { innerPadding ->
                                        tabListContent(Modifier.padding(innerPadding))
                                    }
                                }
                            }
                        }

                        // Active Call (WebRTC)
                        AnimatedVisibility(
                            visible = activeCall != null,
                            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 8 },
                            exit = fadeOut(tween(160)) + slideOutVertically(tween(180)) { it / 8 }
                        ) {
                            activeCall?.let { callState ->
                                ActiveCallScreen(
                                    state = callState,
                                    eglBaseContext = viewModel.eglBaseContext,
                                    localVideoTrack = localVideoTrack,
                                    remoteVideoTrack = remoteVideoTrack,
                                    iceStatus = callIceStatus,
                                    onToggleMute = viewModel::toggleCallMute,
                                    onToggleSpeaker = viewModel::toggleCallSpeaker,
                                    onToggleCamera = viewModel::toggleCallCamera,
                                    onSwitchCamera = viewModel::switchCallCamera,
                                    onTogglePip = viewModel::toggleCallPip,
                                    onEndCall = viewModel::endActiveCall
                                )
                            }
                        }

                        // Incoming Call
                        AnimatedVisibility(
                            visible = activeCall == null && incomingCall != null,
                            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 8 },
                            exit = fadeOut(tween(160)) + slideOutVertically(tween(180)) { it / 8 }
                        ) {
                            incomingCall?.let { incoming ->
                                IncomingCallOverlay(
                                    incomingCall = incoming,
                                    onAccept = {
                                        val isVideo = incoming.call.callType == "VIDEO"
                                        runCallWithPermissions(isVideo) {
                                            viewModel.acceptIncomingCall(incoming)
                                        }
                                    },
                                    onDecline = { viewModel.declineIncomingCall(incoming) }
                                )
                            }
                        }

                        fullScreenImage?.let { (meta, bytes) ->
                            FullScreenImageViewer(
                                meta = meta,
                                decryptedBytes = bytes,
                                onDownload = {
                                    selectedConversationId?.let { cid ->
                                        viewModel.downloadAttachmentToDevice(context, cid, meta)
                                    }
                                },
                                onClose = { fullScreenImage = null }
                            )
                        }

                        safetyNumberInfo?.let { info ->
                            SafetyNumberDialog(
                                info = info,
                                onDismiss = viewModel::dismissSafetyNumber
                            )
                        }

                        forwardMessageTarget?.let { msgToForward ->
                            ForwardMessageDialog(
                                conversations = allConversations,
                                onSelectConversation = { targetItem ->
                                    val targetPeer = targetItem.conversation.participantUids
                                        .firstOrNull { it != currentUserId } ?: currentUserId
                                    viewModel.forwardMessage(targetItem.conversation.id, targetPeer, msgToForward)
                                    forwardMessageTarget = null
                                },
                                onDismiss = { forwardMessageTarget = null }
                            )
                        }

                        if (!isNetworkAvailable && activeCall == null && incomingCall == null) {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = MaterialTheme.shapes.large,
                                shadowElevation = 4.dp,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .statusBarsPadding()
                                    .padding(top = 8.dp)
                            ) {
                                Text(
                                    text = "Offline — reconnecting automatically...",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        InAppUpdateDialogHost()
    }
}

private data class NavDestination(
    val tab: MainTab,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val badgeCount: Int = 0
)

private fun NavDestinations(unreadCount: Int) = listOf(
    NavDestination(MainTab.CHATS, "Chats", Icons.AutoMirrored.Filled.Chat, Icons.AutoMirrored.Outlined.Chat, unreadCount),
    NavDestination(MainTab.CALLS, "Calls", Icons.Filled.Call, Icons.Outlined.Call),
    NavDestination(MainTab.CONTACTS, "Contacts", Icons.Filled.Contacts, Icons.Outlined.Contacts),
    NavDestination(MainTab.SETTINGS, "Settings", Icons.Filled.Settings, Icons.Outlined.Settings)
)

@Composable
private fun NavIconWithBadge(dest: NavDestination, selected: Boolean) {
    val icon = if (selected) dest.selectedIcon else dest.unselectedIcon
    if (dest.badgeCount > 0) {
        BadgedBox(
            badge = {
                Badge { Text(if (dest.badgeCount > 99) "99+" else dest.badgeCount.toString()) }
            }
        ) {
            Icon(icon, contentDescription = dest.label)
        }
    } else {
        Icon(icon, contentDescription = dest.label)
    }
}
