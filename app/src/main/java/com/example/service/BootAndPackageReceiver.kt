package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.firebase.Firebase
import com.google.firebase.auth.auth

/**
 * Automatically restores the remoteMessaging background connection after device reboot,
 * OEM quick-boot, user unlock, or app update whenever a user is signed in.
 */
class BootAndPackageReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action in SUPPORTED_ACTIONS) {
            val appCtx = context.applicationContext
            val isSignedIn = runCatching { Firebase.auth.currentUser != null }.getOrDefault(false)
            if (isSignedIn) {
                BackgroundWatchdogJobService.schedulePeriodic(appCtx)
                BackgroundWatchdogJobService.scheduleImmediateRetry(appCtx, delayMs = 3_000L)
                SecureBackgroundService.start(appCtx)
            }
        }
    }

    companion object {
        val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_USER_UNLOCKED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )
    }
}
