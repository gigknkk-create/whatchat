package com.example.webrtc

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera1Enumerator
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraEnumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Genuine WebRTC real-time 1:1 audio & video call engine using Stream's maintained WebRTC SDK.
 * Handles hardware AEC/NS audio, Camera2/Camera1 video capture, STUN NAT traversal,
 * Unified Plan SDP Offer/Answer negotiation, Trickle ICE buffering, and Android AudioManager routing.
 */
class WebRtcCallManager(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val eglBase: EglBase by lazy {
        runCatching { EglBase.create() }.getOrElse {
            Log.w(TAG, "EglBase.create plain fallback: ${it.message}")
            EglBase.create(null, EglBase.CONFIG_PLAIN)
        }
    }
    val eglBaseContext: EglBase.Context
        get() = eglBase.eglBaseContext

    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var videoCapturer: CameraVideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private val pendingRemoteIceCandidates = mutableListOf<IceCandidate>()
    private val isRemoteDescriptionSet = AtomicBoolean(false)
    private val needsMicrophoneRefresh = AtomicBoolean(false)
    private val lock = Any()

    private val _localVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val localVideoTrack: StateFlow<VideoTrack?> = _localVideoTrack.asStateFlow()

    private val _remoteVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val remoteVideoTrack: StateFlow<VideoTrack?> = _remoteVideoTrack.asStateFlow()

    private val _iceConnectionState = MutableStateFlow("Connecting...")
    val iceConnectionState: StateFlow<String> = _iceConnectionState.asStateFlow()

    private val _hasRemoteAudio = MutableStateFlow(false)
    val hasRemoteAudio: StateFlow<Boolean> = _hasRemoteAudio.asStateFlow()

    private fun ensureFactory(): PeerConnectionFactory {
        synchronized(lock) {
            peerConnectionFactory?.let { return it }

            if (factoryInitialized.compareAndSet(false, true)) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(appContext)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions()
                )
            }

            val audioDeviceModule = JavaAudioDeviceModule.builder(appContext)
                .setUseHardwareAcousticEchoCanceler(true)
                .setUseHardwareNoiseSuppressor(true)
                .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                    override fun onWebRtcAudioRecordInitError(errorMessage: String?) {
                        Log.e(TAG, "AudioRecord init error: $errorMessage")
                        needsMicrophoneRefresh.set(true)
                    }
                    override fun onWebRtcAudioRecordStartError(
                        errorCode: JavaAudioDeviceModule.AudioRecordStartErrorCode?,
                        errorMessage: String?
                    ) {
                        Log.e(TAG, "AudioRecord start error ($errorCode): $errorMessage")
                        needsMicrophoneRefresh.set(true)
                    }
                    override fun onWebRtcAudioRecordError(errorMessage: String?) {
                        Log.e(TAG, "AudioRecord error: $errorMessage")
                    }
                })
                .setAudioTrackErrorCallback(object : JavaAudioDeviceModule.AudioTrackErrorCallback {
                    override fun onWebRtcAudioTrackInitError(errorMessage: String?) {
                        Log.e(TAG, "AudioTrack init error: $errorMessage")
                    }
                    override fun onWebRtcAudioTrackStartError(
                        errorCode: JavaAudioDeviceModule.AudioTrackStartErrorCode?,
                        errorMessage: String?
                    ) {
                        Log.e(TAG, "AudioTrack start error ($errorCode): $errorMessage")
                    }
                    override fun onWebRtcAudioTrackError(errorMessage: String?) {
                        Log.e(TAG, "AudioTrack error: $errorMessage")
                    }
                })
                .createAudioDeviceModule()

            val encoderFactory = DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true)
            val decoderFactory = DefaultVideoDecoderFactory(eglBase.eglBaseContext)

            val created = PeerConnectionFactory.builder()
                .setAudioDeviceModule(audioDeviceModule)
                .setVideoEncoderFactory(encoderFactory)
                .setVideoDecoderFactory(decoderFactory)
                .createPeerConnectionFactory()

            // Factory retains a native reference; safe to release Java wrapper.
            audioDeviceModule.release()
            peerConnectionFactory = created
            return created
        }
    }

    /**
     * Pre-warms native WebRTC factory off the main thread so first call connects instantaneously.
     */
    suspend fun warmUpFactory() {
        withContext(Dispatchers.Default) {
            runCatching { ensureFactory() }
        }
    }

    /**
     * Starts an outgoing WebRTC call, creates local audio/video tracks, and generates a real SDP Offer.
     */
    suspend fun createOutgoingOffer(
        isVideo: Boolean,
        speakerDefault: Boolean = isVideo,
        onLocalIceCandidate: (IceCandidate) -> Unit
    ): Result<String> = withContext(Dispatchers.Default) {
        try {
            closeSessionOnly()
            configureAudioForCall(speakerOn = speakerDefault)
            _iceConnectionState.value = "Ringing..."

            val pc = createPeerConnectionInternal(onLocalIceCandidate)
                ?: return@withContext Result.failure(IllegalStateException("Could not initialize WebRTC peer connection."))
            attachLocalMediaTracks(pc, isVideo = isVideo)

            val constraints = buildSdpConstraints(isVideo)
            val offer = createOfferSuspend(pc, constraints)
                ?: return@withContext Result.failure(IllegalStateException("Failed to create WebRTC offer."))
            val setLocalOk = setLocalDescriptionSuspend(pc, offer)
            if (!setLocalOk) {
                return@withContext Result.failure(IllegalStateException("Failed to set local SDP offer."))
            }
            Result.success(offer.description)
        } catch (e: Exception) {
            Log.e(TAG, "createOutgoingOffer failed", e)
            Result.failure(e)
        }
    }

    /**
     * Applies the Callee's SDP Answer on the Caller's PeerConnection and flushes buffered ICE candidates.
     */
    suspend fun applyRemoteAnswer(answerSdp: String): Result<Unit> {
        val pc = peerConnection ?: return Result.failure(IllegalStateException("No active PeerConnection"))
        return try {
            _iceConnectionState.value = "Connecting media..."
            val sdp = SessionDescription(SessionDescription.Type.ANSWER, answerSdp)
            val ok = setRemoteDescriptionSuspend(pc, sdp)
            if (!ok) return Result.failure(IllegalStateException("Failed to apply remote SDP answer."))
            isRemoteDescriptionSet.set(true)
            flushPendingIceCandidates(pc)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "applyRemoteAnswer failed", e)
            Result.failure(e)
        }
    }

    /**
     * Accepts an incoming WebRTC call: sets remote SDP Offer, attaches local tracks, and generates SDP Answer.
     */
    suspend fun acceptIncomingOffer(
        offerSdp: String,
        isVideo: Boolean,
        speakerDefault: Boolean = isVideo,
        onLocalIceCandidate: (IceCandidate) -> Unit
    ): Result<String> = withContext(Dispatchers.Default) {
        try {
            closeSessionOnly()
            configureAudioForCall(speakerOn = speakerDefault)
            _iceConnectionState.value = "Connecting media..."

            val pc = createPeerConnectionInternal(onLocalIceCandidate)
                ?: return@withContext Result.failure(IllegalStateException("Could not initialize WebRTC peer connection."))
            attachLocalMediaTracks(pc, isVideo = isVideo)

            val remoteOffer = SessionDescription(SessionDescription.Type.OFFER, offerSdp)
            val setRemoteOk = setRemoteDescriptionSuspend(pc, remoteOffer)
            if (!setRemoteOk) {
                return@withContext Result.failure(IllegalStateException("Failed to apply incoming SDP offer."))
            }
            isRemoteDescriptionSet.set(true)
            flushPendingIceCandidates(pc)

            val constraints = buildSdpConstraints(isVideo)
            val answer = createAnswerSuspend(pc, constraints)
                ?: return@withContext Result.failure(IllegalStateException("Failed to create WebRTC answer."))
            val setLocalOk = setLocalDescriptionSuspend(pc, answer)
            if (!setLocalOk) {
                return@withContext Result.failure(IllegalStateException("Failed to set local SDP answer."))
            }
            Result.success(answer.description)
        } catch (e: Exception) {
            Log.e(TAG, "acceptIncomingOffer failed", e)
            Result.failure(e)
        }
    }

    /**
     * Starts local camera/audio preview only (used when testing a self-call in Saved Notes).
     */
    fun startSelfPreview(isVideo: Boolean) {
        closeSessionOnly()
        configureAudioForCall(speakerOn = isVideo)
        _iceConnectionState.value = "Local self-test"
        val factory = ensureFactory()
        if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
            val aSource = factory.createAudioSource(buildAudioConstraints())
            audioSource = aSource
            localAudioTrack = factory.createAudioTrack(LOCAL_AUDIO_TRACK_ID, aSource).apply {
                setEnabled(true)
            }
        }
        if (isVideo && hasPermission(Manifest.permission.CAMERA)) {
            startLocalVideoCapture(factory)
        }
    }

    /**
     * Adds a remote Trickle ICE candidate (buffered safely if remote SDP is not yet applied).
     */
    fun addRemoteIceCandidate(sdpMid: String, sdpMLineIndex: Int, candidate: String) {
        val ice = IceCandidate(sdpMid, sdpMLineIndex, candidate)
        synchronized(lock) {
            val pc = peerConnection
            if (pc != null && isRemoteDescriptionSet.get()) {
                try {
                    pc.addIceCandidate(ice)
                } catch (e: Exception) {
                    Log.w(TAG, "addIceCandidate warning: ${e.message}")
                }
            } else {
                pendingRemoteIceCandidates.add(ice)
            }
        }
    }

    fun setMicrophoneMuted(muted: Boolean) {
        localAudioTrack?.setEnabled(!muted)
        try {
            audioManager.isMicrophoneMute = muted
        } catch (e: Exception) {
            Log.w(TAG, "setMicrophoneMute failed: ${e.message}")
        }
    }

    fun setSpeakerphoneEnabled(enabled: Boolean) {
        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val targetType = if (enabled) {
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } else {
                    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                }
                val device = audioManager.availableCommunicationDevices
                    .firstOrNull { it.type == targetType }
                if (device != null) {
                    audioManager.setCommunicationDevice(device)
                } else if (!enabled) {
                    audioManager.clearCommunicationDevice()
                }
            } else {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = enabled
            }
        } catch (e: Exception) {
            Log.w(TAG, "setSpeakerphoneEnabled failed: ${e.message}")
        }
    }

    fun setCameraEnabled(enabled: Boolean) {
        _localVideoTrack.value?.setEnabled(enabled)
    }

    fun switchCamera(onSwitched: (isFront: Boolean) -> Unit = {}) {
        val capturer = videoCapturer ?: return
        try {
            capturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
                override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                    onSwitched(isFrontCamera)
                }
                override fun onCameraSwitchError(errorDescription: String?) {
                    Log.w(TAG, "switchCamera error: $errorDescription")
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "switchCamera threw: ${e.message}")
        }
    }

    /**
     * Re-creates the local microphone track on an active PeerConnection if initial capture was
     * blocked while starting from the background (e.g., Android 14+ background mic rules).
     */
    fun refreshLocalMicrophoneIfNeeded(muted: Boolean = false) {
        if (!needsMicrophoneRefresh.getAndSet(false)) return
        if (!hasPermission(Manifest.permission.RECORD_AUDIO)) return
        synchronized(lock) {
            val pc = peerConnection ?: return
            val factory = peerConnectionFactory ?: return
            val audioSender = pc.senders.firstOrNull { it.track()?.kind() == "audio" } ?: return
            try {
                val newSource = factory.createAudioSource(buildAudioConstraints())
                val newTrack = factory.createAudioTrack("${LOCAL_AUDIO_TRACK_ID}_r", newSource).apply {
                    setEnabled(!muted)
                }
                audioSender.setTrack(newTrack, false)
                try {
                    localAudioTrack?.dispose()
                    audioSource?.dispose()
                } catch (_: Exception) {
                }
                audioSource = newSource
                localAudioTrack = newTrack
                Log.d(TAG, "Refreshed local microphone track in foreground")
            } catch (e: Exception) {
                Log.w(TAG, "refreshLocalMicrophoneIfNeeded failed: ${e.message}")
            }
        }
    }

    /**
     * Ends the active WebRTC call session and frees camera/microphone/audio focus while keeping the
     * shared factory ready for future calls.
     */
    fun endSession() {
        needsMicrophoneRefresh.set(false)
        closeSessionOnly()
        restoreAudioAfterCall()
    }

    /**
     * Releases all WebRTC resources including PeerConnectionFactory and EglBase (call on ViewModel.onCleared).
     */
    fun releaseAll() {
        endSession()
        synchronized(lock) {
            try {
                peerConnectionFactory?.dispose()
            } catch (_: Exception) {
            }
            peerConnectionFactory = null
            try {
                eglBase.release()
            } catch (_: Exception) {
            }
        }
    }

    // -------------------------------------------------------------------------
    // Internal PeerConnection, Media Track & Audio Routing Helpers
    // -------------------------------------------------------------------------

    private fun createPeerConnectionInternal(
        onLocalIceCandidate: (IceCandidate) -> Unit
    ): PeerConnection? {
        val factory = ensureFactory()
        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun2.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun3.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun4.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer()
        )
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
        }

        val observer = object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate != null) {
                    onLocalIceCandidate(candidate)
                }
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                val track = transceiver?.receiver?.track() ?: return
                handleRemoteTrack(track)
            }

            override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
                receiver?.track()?.let { handleRemoteTrack(it) }
            }

            override fun onAddStream(stream: MediaStream?) {
                stream?.audioTracks?.firstOrNull()?.let { handleRemoteTrack(it) }
                stream?.videoTracks?.firstOrNull()?.let { handleRemoteTrack(it) }
            }

            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                Log.d(TAG, "ICE state -> $newState")
                _iceConnectionState.value = when (newState) {
                    PeerConnection.IceConnectionState.NEW -> "Initializing..."
                    PeerConnection.IceConnectionState.CHECKING -> "Connecting..."
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> "Connected"
                    PeerConnection.IceConnectionState.DISCONNECTED -> "Reconnecting..."
                    PeerConnection.IceConnectionState.FAILED -> "Connection failed (check network)"
                    PeerConnection.IceConnectionState.CLOSED -> "Ended"
                    null -> "Connecting..."
                }
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                Log.d(TAG, "PeerConnection state -> $newState")
                if (newState == PeerConnection.PeerConnectionState.CONNECTED) {
                    _iceConnectionState.value = "Connected"
                } else if (newState == PeerConnection.PeerConnectionState.FAILED) {
                    _iceConnectionState.value = "Connection failed (check network)"
                }
            }

            override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(dataChannel: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
        }

        val created = factory.createPeerConnection(rtcConfig, observer)
        synchronized(lock) {
            peerConnection = created
        }
        return created
    }

    private fun handleRemoteTrack(track: org.webrtc.MediaStreamTrack) {
        when (track) {
            is VideoTrack -> {
                track.setEnabled(true)
                _remoteVideoTrack.value = track
                Log.d(TAG, "Remote VideoTrack attached: ${track.id()}")
            }
            is AudioTrack -> {
                track.setEnabled(true)
                try {
                    track.setVolume(1.0)
                } catch (_: Exception) {
                }
                _hasRemoteAudio.value = true
                Log.d(TAG, "Remote AudioTrack attached: ${track.id()}")
            }
        }
    }

    private fun attachLocalMediaTracks(pc: PeerConnection, isVideo: Boolean) {
        val factory = ensureFactory()

        // 1. Local Audio Track (Voice)
        if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
            val aSource = factory.createAudioSource(buildAudioConstraints())
            val aTrack = factory.createAudioTrack(LOCAL_AUDIO_TRACK_ID, aSource).apply {
                setEnabled(true)
            }
            audioSource = aSource
            localAudioTrack = aTrack
            pc.addTrack(aTrack, listOf(LOCAL_STREAM_ID))
        } else {
            Log.w(TAG, "RECORD_AUDIO permission not granted; audio capture skipped")
        }

        // 2. Local Video Track (Camera2 / Camera1)
        if (isVideo && hasPermission(Manifest.permission.CAMERA)) {
            val vTrack = startLocalVideoCapture(factory)
            if (vTrack != null) {
                pc.addTrack(vTrack, listOf(LOCAL_STREAM_ID))
            }
        }
    }

    private fun startLocalVideoCapture(factory: PeerConnectionFactory): VideoTrack? {
        val capturer = createCameraCapturer() ?: run {
            Log.w(TAG, "No camera capturer available on device")
            return null
        }
        val helper = SurfaceTextureHelper.create("SecureChatCapture", eglBase.eglBaseContext)
        val vSource = factory.createVideoSource(capturer.isScreencast)
        capturer.initialize(helper, appContext, vSource.capturerObserver)
        try {
            capturer.startCapture(640, 480, 24)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start camera capture", e)
        }
        val vTrack = factory.createVideoTrack(LOCAL_VIDEO_TRACK_ID, vSource).apply {
            setEnabled(true)
        }
        videoCapturer = capturer
        surfaceTextureHelper = helper
        videoSource = vSource
        _localVideoTrack.value = vTrack
        return vTrack
    }

    private fun createCameraCapturer(): CameraVideoCapturer? {
        val enumerator: CameraEnumerator = if (Camera2Enumerator.isSupported(appContext)) {
            Camera2Enumerator(appContext)
        } else {
            Camera1Enumerator(true)
        }
        val names = enumerator.deviceNames
        // Prefer front-facing camera first
        for (name in names) {
            if (enumerator.isFrontFacing(name)) {
                enumerator.createCapturer(name, null)?.let { return it }
            }
        }
        // Fallback to any available camera
        for (name in names) {
            if (!enumerator.isFrontFacing(name)) {
                enumerator.createCapturer(name, null)?.let { return it }
            }
        }
        return null
    }

    private fun flushPendingIceCandidates(pc: PeerConnection) {
        val toFlush: List<IceCandidate>
        synchronized(lock) {
            toFlush = pendingRemoteIceCandidates.toList()
            pendingRemoteIceCandidates.clear()
        }
        toFlush.forEach { ice ->
            try {
                pc.addIceCandidate(ice)
            } catch (e: Exception) {
                Log.w(TAG, "flushPendingIceCandidates warning: ${e.message}")
            }
        }
    }

    private fun buildAudioConstraints(): MediaConstraints = MediaConstraints().apply {
        mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
        mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
        mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
        mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
    }

    private fun buildSdpConstraints(isVideo: Boolean): MediaConstraints = MediaConstraints().apply {
        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", if (isVideo) "true" else "false"))
    }

    private fun configureAudioForCall(speakerOn: Boolean) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener {}
                    .build()
                audioFocusRequest = req
                audioManager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    null,
                    AudioManager.STREAM_VOICE_CALL,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                )
            }
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager.isMicrophoneMute = false
            setSpeakerphoneEnabled(speakerOn)
        } catch (e: Exception) {
            Log.w(TAG, "configureAudioForCall warning: ${e.message}")
        }
    }

    private fun restoreAudioAfterCall() {
        try {
            audioManager.isMicrophoneMute = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = false
            }
            audioManager.mode = AudioManager.MODE_NORMAL
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            }
        } catch (e: Exception) {
            Log.w(TAG, "restoreAudioAfterCall warning: ${e.message}")
        }
    }

    private fun closeSessionOnly() {
        synchronized(lock) {
            isRemoteDescriptionSet.set(false)
            needsMicrophoneRefresh.set(false)
            pendingRemoteIceCandidates.clear()
            _remoteVideoTrack.value = null
            _localVideoTrack.value = null
            _hasRemoteAudio.value = false
            _iceConnectionState.value = "Connecting..."

            try {
                videoCapturer?.stopCapture()
            } catch (_: Exception) {
            }
            try {
                videoCapturer?.dispose()
            } catch (_: Exception) {
            }
            videoCapturer = null

            try {
                surfaceTextureHelper?.dispose()
            } catch (_: Exception) {
            }
            surfaceTextureHelper = null

            try {
                videoSource?.dispose()
            } catch (_: Exception) {
            }
            videoSource = null

            try {
                localAudioTrack?.setEnabled(false)
                localAudioTrack?.dispose()
            } catch (_: Exception) {
            }
            localAudioTrack = null

            try {
                audioSource?.dispose()
            } catch (_: Exception) {
            }
            audioSource = null

            try {
                peerConnection?.close()
                peerConnection?.dispose()
            } catch (_: Exception) {
            }
            peerConnection = null
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    private suspend fun createOfferSuspend(
        pc: PeerConnection,
        constraints: MediaConstraints
    ): SessionDescription? = suspendCancellableCoroutine { cont ->
        pc.createOffer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (cont.isActive) cont.resume(sdp)
            }
            override fun onCreateFailure(error: String?) {
                Log.e(TAG, "createOffer failed: $error")
                if (cont.isActive) cont.resume(null)
            }
        }, constraints)
    }

    private suspend fun createAnswerSuspend(
        pc: PeerConnection,
        constraints: MediaConstraints
    ): SessionDescription? = suspendCancellableCoroutine { cont ->
        pc.createAnswer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (cont.isActive) cont.resume(sdp)
            }
            override fun onCreateFailure(error: String?) {
                Log.e(TAG, "createAnswer failed: $error")
                if (cont.isActive) cont.resume(null)
            }
        }, constraints)
    }

    private suspend fun setLocalDescriptionSuspend(
        pc: PeerConnection,
        sdp: SessionDescription
    ): Boolean = suspendCancellableCoroutine { cont ->
        pc.setLocalDescription(object : SdpObserverAdapter() {
            override fun onSetSuccess() {
                if (cont.isActive) cont.resume(true)
            }
            override fun onSetFailure(error: String?) {
                Log.e(TAG, "setLocalDescription failed: $error")
                if (cont.isActive) cont.resume(false)
            }
        }, sdp)
    }

    private suspend fun setRemoteDescriptionSuspend(
        pc: PeerConnection,
        sdp: SessionDescription
    ): Boolean = suspendCancellableCoroutine { cont ->
        pc.setRemoteDescription(object : SdpObserverAdapter() {
            override fun onSetSuccess() {
                if (cont.isActive) cont.resume(true)
            }
            override fun onSetFailure(error: String?) {
                Log.e(TAG, "setRemoteDescription failed: $error")
                if (cont.isActive) cont.resume(false)
            }
        }, sdp)
    }

    private open class SdpObserverAdapter : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }

    companion object {
        private const val TAG = "WebRtcCallManager"
        private const val LOCAL_STREAM_ID = "ARDAMS"
        private const val LOCAL_AUDIO_TRACK_ID = "ARDAMSa0"
        private const val LOCAL_VIDEO_TRACK_ID = "ARDAMSv0"
        private val factoryInitialized = AtomicBoolean(false)
    }
}
