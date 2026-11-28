package com.example.ui.screens

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.data.CallHistoryItem
import com.example.data.isEffectivelyOnline
import com.example.ui.components.EmptyStateView
import com.example.ui.components.UserAvatar
import com.example.ui.components.formatCallDuration
import com.example.ui.components.formatConversationTime
import com.example.ui.theme.ErrorCrimsonLight
import com.example.ui.theme.OnlineGreen
import com.example.ui.viewmodel.ActiveCallUiState
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

@Composable
fun CallHistoryScreen(
    calls: List<CallHistoryItem>,
    presenceNowMillis: Long,
    onCallBackAudio: (CallHistoryItem) -> Unit,
    onCallBackVideo: (CallHistoryItem) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.nav_calls),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (calls.isEmpty()) {
            EmptyStateView(
                icon = Icons.Filled.Call,
                title = stringResource(R.string.empty_calls_title),
                subtitle = stringResource(R.string.empty_calls_subtitle),
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 4.dp)
            ) {
                items(calls, key = { it.call.id }) { item ->
                    val name = item.peerProfile?.displayName ?: "Contact"
                    val isMissed = item.call.status == "MISSED" || item.call.status == "DECLINED"
                    val isVideo = item.call.callType == "VIDEO"

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        UserAvatar(
                            displayName = name,
                            avatarBase64 = item.peerProfile?.avatarBase64,
                            size = 46.dp,
                            online = item.peerProfile.isEffectivelyOnline(presenceNowMillis)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = name,
                                style = MaterialTheme.typography.titleMedium,
                                color = if (isMissed) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                val dirIcon = when {
                                    isMissed -> Icons.AutoMirrored.Filled.CallMissed
                                    item.isOutgoing -> Icons.AutoMirrored.Filled.CallMade
                                    else -> Icons.AutoMirrored.Filled.CallReceived
                                }
                                Icon(
                                    imageVector = dirIcon,
                                    contentDescription = item.call.status,
                                    tint = if (isMissed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(14.dp)
                                )
                                val detail = if (item.call.durationSeconds > 0) {
                                    formatCallDuration(item.call.durationSeconds)
                                } else {
                                    item.call.status.lowercase().replaceFirstChar { it.uppercase() }
                                }
                                Text(
                                    text = "$detail · ${formatConversationTime(item.timestampMillis)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(onClick = { onCallBackAudio(item) }) {
                            Icon(
                                imageVector = Icons.Filled.Call,
                                contentDescription = "Audio call",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (isVideo) {
                            IconButton(onClick = { onCallBackVideo(item) }) {
                                Icon(
                                    imageVector = Icons.Filled.Videocam,
                                    contentDescription = "Video call",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        } else {
                            IconButton(onClick = { onCallBackVideo(item) }) {
                                Icon(
                                    imageVector = Icons.Filled.Videocam,
                                    contentDescription = "Video call",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                        modifier = Modifier.padding(start = 74.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun IncomingCallOverlay(
    incomingCall: CallHistoryItem,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    val isVideo = incomingCall.call.callType == "VIDEO"
    val isInstantVoice = incomingCall.call.callType == "INSTANT_AUDIO"
    val callerName = incomingCall.peerProfile?.displayName ?: "Contact"

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0D1117))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(28.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = Color(0xFF10B981),
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = when {
                        isVideo -> stringResource(R.string.call_incoming_video)
                        isInstantVoice -> stringResource(R.string.call_instant_voice)
                        else -> stringResource(R.string.call_incoming_audio)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = Color(0xFFD1D5DB)
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                UserAvatar(
                    displayName = callerName,
                    avatarBase64 = incomingCall.peerProfile?.avatarBase64,
                    size = 108.dp
                )
                Spacer(Modifier.height(20.dp))
                Text(
                    text = callerName,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Surface(
                        shape = CircleShape,
                        color = ErrorCrimsonLight,
                        modifier = Modifier
                            .size(68.dp)
                            .clickable(onClick = onDecline)
                            .testTag("decline_call_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.CallEnd, contentDescription = "Decline call", tint = Color.White, modifier = Modifier.size(28.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Decline", color = Color(0xFFD1D5DB), style = MaterialTheme.typography.labelMedium)
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Surface(
                        shape = CircleShape,
                        color = OnlineGreen,
                        modifier = Modifier
                            .size(68.dp)
                            .clickable(onClick = onAccept)
                            .testTag("accept_call_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isVideo) Icons.Filled.Videocam else Icons.Filled.Call,
                                contentDescription = "Accept call",
                                tint = Color.White,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Accept", color = Color(0xFFD1D5DB), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
fun ActiveCallScreen(
    state: ActiveCallUiState,
    eglBaseContext: EglBase.Context,
    localVideoTrack: VideoTrack?,
    remoteVideoTrack: VideoTrack?,
    iceStatus: String,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleCamera: () -> Unit,
    onSwitchCamera: () -> Unit,
    onTogglePip: () -> Unit,
    onEndCall: () -> Unit
) {
    BackHandler(onBack = onTogglePip)

    val isVideo = state.call.callType == "VIDEO"
    val isInstantVoice = state.call.callType == "INSTANT_AUDIO"
    val peerName = state.peerProfile?.displayName ?: "Contact"

    val statusText = when (state.call.status) {
        "RINGING" -> if (state.isOutgoing) {
            if (isInstantVoice) "Connecting instant voice..." else "Ringing..."
        } else "Connecting..."
        "ACTIVE" -> {
            if (state.elapsedSeconds > 0 || iceStatus == "Connected" || iceStatus == "Local self-test") {
                formatCallDuration(state.elapsedSeconds)
            } else {
                iceStatus
            }
        }
        else -> iceStatus
    }

    val showRemoteFull = isVideo && remoteVideoTrack != null
    val showLocalFull = isVideo && remoteVideoTrack == null && localVideoTrack != null && state.isCameraEnabled && !state.isPipMinimized
    val showLocalPip = isVideo && localVideoTrack != null && state.isCameraEnabled && (remoteVideoTrack != null || state.isPipMinimized)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0D1117))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        if (showRemoteFull) {
            WebRtcVideoView(
                videoTrack = remoteVideoTrack,
                eglBaseContext = eglBaseContext,
                mirror = false,
                zOrderMediaOverlay = false,
                modifier = Modifier.fillMaxSize()
            )
            VideoControlsScrim()
        } else if (showLocalFull) {
            WebRtcVideoView(
                videoTrack = localVideoTrack,
                eglBaseContext = eglBaseContext,
                mirror = state.isFrontCamera,
                zOrderMediaOverlay = false,
                modifier = Modifier.fillMaxSize()
            )
            VideoControlsScrim()
        } else {
            // Clean Audio / Camera-Off Backdrop
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                UserAvatar(
                    displayName = peerName,
                    avatarBase64 = state.peerProfile?.avatarBase64,
                    size = 104.dp
                )
                Spacer(Modifier.height(18.dp))
                Text(
                    text = peerName,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF9CA3AF)
                )
            }
        }

        // Minimal Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = Color(0xFF10B981),
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = peerName,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = if (isInstantVoice) "${stringResource(R.string.call_instant_voice)} · $statusText" else statusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFFD1D5DB),
                    modifier = if (isInstantVoice) Modifier.testTag("instant_voice_badge") else Modifier
                )
            }
            if (isVideo) {
                IconButton(
                    onClick = onTogglePip,
                    modifier = Modifier.testTag("toggle_pip_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.PictureInPictureAlt,
                        contentDescription = "Toggle PiP",
                        tint = Color.White
                    )
                }
            }
        }

        // Picture-in-Picture Local Video Window
        if (showLocalPip) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 72.dp, end = 16.dp)
                    .size(width = 108.dp, height = 152.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .border(1.5.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                    .clickable(onClick = onTogglePip)
            ) {
                WebRtcVideoView(
                    videoTrack = localVideoTrack,
                    eglBaseContext = eglBaseContext,
                    mirror = state.isFrontCamera,
                    zOrderMediaOverlay = true,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Floating Bottom Call Controls
        Surface(
            shape = RoundedCornerShape(32.dp),
            color = Color(0xD9161B22),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 24.dp, vertical = 22.dp)
                .fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CallControlCircle(
                    icon = if (state.isMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                    contentDescription = if (state.isMuted) "Unmute" else "Mute",
                    active = state.isMuted,
                    onClick = onToggleMute,
                    tag = "call_mute_button"
                )
                if (isVideo) {
                    CallControlCircle(
                        icon = if (state.isCameraEnabled) Icons.Filled.Videocam else Icons.Filled.VideocamOff,
                        contentDescription = if (state.isCameraEnabled) "Camera off" else "Camera on",
                        active = !state.isCameraEnabled,
                        onClick = onToggleCamera,
                        tag = "call_camera_toggle"
                    )
                    CallControlCircle(
                        icon = Icons.Filled.Cameraswitch,
                        contentDescription = "Switch camera",
                        active = false,
                        onClick = onSwitchCamera,
                        tag = "call_switch_camera"
                    )
                } else {
                    CallControlCircle(
                        icon = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = "Speaker",
                        active = state.isSpeakerOn,
                        onClick = onToggleSpeaker,
                        tag = "call_speaker_toggle"
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = ErrorCrimsonLight,
                    modifier = Modifier
                        .size(56.dp)
                        .clickable(onClick = onEndCall)
                        .testTag("end_call_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.CallEnd,
                            contentDescription = "End call",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoControlsScrim() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0x80000000), Color.Transparent, Color(0x99000000))
                )
            )
    )
}

@Composable
private fun WebRtcVideoView(
    videoTrack: VideoTrack?,
    eglBaseContext: EglBase.Context,
    mirror: Boolean,
    zOrderMediaOverlay: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var initialized by remember { mutableStateOf(false) }

    val renderer = remember(context) {
        SurfaceViewRenderer(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            init(eglBaseContext, null)
            setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
            setEnableHardwareScaler(true)
            initialized = true
        }
    }

    DisposableEffect(renderer, zOrderMediaOverlay, mirror) {
        renderer.setMirror(mirror)
        renderer.setZOrderMediaOverlay(zOrderMediaOverlay)
        onDispose {}
    }

    DisposableEffect(renderer, videoTrack) {
        if (initialized && videoTrack != null) {
            try {
                videoTrack.addSink(renderer)
            } catch (_: Exception) {
            }
        }
        onDispose {
            try {
                videoTrack?.removeSink(renderer)
            } catch (_: Exception) {
            }
        }
    }

    DisposableEffect(renderer) {
        onDispose {
            try {
                renderer.release()
            } catch (_: Exception) {
            }
        }
    }

    AndroidView(
        factory = { renderer },
        modifier = modifier
    )
}

@Composable
private fun CallControlCircle(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
    tag: String
) {
    Surface(
        shape = CircleShape,
        color = if (active) Color.White else Color(0xFF21262D),
        modifier = Modifier
            .size(50.dp)
            .clickable(onClick = onClick)
            .testTag(tag)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (active) Color(0xFF0D1117) else Color.White,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}
