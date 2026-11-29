package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.SentimentSatisfied
import com.example.R
import com.example.data.AttachmentMeta
import com.example.data.ConversationListItem
import com.example.data.DecryptedMessage
import com.example.data.MediaCryptoHelper
import com.example.data.UiState
import com.example.data.isEffectivelyOnline
import com.example.ui.components.UserAvatar
import com.example.ui.components.formatFileSize
import com.example.ui.components.formatLastSeen
import com.example.ui.components.formatMessageTime
import com.example.ui.theme.IncomingBubbleDark
import com.example.ui.theme.IncomingBubbleLight
import com.example.ui.theme.OutgoingBubbleDark
import com.example.ui.theme.OutgoingBubbleLight
import com.example.ui.theme.OnIncomingBubbleDark
import com.example.ui.theme.OnIncomingBubbleLight
import com.example.ui.theme.OnOutgoingBubbleDark
import com.example.ui.theme.OnOutgoingBubbleLight
import com.example.ui.theme.ReadReceiptDoubleCheck
import com.example.ui.theme.SentCheckGray
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.GraphicEq

private val QUICK_EMOJIS = listOf(
    "😀", "😂", "❤️", "👍", "🙏", "🔥", "🎉", "🔒",
    "✨", "😎", "🤔", "😢", "😮", "👏", "💯", "👋",
    "🚀", "📎", "📷", "📞", "🎥", "✅", "⚡", "🌟"
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ConversationScreen(
    currentUserId: String,
    conversationItem: ConversationListItem,
    messagesState: UiState<List<DecryptedMessage>>,
    decryptedMediaCache: Map<String, ByteArray>,
    uploadProgress: Float?,
    downloadingAttachmentIds: Map<String, Float>,
    isBlocked: Boolean,
    presenceNowMillis: Long,
    isInstantVoiceAllowedForPeer: Boolean,
    canStartInstantVoice: Boolean,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onSendMessage: (String, DecryptedMessage?) -> Unit,
    onEditMessage: (DecryptedMessage, String) -> Unit,
    onDeleteMessage: (String) -> Unit,
    onReactMessage: (String, String?) -> Unit,
    onForwardMessage: (DecryptedMessage) -> Unit,
    onTypingChanged: (Boolean) -> Unit,
    onSendImage: (Uri) -> Unit,
    onSendDocument: (Uri) -> Unit,
    onSendVoiceNote: (com.example.data.PreparedMedia) -> Unit = {},
    onLoadAttachment: (AttachmentMeta) -> Unit,
    onViewFullImage: (AttachmentMeta, ByteArray) -> Unit,
    onDownloadAttachment: (AttachmentMeta) -> Unit,
    onStartAudioCall: () -> Unit,
    onStartVideoCall: () -> Unit,
    onStartInstantVoice: () -> Unit,
    onToggleInstantVoice: (Boolean) -> Unit,
    onInspectSafetyNumber: () -> Unit,
    onClearHistory: () -> Unit,
    onToggleBlock: () -> Unit,
    onReportUser: (String) -> Unit,
    onSetDisappearingMessages: (Long) -> Unit = {},
    onVanishModeExited: () -> Unit = {},
    onResyncSecurity: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    if (showBackButton) {
        BackHandler(onBack = onBack)
    }

    val conversationId = conversationItem.conversation.id
    val disappearingSeconds = conversationItem.conversation.disappearingSeconds
    val isVanishMode = disappearingSeconds > 0L
    var prevVanishState by remember(conversationId) { mutableStateOf(isVanishMode) }
    LaunchedEffect(isVanishMode) {
        if (prevVanishState && !isVanishMode) {
            onVanishModeExited()
        }
        prevVanishState = isVanishMode
    }
    var replyTarget by remember(conversationId) { mutableStateOf<DecryptedMessage?>(null) }
    var editTarget by remember(conversationId) { mutableStateOf<DecryptedMessage?>(null) }
    var editSeedVersion by remember(conversationId) { mutableIntStateOf(0) }
    var selectedMessageForActions by remember { mutableStateOf<DecryptedMessage?>(null) }
    var showAttachmentSheet by remember { mutableStateOf(false) }
    var showInChatSearch by remember(conversationId) { mutableStateOf(false) }
    var inChatQuery by remember(conversationId) { mutableStateOf("") }
    var showReportDialog by remember { mutableStateOf(false) }
    var showProfileDialog by remember { mutableStateOf(false) }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onSendImage(uri)
    }

    val documentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onSendDocument(uri)
    }

    val peerTitle = if (conversationItem.isSelfNotes) {
        stringResource(R.string.saved_notes_title)
    } else {
        conversationItem.peerProfile?.displayName ?: "Contact"
    }

    val isPeerOnline = conversationItem.peerProfile.isEffectivelyOnline(presenceNowMillis)

    val statusSubtitle = when {
        conversationItem.isSelfNotes -> "Personal notes"
        conversationItem.isPeerTyping -> "typing..."
        isPeerOnline -> "Online"
        conversationItem.peerProfile?.lastSeenVisible == true -> formatLastSeen(conversationItem.peerProfile.lastSeen?.toDate()?.time)
        else -> null
    }

    val screenBackground by animateColorAsState(
        targetValue = if (isVanishMode) Color.Black else MaterialTheme.colorScheme.background,
        animationSpec = tween(200),
        label = "vanishScreenBg"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(screenBackground)
            .windowInsetsPadding(
                if (showBackButton) WindowInsets.navigationBars.union(WindowInsets.ime)
                else WindowInsets.ime
            )
    ) {
        if (!isVanishMode) {
            ChatHeader(
                peerTitle = peerTitle,
                avatarBase64 = conversationItem.peerProfile?.avatarBase64,
                isOnline = isPeerOnline,
                isSelfNotes = conversationItem.isSelfNotes,
                isPeerTyping = conversationItem.isPeerTyping,
                statusSubtitle = statusSubtitle,
                isBlocked = isBlocked,
                isInstantVoiceAllowedForPeer = isInstantVoiceAllowedForPeer,
                canStartInstantVoice = canStartInstantVoice,
                showBackButton = showBackButton,
                showInChatSearch = showInChatSearch,
                inChatQuery = inChatQuery,
                onInChatQueryChange = { inChatQuery = it },
                onToggleInChatSearch = {
                    if (showInChatSearch) inChatQuery = ""
                    showInChatSearch = !showInChatSearch
                },
                onBack = onBack,
                onStartAudioCall = onStartAudioCall,
                onStartVideoCall = onStartVideoCall,
                onStartInstantVoice = onStartInstantVoice,
                onToggleInstantVoice = onToggleInstantVoice,
                onViewContact = { showProfileDialog = true },
                onClearHistory = onClearHistory,
                onToggleBlock = onToggleBlock,
                onShowReportDialog = { showReportDialog = true },
                disappearingSeconds = disappearingSeconds,
                onToggleVanishMode = { onSetDisappearingMessages(1L) },
                onResyncSecurity = onResyncSecurity
            )
        }

        MessageListPane(
            conversationId = conversationId,
            currentUserId = currentUserId,
            messagesState = messagesState,
            disappearingSeconds = disappearingSeconds,
            isPeerTyping = conversationItem.isPeerTyping,
            showInChatSearch = showInChatSearch,
            inChatQuery = inChatQuery,
            decryptedMediaCache = decryptedMediaCache,
            downloadingAttachmentIds = downloadingAttachmentIds,
            onLongPressMessage = { msg -> selectedMessageForActions = msg },
            onReplyMessage = { msg -> replyTarget = msg },
            onDeleteMessage = onDeleteMessage,
            onExitVanishMode = { onSetDisappearingMessages(0L) },
            onResyncSecurity = onResyncSecurity,
            onLoadAttachment = onLoadAttachment,
            onViewFullImage = onViewFullImage,
            onDownloadAttachment = onDownloadAttachment,
            modifier = Modifier.weight(1f).fillMaxWidth()
        )

        if (uploadProgress != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (isVanishMode) Color(0xFF141416) else MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "Sending (${(uploadProgress * 100).toInt()}%)",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isVanishMode) Color(0xFFF2F2F7) else MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { uploadProgress },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        IsolatedMessageComposer(
            conversationId = conversationId,
            isVanishMode = isVanishMode,
            isBlocked = isBlocked,
            replyTarget = replyTarget,
            editTarget = editTarget,
            editSeedVersion = editSeedVersion,
            onClearReplyEdit = {
                replyTarget = null
                editTarget = null
            },
            onToggleBlock = onToggleBlock,
            onOpenAttachmentSheet = { showAttachmentSheet = true },
            onOpenQuickCamera = {
                photoPicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onTypingChanged = onTypingChanged,
            onSendMessage = onSendMessage,
            onSendVoiceNote = onSendVoiceNote,
            onEditMessage = onEditMessage
        )
    }

    if (showAttachmentSheet) {
        ModalBottomSheet(onDismissRequest = { showAttachmentSheet = false }) {
            Column(modifier = Modifier.padding(bottom = 24.dp)) {
                ListItem(
                    headlineContent = { Text("Photo") },
                    leadingContent = {
                        Icon(Icons.Filled.Image, null, tint = MaterialTheme.colorScheme.primary)
                    },
                    modifier = Modifier
                        .clickable {
                            showAttachmentSheet = false
                            photoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }
                        .testTag("attach_photo_option")
                )
                ListItem(
                    headlineContent = { Text("Document") },
                    leadingContent = {
                        Icon(Icons.Filled.Description, null, tint = MaterialTheme.colorScheme.primary)
                    },
                    modifier = Modifier
                        .clickable {
                            showAttachmentSheet = false
                            documentPicker.launch(arrayOf("application/pdf", "text/*", "application/*", "*/*"))
                        }
                        .testTag("attach_doc_option")
                )
            }
        }
    }

    selectedMessageForActions?.let { target ->
        ModalBottomSheet(onDismissRequest = { selectedMessageForActions = null }) {
            Column(modifier = Modifier.padding(bottom = 24.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    listOf("👍", "❤️", "😂", "😮", "🔥", "🔒").forEach { emoji ->
                        Surface(
                            shape = CircleShape,
                            color = if (target.reaction == emoji) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .size(44.dp)
                                .clickable {
                                    val next = if (target.reaction == emoji) null else emoji
                                    onReactMessage(target.id, next)
                                    selectedMessageForActions = null
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(emoji, fontSize = 20.sp)
                            }
                        }
                    }
                }
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Reply") },
                    leadingContent = { Icon(Icons.AutoMirrored.Filled.Reply, null) },
                    modifier = Modifier.clickable {
                        replyTarget = target
                        editTarget = null
                        selectedMessageForActions = null
                    }
                )
                ListItem(
                    headlineContent = { Text("Forward") },
                    leadingContent = { Icon(Icons.AutoMirrored.Filled.Forward, null) },
                    modifier = Modifier.clickable {
                        onForwardMessage(target)
                        selectedMessageForActions = null
                    }
                )
                if (target.senderUid == currentUserId && target.messageKind == "TEXT") {
                    ListItem(
                        headlineContent = { Text("Edit") },
                        leadingContent = { Icon(Icons.Filled.Edit, null) },
                        modifier = Modifier.clickable {
                            editTarget = target
                            editSeedVersion++
                            replyTarget = null
                            selectedMessageForActions = null
                        }
                    )
                }
                if (target.senderUid == currentUserId) {
                    ListItem(
                        headlineContent = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        leadingContent = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) },
                        modifier = Modifier.clickable {
                            onDeleteMessage(target.id)
                            selectedMessageForActions = null
                        }
                    )
                }
            }
        }
    }

    if (showReportDialog) {
        var reason by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showReportDialog = false },
            title = { Text("Report $peerTitle") },
            text = {
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it.take(500) },
                    label = { Text("Reason") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = reason.trim().length >= 3,
                    onClick = {
                        onReportUser(reason.trim())
                        showReportDialog = false
                    }
                ) {
                    Text("Report", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showReportDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showProfileDialog) {
        ContactProfileDialog(
            profile = conversationItem.peerProfile,
            isSelfNotes = conversationItem.isSelfNotes,
            isOnline = isPeerOnline,
            statusSubtitle = statusSubtitle,
            onStartAudioCall = onStartAudioCall,
            onStartVideoCall = onStartVideoCall,
            onBlockUser = onToggleBlock,
            isBlocked = isBlocked,
            onDismiss = { showProfileDialog = false }
        )
    }
}

