package com.example.service

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.example.SecureChatApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates Android's self-managed TelecomManager [ConnectionService] so Instant Voice and
 * VoIP calls retain microphone & foreground-service privileges even when the app is closed or
 * backgrounded on Android 10–16.
 */
object TelecomCallHelper {

    private const val TAG = "TelecomCallHelper"
    private const val ACCOUNT_ID = "whatchat_self_managed_calls"
    const val EXTRA_CALL_ID = "telecom_call_id"
    const val EXTRA_CALLER_NAME = "telecom_caller_name"
    const val EXTRA_IS_VIDEO = "telecom_is_video"
    const val EXTRA_IS_INSTANT_VOICE = "telecom_is_instant_voice"

    private val activeConnections = ConcurrentHashMap<String, SelfManagedConnection>()
    private val pendingRegistrations = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    fun phoneAccountHandle(context: Context): PhoneAccountHandle {
        val component = ComponentName(context.applicationContext, SelfManagedCallConnectionService::class.java)
        return PhoneAccountHandle(component, ACCOUNT_ID)
    }

    fun ensurePhoneAccountRegistered(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val appCtx = context.applicationContext
        if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.MANAGE_OWN_CALLS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return runCatching {
            val tm = appCtx.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager ?: return false
            val handle = phoneAccountHandle(appCtx)
            val existing = tm.getPhoneAccount(handle)
            if (existing != null) return true

            val account = PhoneAccount.builder(handle, "WhatChat Calls")
                .setCapabilities(
                    PhoneAccount.CAPABILITY_SELF_MANAGED or
                        PhoneAccount.CAPABILITY_SUPPORTS_VIDEO_CALLING
                )
                .build()
            tm.registerPhoneAccount(account)
            true
        }.getOrElse { err ->
            Log.w(TAG, "registerPhoneAccount failed: ${err.message}")
            false
        }
    }

    suspend fun registerIncomingSelfManagedCall(
        context: Context,
        callId: String,
        callerName: String,
        isVideo: Boolean,
        isInstantVoice: Boolean,
        timeoutMs: Long = 1_500L
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val appCtx = context.applicationContext
        if (!ensurePhoneAccountRegistered(appCtx)) return false

        if (activeConnections.containsKey(callId)) return true

        val deferred = CompletableDeferred<Boolean>()
        pendingRegistrations[callId] = deferred

        val started = runCatching {
            val tm = appCtx.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager ?: return false
            val handle = phoneAccountHandle(appCtx)
            if (!tm.isIncomingCallPermitted(handle)) {
                Log.w(TAG, "Telecom denied incoming call permission for $callId")
                pendingRegistrations.remove(callId)
                return false
            }
            val extras = Bundle().apply {
                putString(EXTRA_CALL_ID, callId)
                putString(EXTRA_CALLER_NAME, callerName)
                putBoolean(EXTRA_IS_VIDEO, isVideo)
                putBoolean(EXTRA_IS_INSTANT_VOICE, isInstantVoice)
                putParcelable(
                    TelecomManager.EXTRA_INCOMING_CALL_ADDRESS,
                    Uri.fromParts("sip", callId, null)
                )
                if (isVideo) {
                    putInt(
                        TelecomManager.EXTRA_START_CALL_WITH_VIDEO_STATE,
                        VideoProfile.STATE_BIDIRECTIONAL
                    )
                }
            }
            tm.addNewIncomingCall(handle, extras)
            true
        }.getOrElse { err ->
            Log.w(TAG, "addNewIncomingCall failed for $callId: ${err.message}")
            pendingRegistrations.remove(callId)
            false
        }

        if (!started) return false
        return withTimeoutOrNull(timeoutMs) { deferred.await() } ?: run {
            pendingRegistrations.remove(callId)
            activeConnections.containsKey(callId)
        }
    }

    fun isCallActiveInTelecom(callId: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return activeConnections.containsKey(callId)
    }

    fun markCallActive(callId: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        activeConnections[callId]?.let { conn ->
            runCatching { conn.setActive() }
        }
    }

