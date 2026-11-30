package com.example

import android.app.Application
import com.example.crypto.AndroidKeystoreVault
import com.example.crypto.E2eeProtocolEngine
import com.example.data.LocalAppCacheStore
import com.example.data.SecureChatRepository
import com.example.notifications.SecureNotificationHelper
import com.example.session.SecureChatSessionCoordinator
import com.example.webrtc.CallTonePlayer
import com.example.webrtc.WebRtcCallManager
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.PersistentCacheSettings

/**
 * Single-process Application container holding shared E2EE, repository, notification,
 * WebRTC, and session coordinator instances so UI and background services never diverge.
 */
class SecureChatApplication : Application() {

    lateinit var e2ee: E2eeProtocolEngine
        private set
    lateinit var localCache: LocalAppCacheStore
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
        runCatching {
            if (com.google.firebase.FirebaseApp.getApps(this).isEmpty()) {
                val options = com.google.firebase.FirebaseOptions.Builder()
                    .setApplicationId("1:919210977488:android:4e0b3696b20b0ff85816d5")
                    .setProjectId("gen-lang-client-0385982600")
                    .setApiKey("AIzaSyCrsLrAuTmhJI8JPUcFta_C57FR_GBU8F0")
                    .setGcmSenderId("919210977488")
                    .setStorageBucket("gen-lang-client-0385982600.firebasestorage.app")
                    .build()
                com.google.firebase.FirebaseApp.initializeApp(this, options)
            }
        }
        val databaseId = getString(R.string.firestore_database_id)
        val firebaseApp = runCatching { com.google.firebase.FirebaseApp.getInstance() }.getOrNull()
        val db = if (firebaseApp != null) {
            FirebaseFirestore.getInstance(firebaseApp, databaseId)
        } else {
            FirebaseFirestore.getInstance(databaseId)
        }.apply {
            runCatching {
                firestoreSettings = FirebaseFirestoreSettings.Builder()
                    .setLocalCacheSettings(
                        PersistentCacheSettings.newBuilder()
                            .setSizeBytes(FirebaseFirestoreSettings.CACHE_SIZE_UNLIMITED)
                            .build()
                    )
                    .build()
            }
        }
        val vault = AndroidKeystoreVault(this)

        e2ee = E2eeProtocolEngine(vault)
        localCache = LocalAppCacheStore(vault)
        repository = SecureChatRepository(db = db, e2ee = e2ee)
        notificationHelper = SecureNotificationHelper(this)
        webRtcManager = WebRtcCallManager(this)
        callTonePlayer = CallTonePlayer(this)
        sessionCoordinator = SecureChatSessionCoordinator(
            appContext = this,
            repository = repository,
            notificationHelper = notificationHelper,
            webRtcManager = webRtcManager,
            callTonePlayer = callTonePlayer,
            localCache = localCache
        )
    }
}