@Composable
private fun ChatHeader(
    peerTitle: String,
    avatarBase64: String?,
    isOnline: Boolean,
    isSelfNotes: Boolean,
    isPeerTyping: Boolean,
    statusSubtitle: String?,
    isBlocked: Boolean,
    isInstantVoiceAllowedForPeer: Boolean,
    canStartInstantVoice: Boolean,
    showBackButton: Boolean,
    showInChatSearch: Boolean,
    inChatQuery: String,
    onInChatQueryChange: (String) -> Unit,
    onToggleInChatSearch: () -> Unit,
    onBack: () -> Unit,
    onStartAudioCall: () -> Unit,
    onStartVideoCall: () -> Unit,
    onStartInstantVoice: () -> Unit,
    onToggleInstantVoice: (Boolean) -> Unit,
    onViewContact: () -> Unit,
    onClearHistory: () -> Unit,
    onToggleBlock: () -> Unit,
    onShowReportDialog: () -> Unit,
    disappearingSeconds: Long = 0L,
    onToggleVanishMode: () -> Unit = {},
    onResyncSecurity: () -> Unit = {}
) {
    var showOverflowMenu by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .then(if (showBackButton) Modifier.statusBarsPadding() else Modifier)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showBackButton) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("chat_back_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            } else {
                Spacer(Modifier.width(10.dp))
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onViewContact)
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                UserAvatar(
                    displayName = peerTitle,
                    avatarBase64 = avatarBase64,
                    size = 40.dp,
                    online = isOnline,
                    isSelfNotes = isSelfNotes,
                    showDisappearingBadge = disappearingSeconds > 0L
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = peerTitle,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (statusSubtitle != null) {
                        Text(
                            text = statusSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isPeerTyping || isOnline) MaterialTheme.colorScheme.secondary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (!isSelfNotes && canStartInstantVoice) {
                IconButton(
                    onClick = onStartInstantVoice,
                    modifier = Modifier.testTag("start_instant_voice_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.RecordVoiceOver,
                        contentDescription = stringResource(R.string.call_instant_voice),
                        tint = MaterialTheme.colorScheme.secondary
                    )
                }
            }
            IconButton(
                onClick = onStartAudioCall,
                modifier = Modifier.testTag("start_audio_call_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Call,
                    contentDescription = "Audio call",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            IconButton(
                onClick = onStartVideoCall,
                modifier = Modifier.testTag("start_video_call_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Videocam,
                    contentDescription = "Video call",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            Box {
                IconButton(
                    onClick = { showOverflowMenu = true },
                    modifier = Modifier.testTag("chat_overflow_button")
                ) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "More")
                }
                DropdownMenu(
                    expanded = showOverflowMenu,
                    onDismissRequest = { showOverflowMenu = false }
                ) {
                    if (!isSelfNotes) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.allow_instant_voice)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.RecordVoiceOver,
                                    contentDescription = null,
                                    tint = if (isInstantVoiceAllowedForPeer) MaterialTheme.colorScheme.secondary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            trailingIcon = {
                                if (isInstantVoiceAllowedForPeer) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = "Enabled",
                                        tint = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            },
                            onClick = {
                                showOverflowMenu = false
                                onToggleInstantVoice(!isInstantVoiceAllowedForPeer)
                            },
                            modifier = Modifier.testTag("toggle_instant_voice_item")
                        )
                    }
                    if (!isSelfNotes) {
                        DropdownMenuItem(
                            text = { Text("Vanish Mode") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.VisibilityOff,
                                    contentDescription = null,
                                    tint = if (disappearingSeconds > 0L) MaterialTheme.colorScheme.secondary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            onClick = {
                                showOverflowMenu = false
                                onToggleVanishMode()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Search") },
                        leadingIcon = { Icon(Icons.Filled.Search, null) },
                        onClick = {
                            showOverflowMenu = false
                            onToggleInChatSearch()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("View contact") },
                        leadingIcon = { Icon(Icons.Filled.Person, null) },
                        onClick = {
                            showOverflowMenu = false
                            onViewContact()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Clear history") },
                        leadingIcon = { Icon(Icons.Filled.Delete, null) },
                        onClick = {
                            showOverflowMenu = false
                            onClearHistory()
                        }
                    )
                    if (!isSelfNotes) {
                        DropdownMenuItem(
                            text = { Text(if (isBlocked) "Unblock" else "Block") },
                            leadingIcon = { Icon(Icons.Filled.Block, null) },
                            onClick = {
                                showOverflowMenu = false
                                onToggleBlock()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Report", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Filled.Flag, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = {
                                showOverflowMenu = false
                                onShowReportDialog()
                            }
                        )
                    }
                }
            }
        }

        AnimatedVisibility(visible = showInChatSearch) {
            OutlinedTextField(
                value = inChatQuery,
                onValueChange = onInChatQueryChange,
                placeholder = { Text("Search messages") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = {
                    IconButton(onClick = onToggleInChatSearch) {
                        Icon(Icons.Filled.Close, contentDescription = "Close search")
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .testTag("in_chat_search_input")
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun MessageListPane(
    conversationId: String,
    currentUserId: String,
    messagesState: UiState<List<DecryptedMessage>>,
    disappearingSeconds: Long = 0L,
    isPeerTyping: Boolean,
    showInChatSearch: Boolean,
    inChatQuery: String,
    decryptedMediaCache: Map<String, ByteArray>,
    downloadingAttachmentIds: Map<String, Float>,
    onLongPressMessage: (DecryptedMessage) -> Unit,
    onReplyMessage: (DecryptedMessage) -> Unit,
    onDeleteMessage: (String) -> Unit = {},
    onExitVanishMode: () -> Unit = {},
    onResyncSecurity: () -> Unit = {},
    onLoadAttachment: (AttachmentMeta) -> Unit,
    onViewFullImage: (AttachmentMeta, ByteArray) -> Unit,
    onDownloadAttachment: (AttachmentMeta) -> Unit,
    modifier: Modifier = Modifier
) {
    val scrollScope = rememberCoroutineScope()
    val isVanishMode = disappearingSeconds > 0L

    var cachedMessages by remember(conversationId) { mutableStateOf<List<DecryptedMessage>>(emptyList()) }
    if (messagesState is UiState.Success) {
        cachedMessages = messagesState.data
    }
    val messages = if (messagesState is UiState.Success) messagesState.data else cachedMessages
    val filteredMessages = remember(messages, inChatQuery, showInChatSearch, disappearingSeconds) {
        val base = if (!showInChatSearch || inChatQuery.isBlank()) messages
        else {
            val q = inChatQuery.trim().lowercase()
            messages.filter {
                it.text.lowercase().contains(q) ||
                    (it.attachment?.fileName?.lowercase()?.contains(q) == true)
            }
        }
        if (isVanishMode) {
            base.filter { msg ->
                !msg.deleted && msg.isDisappearing && msg.vanishSessionId == disappearingSeconds
            }
        } else {
            base.filter { msg ->
                !msg.deleted && !msg.isDisappearing
            }
        }
    }

    val headerCount = if (isVanishMode) 1 else 0
    val targetBottomIndex = (headerCount + filteredMessages.lastIndex + (if (isPeerTyping) 1 else 0)).coerceAtLeast(0)

    val listState = key(conversationId, isVanishMode) {
        rememberLazyListState(
            initialFirstVisibleItemIndex = targetBottomIndex,
            initialFirstVisibleItemScrollOffset = if (targetBottomIndex > 0) 100_000 else 0
        )
    }

    var prevViewportHeight by remember(conversationId, isVanishMode) { mutableIntStateOf(0) }
    var stickToBottom by remember(conversationId, isVanishMode) { mutableStateOf(true) }
    var lastSnappedCount by remember(conversationId, isVanishMode) { mutableIntStateOf(-1) }
    var lastSnappedLastId by remember(conversationId, isVanishMode) { mutableStateOf<String?>(null) }

    LaunchedEffect(isPeerTyping) {
        if (isPeerTyping && stickToBottom) {
            val total = listState.layoutInfo.totalItemsCount
            if (total > 0) {
                listState.animateScrollToItem(total - 1)
            }
        }
    }

    LaunchedEffect(listState, conversationId, isVanishMode) {
        snapshotFlow {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            Triple(
                listState.isScrollInProgress,
                !listState.canScrollForward,
                total == 0 || lastVisible >= (total - 2).coerceAtLeast(0)
            )
        }.collect { (scrolling, atVeryBottom, nearBottom) ->
            if (atVeryBottom) {
                stickToBottom = true
            } else if (scrolling && !nearBottom) {
                stickToBottom = false
            }
        }
    }

    LaunchedEffect(conversationId, isVanishMode, filteredMessages.size, filteredMessages.lastOrNull()?.id) {
        if (filteredMessages.isNotEmpty() && !showInChatSearch) {
            val lastId = filteredMessages.lastOrNull()?.id
            val bottomIdx = (headerCount + filteredMessages.lastIndex + (if (isPeerTyping) 1 else 0)).coerceAtLeast(0)
            if (lastSnappedCount <= 0) {
                listState.scrollToItem(bottomIdx, 100_000)
                stickToBottom = true
            } else if (filteredMessages.size != lastSnappedCount || lastId != lastSnappedLastId) {
                if (stickToBottom || filteredMessages.lastOrNull()?.senderUid == currentUserId) {
                    stickToBottom = true
                    listState.animateScrollToItem(bottomIdx)
                }
            }
            lastSnappedCount = filteredMessages.size
            lastSnappedLastId = lastId
        } else if (lastSnappedCount == -1) {
            lastSnappedCount = 0
        }
    }

    val statusBarTopPadding = if (isVanishMode) {
        WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 48.dp
    } else {
        14.dp
    }

    Box(modifier = modifier) {
        if (messagesState is UiState.Loading && messages.isEmpty()) {
            CircularProgressIndicator(
                color = if (isVanishMode) Color(0xFFF2F2F7) else MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.Center)
            )
        } else if (messagesState is UiState.Error && messages.isEmpty()) {
            Text(
                text = (messagesState as UiState.Error).message,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.align(Alignment.Center).padding(24.dp)
            )
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                if (messagesState is UiState.Error && messages.isNotEmpty()) {
                    Surface(
                        color = if (isVanishMode) Color(0xFF141416) else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "Connection paused. Showing cached messages.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { newSize ->
                            val newH = newSize.height
                            if (prevViewportHeight > 0 && newH < prevViewportHeight) {
                                if (stickToBottom) {
                                    val targetIdx = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                                    scrollScope.launch {
                                        listState.scrollToItem(targetIdx, 100_000)
                                    }
                                }
                            }
                            prevViewportHeight = newH
                        },
                    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = statusBarTopPadding, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isVanishMode) {
                        item(key = "vanish_mode_header") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        top = if (filteredMessages.isEmpty()) 56.dp else 8.dp,
                                        bottom = if (filteredMessages.isEmpty()) 24.dp else 16.dp,
                                        start = 24.dp,
                                        end = 24.dp
                                    ),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.VisibilityOff,
                                    contentDescription = null,
                                    tint = Color(0xFF9A9AA0),
                                    modifier = Modifier.size(30.dp)
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = "You're in Vanish Mode",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Color(0xFFF2F2F7),
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "Messages sent here disappear when Vanish Mode is turned off. Old messages return automatically.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF8E8E93),
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }

                    items(
                        items = filteredMessages,
                        key = { it.id },
                        contentType = { it.messageKind }
                    ) { msg ->
                        val isMine = msg.senderUid == currentUserId
                        MessageBubbleItem(
                            message = msg,
                            isMine = isMine,
                            isVanishMode = isVanishMode,
                            decryptedBytes = msg.attachment?.let { decryptedMediaCache[it.attachmentId] },
                            downloadProgress = msg.attachment?.let { downloadingAttachmentIds[it.attachmentId] },
                            onLongPress = { if (!msg.deleted) onLongPressMessage(msg) },
                            onReply = { onReplyMessage(msg) },
                            onResyncSecurity = onResyncSecurity,
                            onLoadAttachment = onLoadAttachment,
                            onViewFullImage = onViewFullImage,
                            onDownloadAttachment = onDownloadAttachment
                        )
                    }

                    if (isPeerTyping) {
                        item(key = "in_chat_typing_row") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, top = 8.dp, bottom = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "typing...",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                    color = if (isVanishMode) Color(0xFF8E8E93) else Color(0xFF00A884),
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }
        }
        if (isVanishMode) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xFF141416).copy(alpha = 0.88f),
                border = BorderStroke(1.dp, Color(0xFF27272B)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 8.dp, end = 12.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable(onClick = onExitVanishMode)
                    .testTag("exit_vanish_mode_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.VisibilityOff,
                        contentDescription = null,
                        tint = Color(0xFFF2F2F7),
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Turn off Vanish Mode",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFFF2F2F7),
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun IsolatedMessageComposer(
    conversationId: String,
    isVanishMode: Boolean = false,
    isBlocked: Boolean,
    replyTarget: DecryptedMessage?,
    editTarget: DecryptedMessage?,
    editSeedVersion: Int,
    onClearReplyEdit: () -> Unit,
    onToggleBlock: () -> Unit,
    onOpenAttachmentSheet: () -> Unit,
    onOpenQuickCamera: () -> Unit,
    onTypingChanged: (Boolean) -> Unit,
    onSendMessage: (String, DecryptedMessage?) -> Unit,
    onSendVoiceNote: (com.example.data.PreparedMedia) -> Unit = {},
    onEditMessage: (DecryptedMessage, String) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var messageText by remember(conversationId) { mutableStateOf("") }
    var showEmojiPicker by remember(conversationId) { mutableStateOf(false) }
    val hasSendableText by remember(conversationId) { derivedStateOf { messageText.isNotBlank() } }

    var isRecordingVoice by remember(conversationId) { mutableStateOf(false) }
    var recordingDurationSec by remember(conversationId) { mutableIntStateOf(0) }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            val result = com.example.media.VoiceNoteManager.startRecording(context)
            if (result.isSuccess) {
                isRecordingVoice = true
                recordingDurationSec = 0
            }
        }
    }

    LaunchedEffect(isRecordingVoice) {
        if (isRecordingVoice) {
            recordingDurationSec = 0
            while (isRecordingVoice) {
                kotlinx.coroutines.delay(1000L)
                recordingDurationSec++
            }
        }
    }

    DisposableEffect(conversationId) {
        onDispose {
            if (com.example.media.VoiceNoteManager.isRecording()) {
                com.example.media.VoiceNoteManager.cancelRecording()
            }
        }
    }

    LaunchedEffect(editTarget?.id, editSeedVersion) {
        if (editTarget != null) {
            messageText = editTarget.text
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        if (replyTarget != null || editTarget != null) {
            Surface(
                color = if (isVanishMode) Color(0xFF141416) else MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (editTarget != null) Icons.Filled.Edit else Icons.AutoMirrored.Filled.Reply,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (editTarget != null) "Edit" else "Reply",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = (editTarget?.text ?: replyTarget?.text ?: "").take(80),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onClearReplyEdit) {
                        Icon(Icons.Filled.Close, contentDescription = "Cancel")
                    }
                }
            }
        }

        if (isBlocked) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "User blocked",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    TextButton(onClick = onToggleBlock) {
                        Text("Unblock")
                    }
                }
            }
        } else {
            val darkTheme = isSystemInDarkTheme()
            val pillColor = when {
                isVanishMode -> Color(0xFF141416)
                darkTheme -> Color(0xFF1F2C34)
                else -> Color.White
            }
            val iconTint = when {
                isVanishMode -> Color(0xFF8E8E93)
                darkTheme -> Color(0xFF8696A0)
                else -> Color(0xFF54656F)
            }
            val fabColor = when {
                isVanishMode -> Color(0xFF1F1F24)
                darkTheme -> Color(0xFF21C063)
                else -> Color(0xFF00A884)
            }
            val fabIconTint = when {
                isVanishMode -> Color(0xFFF2F2F7)
                darkTheme -> Color(0xFF0B141A)
                else -> Color.White
            }
            val vanishBorder = if (isVanishMode) BorderStroke(1.dp, Color(0xFF27272B)) else null

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(26.dp),
                    color = pillColor,
                    border = vanishBorder,
                    shadowElevation = if (isVanishMode || darkTheme) 0.dp else 1.5.dp,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        if (isRecordingVoice) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(Color.Red)
                                )
                                Text(
                                    text = String.format(java.util.Locale.US, "%02d:%02d", recordingDurationSec / 60, recordingDurationSec % 60),
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(Modifier.weight(1f))
                                IconButton(
                                    onClick = {
                                        com.example.media.VoiceNoteManager.cancelRecording()
                                        isRecordingVoice = false
                                        recordingDurationSec = 0
                                    },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = "Cancel Voice Note",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        } else {
                            IconButton(
                                onClick = { showEmojiPicker = !showEmojiPicker },
                                modifier = Modifier
                                    .size(40.dp)
                                    .testTag("emoji_toggle_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.SentimentSatisfied,
                                    contentDescription = "Emoji",
                                    tint = if (showEmojiPicker) MaterialTheme.colorScheme.primary else iconTint,
                                    modifier = Modifier.size(24.dp)
                                )
                            }

                            BasicTextField(
                                value = messageText,
                                onValueChange = { next ->
                                    val wasBlank = messageText.isBlank()
                                    val nowBlank = next.isBlank()
                                    messageText = next
                                    if (!nowBlank || !wasBlank) {
                                        onTypingChanged(!nowBlank)
                                    }
                                },
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    fontSize = 16.5.sp,
                                    color = Color(0xFFE9EDEF),
                                    lineHeight = 22.sp
                                ),
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Sentences,
                                    autoCorrectEnabled = true
                                ),
                                cursorBrush = SolidColor(if (isVanishMode) Color.White else Color(0xFF21C063)),
                                maxLines = 6,
                                modifier = Modifier
                                    .weight(1f)
                                    .align(Alignment.CenterVertically)
                                    .padding(horizontal = 4.dp, vertical = 8.dp)
                                    .testTag("message_input_field"),
                                decorationBox = { innerTextField ->
                                    Box(contentAlignment = Alignment.CenterStart) {
                                        if (messageText.isEmpty()) {
                                            Text(
                                                text = stringResource(R.string.message_input_hint),
                                                style = MaterialTheme.typography.bodyLarge.copy(
                                                    fontSize = 16.5.sp,
                                                    color = iconTint,
                                                    lineHeight = 22.sp
                                                )
                                            )
                                        }
                                        innerTextField()
                                    }
                                }
                            )

                            IconButton(
                                onClick = onOpenAttachmentSheet,
                                modifier = Modifier
                                    .size(38.dp)
                                    .testTag("attach_media_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AttachFile,
                                    contentDescription = "Attach",
                                    tint = iconTint,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .rotate(45f)
                                )
                            }

                            AnimatedVisibility(visible = !hasSendableText) {
                                IconButton(
                                    onClick = onOpenQuickCamera,
                                    modifier = Modifier
                                        .size(38.dp)
                                        .testTag("quick_camera_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.PhotoCamera,
                                        contentDescription = "Photo",
                                        tint = iconTint,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = fabColor,
                    border = vanishBorder,
                    shadowElevation = if (isVanishMode) 0.dp else 2.dp,
                    modifier = Modifier
                        .size(48.dp)
                        .clickable {
                            if (isRecordingVoice) {
                                val result = com.example.media.VoiceNoteManager.stopRecording()
                                isRecordingVoice = false
                                recordingDurationSec = 0
                                if (result.isSuccess) {
                                    onSendVoiceNote(result.getOrThrow())
                                }
                            } else if (hasSendableText) {
                                val textToSend = messageText
                                val editing = editTarget
                                val replying = replyTarget
                                messageText = ""
                                showEmojiPicker = false
                                onClearReplyEdit()
                                onTypingChanged(false)
                                if (editing != null) {
                                    onEditMessage(editing, textToSend)
                                } else {
                                    onSendMessage(textToSend, replying)
                                }
                            } else {
                                val hasAudioPerm = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                                if (hasAudioPerm) {
                                    val result = com.example.media.VoiceNoteManager.startRecording(context)
                                    if (result.isSuccess) {
                                        isRecordingVoice = true
                                        recordingDurationSec = 0
                                    }
                                } else {
                                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                        }
                        .testTag("send_message_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isRecordingVoice || hasSendableText) Icons.AutoMirrored.Filled.Send else Icons.Filled.Mic,
                            contentDescription = if (isRecordingVoice || hasSendableText) "Send" else "Record Voice Note",
                            tint = fabIconTint,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            AnimatedVisibility(visible = showEmojiPicker) {
                Surface(
                    color = if (isVanishMode) Color(0xFF101012) else MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(164.dp)
                ) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(8),
                        contentPadding = PaddingValues(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(QUICK_EMOJIS) { emoji ->
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        messageText += emoji
                                        onTypingChanged(true)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(text = emoji, fontSize = 22.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubbleItem(
    message: DecryptedMessage,
    isMine: Boolean,
    isVanishMode: Boolean = false,
    decryptedBytes: ByteArray?,
    downloadProgress: Float?,
    onLongPress: () -> Unit,
    onReply: () -> Unit,
    onResyncSecurity: () -> Unit = {},
    onLoadAttachment: (AttachmentMeta) -> Unit,
    onViewFullImage: (AttachmentMeta, ByteArray) -> Unit,
    onDownloadAttachment: (AttachmentMeta) -> Unit
) {
    val darkTheme = isSystemInDarkTheme()
    val bubbleBorder = if (isVanishMode) BorderStroke(1.dp, Color(0xFF27272B)) else null
    val bubbleColor = when {
        isVanishMode && message.deleted -> Color(0xFF0E0E10)
        isVanishMode -> Color(0xFF141416)
        message.deleted -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
        isMine -> if (darkTheme) OutgoingBubbleDark else OutgoingBubbleLight
        else -> if (darkTheme) IncomingBubbleDark else IncomingBubbleLight
    }
    val textColor = when {
        isVanishMode && message.deleted -> Color(0xFF8E8E93)
        isVanishMode -> Color(0xFFF2F2F7)
        message.deleted -> MaterialTheme.colorScheme.onSurfaceVariant
        isMine -> if (darkTheme) OnOutgoingBubbleDark else OnOutgoingBubbleLight
        else -> if (darkTheme) OnIncomingBubbleDark else OnIncomingBubbleLight
    }
    val secondaryTextColor = when {
        isVanishMode -> Color(0xFF8E8E93)
        isMine && !message.deleted -> if (darkTheme) OnOutgoingBubbleDark.copy(alpha = 0.72f) else OnOutgoingBubbleLight.copy(alpha = 0.65f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val offsetX = remember { Animatable(0f) }
    val coroutineScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var triggeredReply by remember { mutableStateOf(false) }

    LaunchedEffect(message.attachment?.attachmentId) {
        val att = message.attachment
        if (att != null && (att.mimeType.startsWith("image/") || message.messageKind == "AUDIO") && decryptedBytes == null) {
            onLoadAttachment(att)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(message.id, message.deleted) {
                if (message.deleted) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { triggeredReply = false },
                    onDragEnd = {
                        coroutineScope.launch {
                            if (triggeredReply) {
                                onReply()
                            }
                            offsetX.animateTo(0f, animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy))
                            triggeredReply = false
                        }
                    },
                    onDragCancel = {
                        coroutineScope.launch {
                            offsetX.animateTo(0f)
                            triggeredReply = false
                        }
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        val newOffset = (offsetX.value + dragAmount).coerceIn(0f, 150f)
                        coroutineScope.launch {
                            offsetX.snapTo(newOffset)
                        }
                        if (newOffset > 80f && !triggeredReply) {
                            triggeredReply = true
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        } else if (newOffset < 60f && triggeredReply) {
                            triggeredReply = false
                        }
                    }
                )
            }
    ) {
        if (offsetX.value > 8f) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 8.dp)
                    .size(34.dp)
                    .background(
                        if (triggeredReply) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Reply,
                    contentDescription = "Reply",
                    tint = if (triggeredReply) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) },
            horizontalAlignment = if (isMine) Alignment.End else Alignment.Start
        ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isMine) 18.dp else 4.dp,
                bottomEnd = if (isMine) 4.dp else 18.dp
            ),
            color = bubbleColor,
            border = bubbleBorder,
            modifier = Modifier
                .widthIn(max = 304.dp)
                .combinedClickable(onClick = {}, onLongClick = onLongPress)
                .testTag("message_bubble_${message.id}")
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (message.forwarded && !message.deleted) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(bottom = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Forward,
                            contentDescription = "Forwarded",
                            tint = secondaryTextColor,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = "Forwarded",
                            style = MaterialTheme.typography.labelSmall,
                            fontStyle = FontStyle.Italic,
                            color = secondaryTextColor
                        )
                    }
                }

                if (!message.replyToPreview.isNullOrBlank() && !message.deleted) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = when {
                            isVanishMode -> Color.White.copy(alpha = 0.08f)
                            isMine -> Color.White.copy(alpha = 0.16f)
                            else -> MaterialTheme.colorScheme.surface.copy(alpha = 0.75f)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                    ) {
                        Text(
                            text = message.replyToPreview,
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                isVanishMode -> Color.White.copy(alpha = 0.85f)
                                isMine -> Color.White.copy(alpha = 0.9f)
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                }

                val att = message.attachment
                if (att != null && !message.deleted) {
                    if (att.mimeType.startsWith("image/")) {
                        val bmp by produceState<android.graphics.Bitmap?>(
                            initialValue = MediaCryptoHelper.getCachedBitmap(att.attachmentId),
                            key1 = att.attachmentId,
                            key2 = decryptedBytes
                        ) {
                            if (value == null && decryptedBytes != null) {
                                value = MediaCryptoHelper.decodeBitmapCached(att.attachmentId, decryptedBytes)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(190.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.Black.copy(alpha = 0.14f))
                                .clickable(enabled = decryptedBytes != null) {
                                    if (decryptedBytes != null) onViewFullImage(att, decryptedBytes)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            val currentBmp = bmp
                            if (currentBmp != null) {
                                Image(
                                    bitmap = currentBmp.asImageBitmap(),
                                    contentDescription = att.fileName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(24.dp),
                                        strokeWidth = 2.dp,
                                        color = if (isMine) Color.White else MaterialTheme.colorScheme.primary
                                    )
                                    if (downloadProgress != null) {
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            text = "${(downloadProgress * 100).toInt()}%",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = secondaryTextColor
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(5.dp))
                    } else {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isMine) Color.White.copy(alpha = 0.16f)
                            else MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onDownloadAttachment(att) }
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Description,
                                    contentDescription = "Document",
                                    tint = if (isMine) Color.White else MaterialTheme.colorScheme.primary
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = att.fileName,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = textColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = formatFileSize(att.sizeBytes),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = secondaryTextColor
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Filled.Download,
                                    contentDescription = "Download",
                                    tint = textColor,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                }

                if (message.messageKind == "AUDIO" && !message.deleted) {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    var isPlaying by remember { mutableStateOf(false) }
                    var playProgress by remember { mutableFloatStateOf(0f) }
                    var playTimeText by remember { mutableStateOf("0:00") }

                    DisposableEffect(message.id) {
                        onDispose {
                            if (com.example.media.VoiceNoteManager.isPlayingAudio(message.id)) {
                                com.example.media.VoiceNoteManager.stopPlayback()
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = when {
                                isVanishMode -> Color.White.copy(alpha = 0.14f)
                                isMine -> Color.White.copy(alpha = 0.2f)
                                else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                            },
                            modifier = Modifier
                                .size(36.dp)
                                .clickable {
                                    val audioId = message.attachment?.attachmentId ?: message.id
                                    if (isPlaying) {
                                        com.example.media.VoiceNoteManager.pauseVoiceNote()
                                        isPlaying = false
                                    } else {
                                        com.example.media.VoiceNoteManager.playVoiceNote(
                                            context = context,
                                            audioId = audioId,
                                            audioBytes = decryptedBytes,
                                            onProgress = { progress, curSec, _ ->
                                                isPlaying = true
                                                playProgress = progress
                                                playTimeText = String.format(java.util.Locale.US, "%d:%02d", curSec / 60, curSec % 60)
                                            },
                                            onCompletion = {
                                                isPlaying = false
                                                playProgress = 0f
                                                playTimeText = "0:00"
                                            }
                                        )
                                        if (decryptedBytes == null && message.attachment != null) {
                                            onLoadAttachment(message.attachment)
                                        }
                                    }
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = if (isPlaying) "Pause" else "Play",
                                    tint = textColor,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        // Waveform bars
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            val barHeights = listOf(6, 12, 18, 10, 16, 22, 14, 8, 16, 20, 12, 18, 14, 8, 12, 6)
                            barHeights.forEachIndexed { idx, heightDp ->
                                val active = (idx.toFloat() / barHeights.size.toFloat()) <= playProgress
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .height(heightDp.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(
                                            if (active) (if (isVanishMode) Color.White else MaterialTheme.colorScheme.primary)
                                            else secondaryTextColor
                                        )
                                )
                            }
                        }
                        Text(
                            text = playTimeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = secondaryTextColor
                        )
                    }
                }

                if (message.text.isNotBlank() && (att == null || message.messageKind != "FILE" || message.text != att.fileName)) {
                    if (message.decryptedSuccessfully && !message.text.contains("incompatible", ignoreCase = true)) {
                        Text(
                            text = message.text,
                            style = MaterialTheme.typography.bodyLarge,
                            fontStyle = if (message.deleted) FontStyle.Italic else FontStyle.Normal,
                            color = textColor
                        )
                    }
                }

                if (!message.decryptedSuccessfully || message.text.contains("incompatible", ignoreCase = true) || message.text.contains("Unable to decrypt", ignoreCase = true)) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "🔒 Message incompatible. Update WhatChat to view.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Spacer(Modifier.height(3.dp))

                Row(
                    modifier = Modifier.align(Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (message.edited && !message.deleted) {
                        Text(
                            text = "edited",
                            style = MaterialTheme.typography.labelSmall,
                            color = secondaryTextColor
                        )
                    }
                    Text(
                        text = formatMessageTime(message.timestampMillis),
                        style = MaterialTheme.typography.labelSmall,
                        color = secondaryTextColor
                    )
                    if (isMine && !message.deleted) {
                        val (icon, tint) = when (message.status) {
                            "READ" -> Icons.Filled.DoneAll to ReadReceiptDoubleCheck
                            "DELIVERED" -> Icons.Filled.DoneAll to SentCheckGray
                            "SENDING" -> Icons.Filled.Schedule to secondaryTextColor
                            else -> Icons.Filled.Check to SentCheckGray
                        }
                        Icon(
                            imageVector = icon,
                            contentDescription = message.status,
                            tint = tint,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }

        if (!message.reaction.isNullOrBlank() && !message.deleted) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.padding(top = 2.dp, start = 6.dp, end = 6.dp)
            ) {
                Text(
                    text = message.reaction,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }
    }
}
}