    fun endCall(callId: String, localDisconnect: Boolean = true) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        pendingRegistrations.remove(callId)?.complete(false)
        activeConnections.remove(callId)?.let { conn ->
            runCatching {
                val cause = if (localDisconnect) DisconnectCause.LOCAL else DisconnectCause.REMOTE
                conn.setDisconnected(DisconnectCause(cause))
                conn.destroy()
            }
        }
    }

    internal fun onConnectionCreated(callId: String, connection: SelfManagedConnection) {
        activeConnections[callId] = connection
        pendingRegistrations.remove(callId)?.complete(true)
    }

    internal fun onConnectionFailed(callId: String) {
        activeConnections.remove(callId)
        pendingRegistrations.remove(callId)?.complete(false)
    }

    internal fun onConnectionRemoved(callId: String) {
        activeConnections.remove(callId)
    }
}

@RequiresApi(Build.VERSION_CODES.O)
internal class SelfManagedConnection(
    private val appContext: Context,
    val callId: String,
    private val isInstantVoice: Boolean
) : Connection() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onShowIncomingCallUi() {
        // WhatChat already displays CallStyle / full-screen incoming UI via SecureNotificationHelper.
    }

    override fun onAnswer(videoState: Int) {
        setActive()
        scope.launch {
            (appContext as? SecureChatApplication)?.sessionCoordinator?.acceptCallById(callId)
        }
    }

    override fun onReject() {
        TelecomCallHelper.onConnectionRemoved(callId)
        setDisconnected(DisconnectCause(DisconnectCause.REJECTED))
        destroy()
        scope.launch {
            (appContext as? SecureChatApplication)?.sessionCoordinator?.declineCallById(callId)
        }
    }

    override fun onDisconnect() {
        TelecomCallHelper.onConnectionRemoved(callId)
        setDisconnected(DisconnectCause(DisconnectCause.LOCAL))
        destroy()
        scope.launch {
            (appContext as? SecureChatApplication)?.sessionCoordinator?.endActiveCallById(callId)
        }
    }

    override fun onAbort() {
        TelecomCallHelper.onConnectionRemoved(callId)
        setDisconnected(DisconnectCause(DisconnectCause.CANCELED))
        destroy()
        if (!isInstantVoice) {
            scope.launch {
                (appContext as? SecureChatApplication)?.sessionCoordinator?.endActiveCallById(callId)
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
class SelfManagedCallConnectionService : ConnectionService() {

    override fun onCreateIncomingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ): Connection {
        val extras = request?.extras
        val callId = extras?.getString(TelecomCallHelper.EXTRA_CALL_ID).orEmpty()
        val callerName = extras?.getString(TelecomCallHelper.EXTRA_CALLER_NAME).orEmpty().ifBlank { "WhatChat Contact" }
        val isVideo = extras?.getBoolean(TelecomCallHelper.EXTRA_IS_VIDEO, false) ?: false
        val isInstantVoice = extras?.getBoolean(TelecomCallHelper.EXTRA_IS_INSTANT_VOICE, false) ?: false

        val connection = SelfManagedConnection(
            appContext = applicationContext,
            callId = callId,
            isInstantVoice = isInstantVoice
        ).apply {
            connectionProperties = Connection.PROPERTY_SELF_MANAGED
            audioModeIsVoip = true
            setCallerDisplayName(callerName, TelecomManager.PRESENTATION_ALLOWED)
            setAddress(
                request?.address ?: Uri.fromParts("sip", callId.ifBlank { "call" }, null),
                TelecomManager.PRESENTATION_ALLOWED
            )
            if (isVideo) {
                videoState = VideoProfile.STATE_BIDIRECTIONAL
            }
            if (isInstantVoice) {
                setActive()
                if (callId.isNotBlank()) {
                    CallForegroundService.start(
                        context = applicationContext,
                        callId = callId,
                        peerName = callerName,
                        isVideo = isVideo,
                        isInstantVoice = true
                    )
                }
            } else {
                setRinging()
            }
        }

        if (callId.isNotBlank()) {
            TelecomCallHelper.onConnectionCreated(callId, connection)
        }
        return connection
    }

    override fun onCreateIncomingConnectionFailed(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ) {
        val callId = request?.extras?.getString(TelecomCallHelper.EXTRA_CALL_ID).orEmpty()
        if (callId.isNotBlank()) {
            TelecomCallHelper.onConnectionFailed(callId)
        }
        super.onCreateIncomingConnectionFailed(connectionManagerPhoneAccount, request)
    }
}
