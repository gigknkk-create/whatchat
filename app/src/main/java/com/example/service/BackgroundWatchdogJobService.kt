package com.example.service

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log
import com.example.SecureChatApplication
import com.google.firebase.Firebase
import com.google.firebase.auth.auth

/**
 * Persisted JobScheduler watchdog that restores [SecureBackgroundService] and refreshes
 * Firestore listeners after device reboots, network transitions, or OS FGS restrictions.
 */
class BackgroundWatchdogJobService : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        val currentUser = runCatching { Firebase.auth.currentUser }.getOrNull()
        if (currentUser == null) {
            cancelAll(applicationContext)
            return false
        }

        val app = applicationContext as? SecureChatApplication
        if (app != null && !app.sessionCoordinator.isBackgroundServiceRunning.value) {
            SecureBackgroundService.start(applicationContext)
        } else if (app == null) {
            SecureBackgroundService.start(applicationContext)
        }
        app?.sessionCoordinator?.ensureListeningForCurrentUser(forceRefreshNetwork = true)
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false

    companion object {
        private const val TAG = "BgWatchdogJob"
        private const val JOB_ID_PERIODIC = 7001
        private const val JOB_ID_IMMEDIATE_RETRY = 7002
        private const val PERIODIC_INTERVAL_MS = 15 * 60 * 1000L

        fun schedulePeriodic(context: Context) {
            val appCtx = context.applicationContext
            val scheduler = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (scheduler.getPendingJob(JOB_ID_PERIODIC) != null) return

            val component = ComponentName(appCtx, BackgroundWatchdogJobService::class.java)
            val builder = JobInfo.Builder(JOB_ID_PERIODIC, component)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .setPeriodic(PERIODIC_INTERVAL_MS)

            runCatching { scheduler.schedule(builder.build()) }
                .onFailure { Log.w(TAG, "Failed to schedule periodic watchdog: ${it.message}") }
        }

        fun scheduleImmediateRetry(context: Context, delayMs: Long = 5_000L) {
            val appCtx = context.applicationContext
            val scheduler = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            val component = ComponentName(appCtx, BackgroundWatchdogJobService::class.java)
            val builder = JobInfo.Builder(JOB_ID_IMMEDIATE_RETRY, component)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(delayMs)
                .setOverrideDeadline(delayMs + 15_000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                builder.setEstimatedNetworkBytes(JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), JobInfo.NETWORK_BYTES_UNKNOWN.toLong())
            }
            runCatching { scheduler.schedule(builder.build()) }
                .onFailure { Log.w(TAG, "Failed to schedule retry watchdog: ${it.message}") }
        }

        fun cancelAll(context: Context) {
            val scheduler = context.applicationContext
                .getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            runCatching {
                scheduler.cancel(JOB_ID_PERIODIC)
                scheduler.cancel(JOB_ID_IMMEDIATE_RETRY)
            }
        }
    }
}
