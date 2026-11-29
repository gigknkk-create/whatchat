package com.example.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.example.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class AppUpdateInfo(
    val version: String,
    val sizeLabel: String,
    val sha256: String,
    val downloadUrl: String,
    val releaseNotes: String
)

sealed interface UpdateStatus {
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data object UpToDate : UpdateStatus
    data class Available(val info: AppUpdateInfo) : UpdateStatus
    data class Downloading(val info: AppUpdateInfo, val progress: Float) : UpdateStatus
    data class ReadyToInstall(val info: AppUpdateInfo, val apkFile: File, val needsPermission: Boolean) : UpdateStatus
    data class Error(val message: String, val info: AppUpdateInfo? = null) : UpdateStatus
}

/**
 * Lightweight self-updater that checks the hosted apps.json manifest, downloads new APKs
 * with SHA-256 verification, and launches Android's package installer.
 */
object AppUpdateManager {

    private const val TAG = "AppUpdateManager"
    private const val MANIFEST_URL = "https://gigknkk-create.github.io/apps/apps.json"
    private const val APP_SLUG = "whatchat"

    private val _status = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    val status: StateFlow<UpdateStatus> = _status.asStateFlow()

    private var hasCheckedThisSession = false
    private var dismissedVersion: String? = null

    suspend fun checkForUpdates(manual: Boolean = false) {
        if (!manual && hasCheckedThisSession) return
        if (_status.value is UpdateStatus.Downloading) return

        hasCheckedThisSession = true
        if (manual) {
            _status.value = UpdateStatus.Checking
        }

        try {
            val info = withContext(Dispatchers.IO) { fetchLatestReleaseInfo() }
            if (info == null) {
                _status.value = if (manual) UpdateStatus.UpToDate else UpdateStatus.Idle
                return
            }

            if (isNewerVersion(remote = info.version, current = BuildConfig.VERSION_NAME)) {
                if (!manual && dismissedVersion == info.version) {
                    _status.value = UpdateStatus.Idle
                } else {
                    _status.value = UpdateStatus.Available(info)
                }
            } else {
                _status.value = if (manual) UpdateStatus.UpToDate else UpdateStatus.Idle
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Update check failed: ${e.message}")
            _status.value = if (manual) {
                UpdateStatus.Error(e.localizedMessage ?: "Could not check for updates.")
            } else {
                UpdateStatus.Idle
            }
        }
    }

    fun dismissPrompt() {
        val current = _status.value
        if (current is UpdateStatus.Available) {
            dismissedVersion = current.info.version
        }
        if (current !is UpdateStatus.Downloading) {
            _status.value = UpdateStatus.Idle
        }
    }

    fun isInstalledFromGooglePlay(context: Context): Boolean {
        return try {
            val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstallerPackageName(context.packageName)
            }
            installer == "com.android.vending"
        } catch (_: Exception) {
            false
        }
    }

    suspend fun downloadAndInstall(context: Context, info: AppUpdateInfo) {
        if (isInstalledFromGooglePlay(context)) {
            val playIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${context.packageName}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(playIntent)
                _status.value = UpdateStatus.Idle
                return
            } catch (_: Exception) {
                val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${context.packageName}")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(webIntent)
                _status.value = UpdateStatus.Idle
                return
            }
        }

        if (_status.value is UpdateStatus.Downloading) return
        _status.value = UpdateStatus.Downloading(info, 0f)

        try {
            val apkFile = withContext(Dispatchers.IO) {
                downloadVerifiedApk(context.applicationContext, info) { progress ->
                    _status.value = UpdateStatus.Downloading(info, progress)
                }
            }
            launchInstaller(context, info, apkFile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Update download failed", e)
            _status.value = UpdateStatus.Error(
                message = e.localizedMessage ?: "Download failed. Please try again.",
                info = info
            )
        }
    }

    fun launchInstaller(context: Context, info: AppUpdateInfo, apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            _status.value = UpdateStatus.ReadyToInstall(info, apkFile, needsPermission = true)
            val permIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(permIntent)
            return
        }

        _status.value = UpdateStatus.ReadyToInstall(info, apkFile, needsPermission = false)
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
    }

    private fun fetchLatestReleaseInfo(): AppUpdateInfo? {
        val url = "$MANIFEST_URL?t=${System.currentTimeMillis()}"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Cache-Control", "no-cache")
        }
        return try {
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val array = JSONArray(body)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                if (obj.optString("slug") == APP_SLUG) {
                    val version = obj.optString("version").trim()
                    val downloadUrl = obj.optString("downloadUrl").trim()
                    if (version.isBlank() || downloadUrl.isBlank()) return null
                    val notes = obj.optString("releaseNotes").ifBlank {
                        obj.optString("tagline", "Bug fixes and improvements.")
                    }
                    return AppUpdateInfo(
                        version = version,
                        sizeLabel = obj.optString("sizeLabel", ""),
                        sha256 = obj.optString("sha256", "").trim().lowercase(),
                        downloadUrl = downloadUrl,
                        releaseNotes = notes
                    )
                }
            }
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadVerifiedApk(
        context: Context,
        info: AppUpdateInfo,
        onProgress: (Float) -> Unit
    ): File {
        val updatesDir = File(context.cacheDir, "updates").apply {
            if (!exists()) mkdirs()
            // Clean up older cached APKs
            listFiles()?.forEach { file ->
                if (file.name != "WhatChat-v${info.version}.apk") {
                    file.delete()
                }
            }
        }
        val targetFile = File(updatesDir, "WhatChat-v${info.version}.apk")
        val tempFile = File(updatesDir, "WhatChat-v${info.version}.apk.part")

        var currentUrl = info.downloadUrl
        var conn: HttpURLConnection? = null
        try {
            var redirects = 0
            while (redirects < 5) {
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                }
                val code = c.responseCode
                if (code in 300..399) {
                    val location = c.getHeaderField("Location")
                    c.disconnect()
                    if (location.isNullOrBlank()) throw IllegalStateException("Empty redirect location")
                    currentUrl = location
                    redirects++
                } else {
                    conn = c
                    break
                }
            }
            val activeConn = conn ?: throw IllegalStateException("Too many redirects")
            if (activeConn.responseCode !in 200..299) {
                throw IllegalStateException("Download failed (HTTP ${activeConn.responseCode})")
            }

            val totalBytes = activeConn.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastReported = -1f

            activeConn.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        if (totalBytes > 0) {
                            val progress = (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f)
                            if (progress - lastReported >= 0.02f || progress >= 1f) {
                                lastReported = progress
                                onProgress(progress)
                            }
                        }
                    }
                    output.fd.sync()
                }
            }

            if (info.sha256.isNotBlank()) {
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualSha.equals(info.sha256, ignoreCase = true)) {
                    tempFile.delete()
                    throw IllegalStateException("APK integrity check (SHA-256) failed.")
                }
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            return targetFile
        } finally {
            conn?.disconnect()
        }
    }

    internal fun isNewerVersion(remote: String, current: String): Boolean {
        val rParts = remote.removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val cParts = current.removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }
}
