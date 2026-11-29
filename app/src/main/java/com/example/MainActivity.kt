package com.example

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.notifications.SecureNotificationHelper
import com.example.ui.DeepLinkLaunchEvent
import com.example.ui.SecureChatApp
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private val launchEventFlow = MutableStateFlow<DeepLinkLaunchEvent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        configureLockScreenBehavior()
        checkBatteryOptimization()
        handleIntent(intent)

        setContent {
            val launchEvent by launchEventFlow.collectAsStateWithLifecycle()
            SecureChatApp(
                launchEvent = launchEvent,
                onConsumeLaunchEvent = { launchEventFlow.value = null }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun configureLockScreenBehavior() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (intent?.getStringExtra(SecureNotificationHelper.EXTRA_CALL_ACTION) ==
                SecureNotificationHelper.ACTION_ANSWER_CALL
            ) {
                km?.requestDismissKeyguard(this, null)
            }
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.getStringExtra(SecureNotificationHelper.EXTRA_CALL_ACTION) ?: return
        val conversationId = intent.getStringExtra(SecureNotificationHelper.EXTRA_CONVERSATION_ID)
        val callId = intent.getStringExtra(SecureNotificationHelper.EXTRA_CALL_ID)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 &&
            action == SecureNotificationHelper.ACTION_ANSWER_CALL
        ) {
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.requestDismissKeyguard(this, null)
        }

        launchEventFlow.value = DeepLinkLaunchEvent(
            action = action,
            conversationId = conversationId,
            callId = callId,
            timestamp = System.currentTimeMillis()
        )
    }

    private fun checkBatteryOptimization() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm?.isIgnoringBatteryOptimizations(packageName) == false) {
                val prefs = getSharedPreferences("whatchat_battery_prefs", Context.MODE_PRIVATE)
                val promptedCount = prefs.getInt("prompt_count", 0)
                if (promptedCount < 2) {
                    prefs.edit().putInt("prompt_count", promptedCount + 1).apply()
                    runCatching {
                        startActivity(
                            Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:$packageName")
                            )
                        )
                    }
                }
            }
        }
    }
}
