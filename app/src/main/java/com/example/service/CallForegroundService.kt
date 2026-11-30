package com.example.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.SecureChatApplication
import com.example.notifications.SecureNotificationHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Active-call foreground service keeping WebRTC microphone & camera streams uninterrupted
 * if the user locks their screen or switches apps during an audio, video, or Instant Voice call.
 */
class CallForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val callId = intent?.getStringExtra(EXTRA_CALL_ID).orEmpty()
        val peerName = intent?.getStringExtra(EXTRA_PEER_NAME).orEmpty().ifBlank { "Contact" }
        val isVideo = intent?.getBooleanExtra(EXTRA_IS_VIDEO, false) ?: false
        val isInstantVoice = intent?.getBooleanExtra(EXTRA_IS_INSTANT_VOICE, false) ?: false

        if (callId.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        val hasAudio = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasAudio) {
            Log.w(TAG, "RECORD_AUDIO missing; stopping CallForegroundService")
            stopSelf()
            return START_NOT_STICKY
        }

        val hasCamera = isVideo && ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        val app = applicationContext as? SecureChatApplication
        val notification = (app?.notificationHelper ?: SecureNotificationHelper(this))
            .buildOngoingCallNotification(
                callId = callId,
                peerName = peerName,
                isVideo = isVideo,
                isInstantVoice = isInstantVoice
            )

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (hasCamera) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            type
        } else {
            0
        }

        return try {
            ServiceCompat.startForeground(
                this,
                SecureNotificationHelper.NOTIFICATION_ID_ONGOING_CALL,
                notification,
                fgsType
            )
            _isRunningFlow.value = true
            isServiceRunning = true
            START_NOT_STICKY
        } catch (e: SecurityException) {
            Log.w(TAG, "Cannot start call foreground service from current state: ${e.message}")
            _isRunningFlow.value = false
            isServiceRunning = false
            stopSelf()
            START_NOT_STICKY
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            ) {
                Log.w(TAG, "CallForegroundService start blocked in background: ${e.message}")
            } else {
                Log.w(TAG, "CallForegroundService error: ${e.message}")
            }
            _isRunningFlow.value = false
            isServiceRunning = false
            stopSelf()
            START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        _isRunningFlow.value = false
        isServiceRunning = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CallForegroundService"
        private const val EXTRA_CALL_ID = "call_id"
        private const val EXTRA_PEER_NAME = "peer_name"
        private const val EXTRA_IS_VIDEO = "is_video"
        private const val EXTRA_IS_INSTANT_VOICE = "is_instant_voice"

        private val _isRunningFlow = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()

        @Volatile
        var isServiceRunning: Boolean = false
            private set

        fun start(
            context: Context,
            callId: String,
            peerName: String,
            isVideo: Boolean,
            isInstantVoice: Boolean
        ): Boolean {
            val intent = Intent(context, CallForegroundService::class.java).apply {
                putExtra(EXTRA_CALL_ID, callId)
                putExtra(EXTRA_PEER_NAME, peerName)
                putExtra(EXTRA_IS_VIDEO, isVideo)
                putExtra(EXTRA_IS_INSTANT_VOICE, isInstantVoice)
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: Exception) {
                Log.w(TAG, "Could not launch CallForegroundService: ${e.message}")
                false
            }
        }

        suspend fun startAndAwaitRunning(
            context: Context,
            callId: String,
            peerName: String,
            isVideo: Boolean,
            isInstantVoice: Boolean,
            timeoutMs: Long = 700L
        ): Boolean {
            if (isServiceRunning) return true
            if (!start(context, callId, peerName, isVideo, isInstantVoice)) return false
            return withTimeoutOrNull(timeoutMs) {
                isRunningFlow.first { it }
            } == true
        }

        fun stop(context: Context) {
            _isRunningFlow.value = false
            isServiceRunning = false
            try {
                context.stopService(Intent(context, CallForegroundService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
