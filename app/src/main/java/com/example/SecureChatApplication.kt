package com.example

import android.app.Application
import com.example.crypto.AndroidKeystoreVault
import com.example.crypto.E2eeProtocolEngine
import com.example.data.SecureChatRepository
import com.example.notifications.SecureNotificationHelper
import com.example.session.SecureChatSessionCoordinator
import com.example.webrtc.CallTonePlayer
import com.example.webrtc.WebRtcCallManager
import com.google.firebase.firestore.FirebaseFirestore

/**
 * Single-process Application container holding shared E2EE, repository, notification,
 * WebRTC, and session coordinator instances so UI and background services never diverge.
 */
class SecureChatApplication : Application() {

    lateinit var e2ee: E2eeProtocolEngine
        private set
    lateinit var repository: SecureChatRepository
        private set
    lateinit var notificationHelper: SecureNotificationHelper
        private set
    lateinit var webRtcManager: WebRtcCallManager
        private set
    lateinit var callTonePlayer: CallTonePlayer
        private set
    lateinit var sessionCoordinator: SecureChatSessionCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        val databaseId = getString(R.string.firestore_database_id)
        val db = FirebaseFirestore.getInstance(databaseId)
        val vault = AndroidKeystoreVault(this)

        e2ee = E2eeProtocolEngine(vault)
        repository = SecureChatRepository(db = db, e2ee = e2ee)
        notificationHelper = SecureNotificationHelper(this)
        webRtcManager = WebRtcCallManager(this)
        callTonePlayer = CallTonePlayer(this)
        sessionCoordinator = SecureChatSessionCoordinator(
            appContext = this,
            repository = repository,
            notificationHelper = notificationHelper,
            webRtcManager = webRtcManager,
            callTonePlayer = callTonePlayer
        )
    }
}
