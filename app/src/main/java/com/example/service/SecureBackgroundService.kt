package com.example.service

import android.app.AlarmManager
import android.app.ForegroundServiceStartNotAllowedException
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.SecureChatApplication
import com.example.notifications.SecureNotificationHelper
import com.google.firebase.Firebase
import com.google.firebase.auth.auth

/**
 * Persistent remoteMessaging foreground service keeping Firestore message, normal call,
 * and Instant Voice listeners alive when the app UI is backgrounded or swiped from recents.
 */
class SecureBackgroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        promoteToForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Firebase.auth.currentUser == null) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        promoteToForeground()
        (applicationContext as? SecureChatApplication)?.let { app ->
            app.sessionCoordinator.onBackgroundServiceStateChanged(true)
            app.sessionCoordinator.ensureListeningForCurrentUser()
            app.sessionCoordinator.triggerBackgroundNotificationCatchup()
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Re-ensure service remains alive after user swipes the activity task from Recents (crucial for MIUI/Redmi)
        if (Firebase.auth.currentUser != null) {
            val restartIntent = Intent(applicationContext, SecureBackgroundService::class.java)
            val pendingIntent = PendingIntent.getService(
                applicationContext,
                999,
                restartIntent,
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarmManager = getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            try {
                alarmManager?.set(
                    AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + 1000L,
                    pendingIntent
                )
            } catch (_: Exception) {
                start(applicationContext)
            }
        }
    }

    override fun onDestroy() {
        (applicationContext as? SecureChatApplication)
            ?.sessionCoordinator
            ?.onBackgroundServiceStateChanged(false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
        // Wakeup watchdog if destroyed unexpectedly by OS memory trimmer
        if (Firebase.auth.currentUser != null) {
            val restartIntent = Intent(applicationContext, SecureBackgroundService::class.java)
            val pendingIntent = PendingIntent.getService(
                applicationContext,
                999,
                restartIntent,
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarmManager = getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            try {
                alarmManager?.set(
                    AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + 2000L,
                    pendingIntent
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun promoteToForeground() {
        val app = applicationContext as? SecureChatApplication
        val notification = (app?.notificationHelper ?: SecureNotificationHelper(this))
            .buildBackgroundServiceNotification()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        } else {
            0
        }

        try {
            ServiceCompat.startForeground(
                this,
                SecureNotificationHelper.NOTIFICATION_ID_BG_SERVICE,
                notification,
                fgsType
            )
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            ) {
                Log.w(TAG, "Foreground promotion blocked by OS: ${e.message}")
            } else {
                Log.w(TAG, "Failed to promote SecureBackgroundService: ${e.message}")
            }
            BackgroundWatchdogJobService.schedulePeriodic(applicationContext)
            BackgroundWatchdogJobService.scheduleImmediateRetry(applicationContext)
            stopSelf()
        }
    }

    companion object {
        private const val TAG = "SecureBgService"

        fun start(context: Context) {
            val appCtx = context.applicationContext
            if (runCatching { Firebase.auth.currentUser }.getOrNull() == null) return
            BackgroundWatchdogJobService.schedulePeriodic(appCtx)
            // Foreground service notification is disabled so that "WhatChat is Protected"
            // persistent notification never appears or sticks on user devices.
            // Push messaging is handled reliably via high-priority FCM (WhatChatMessagingService).
            try {
                (appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager)
                    ?.cancel(SecureNotificationHelper.NOTIFICATION_ID_BG_SERVICE)
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            BackgroundWatchdogJobService.cancelAll(context.applicationContext)
            try {
                (context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager)
                    ?.cancel(SecureNotificationHelper.NOTIFICATION_ID_BG_SERVICE)
                context.applicationContext.stopService(
                    Intent(context.applicationContext, SecureBackgroundService::class.java)
                )
            } catch (_: Exception) {
            }
        }
    }
}
