package com.example.media

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import com.example.data.PreparedMedia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

/**
 * Native Voice Note recorder and player for WhatChat.
 *
 * Recording:
 *   - Encodes via MediaRecorder to high-efficiency AAC in MPEG-4 (.m4a) container
 *   - Produces raw bytes for end-to-end AES-256-GCM encryption
 *
 * Storage & Playback:
 *   - Zero Cloud Load: Audio files are decrypted and stored in the device's internal
 *     private storage (context.filesDir/voice_notes), keeping chats local-first.
 *   - Plays audio via MediaPlayer with progress callbacks.
 */
object VoiceNoteManager {
    private const val TAG = "VoiceNoteManager"

    private var recorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var recordingStartTime: Long = 0L

    private var mediaPlayer: MediaPlayer? = null
    private var currentlyPlayingId: String? = null
    private var progressJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.Main)

    @Synchronized
    fun startRecording(context: Context): Result<Unit> {
        return try {
            stopRecording()
            cancelRecording()

            val tempFile = File(context.cacheDir, "vn_record_${System.currentTimeMillis()}.m4a")
            if (tempFile.exists()) tempFile.delete()

            val newRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            newRecorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(64_000)
                setAudioSamplingRate(44_100)
                setOutputFile(tempFile.absolutePath)
                prepare()
                start()
            }

            recorder = newRecorder
            recordingFile = tempFile
            recordingStartTime = System.currentTimeMillis()
            Log.d(TAG, "Recording started -> ${tempFile.absolutePath}")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording: ${e.message}", e)
            cancelRecording()
            Result.failure(e)
        }
    }

    @Synchronized
    fun stopRecording(): Result<PreparedMedia> {
        val rec = recorder ?: return Result.failure(IllegalStateException("Not recording"))
        val file = recordingFile ?: return Result.failure(IllegalStateException("No recording file"))
        val durationMs = (System.currentTimeMillis() - recordingStartTime).coerceAtLeast(0L)

        return try {
            try {
                rec.stop()
            } catch (stopEx: Exception) {
                Log.w(TAG, "MediaRecorder stop failed (possibly too short): ${stopEx.message}")
            }
            rec.release()
            recorder = null

            val bytes = if (file.exists() && file.length() > 0) file.readBytes() else ByteArray(0)
            file.delete()
            recordingFile = null

            if (bytes.isEmpty() || durationMs < 500L) {
                Result.failure(IllegalArgumentException("Recording was too short"))
            } else {
                val durationSec = (durationMs / 1000L).coerceAtLeast(1L)
                val fileName = "voice_${System.currentTimeMillis()}_${durationSec}s.m4a"
                Log.d(TAG, "Recording finished: ${bytes.size} bytes, ~${durationSec}s")
                Result.success(
                    PreparedMedia(
                        bytes = bytes,
                        fileName = fileName,
                        mimeType = "audio/mp4"
                    )
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stop recording: ${e.message}", e)
            cancelRecording()
            Result.failure(e)
        }
    }

    @Synchronized
    fun cancelRecording() {
        try {
            recorder?.apply {
                runCatching { stop() }
                release()
            }
        } catch (_: Exception) {}
        recorder = null
        recordingFile?.delete()
        recordingFile = null
        recordingStartTime = 0L
    }

    fun isRecording(): Boolean = recorder != null

    // -------------------------------------------------------------------------
    // Local Device-Only Playback
    // -------------------------------------------------------------------------

    fun getLocalVoiceFile(context: Context, audioId: String): File {
        val dir = File(context.filesDir, "voice_notes").apply { if (!exists()) mkdirs() }
        return File(dir, "vn_${audioId.replace("/", "_")}.m4a")
    }

    @Synchronized
    fun playVoiceNote(
        context: Context,
        audioId: String,
        audioBytes: ByteArray?,
        onProgress: (Float, Int, Int) -> Unit, // progress 0..1, currentSec, totalSec
        onCompletion: () -> Unit
    ) {
        if (currentlyPlayingId == audioId && mediaPlayer?.isPlaying == true) {
            pauseVoiceNote()
            return
        }

        stopPlayback()

        val localFile = getLocalVoiceFile(context, audioId)
        if (!localFile.exists() || localFile.length() == 0L) {
            if (audioBytes == null || audioBytes.isEmpty()) {
                Log.w(TAG, "Cannot play audio $audioId: no local file and no audio bytes")
                onCompletion()
                return
            }
            try {
                FileOutputStream(localFile).use { it.write(audioBytes) }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to cache voice note locally: ${e.message}")
                onCompletion()
                return
            }
        }

        try {
            val player = MediaPlayer().apply {
                setDataSource(localFile.absolutePath)
                prepare()
                setOnCompletionListener {
                    stopPlayback()
                    onCompletion()
                }
                start()
            }
            mediaPlayer = player
            currentlyPlayingId = audioId

            progressJob?.cancel()
            progressJob = scope.launch {
                val totalMs = player.duration.coerceAtLeast(1)
                val totalSec = totalMs / 1000
                while (isActive && player.isPlaying) {
                    val currentMs = player.currentPosition
                    val currentSec = currentMs / 1000
                    val progress = (currentMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
                    onProgress(progress, currentSec, totalSec)
                    delay(80L)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "MediaPlayer failed for $audioId: ${e.message}", e)
            stopPlayback()
            onCompletion()
        }
    }

    @Synchronized
    fun pauseVoiceNote() {
        try {
            if (mediaPlayer?.isPlaying == true) {
                mediaPlayer?.pause()
            }
        } catch (_: Exception) {}
        progressJob?.cancel()
        progressJob = null
    }

    @Synchronized
    fun stopPlayback() {
        progressJob?.cancel()
        progressJob = null
        try {
            mediaPlayer?.apply {
                if (isPlaying) stop()
                release()
            }
        } catch (_: Exception) {}
        mediaPlayer = null
        currentlyPlayingId = null
    }

    fun isPlayingAudio(audioId: String): Boolean =
        currentlyPlayingId == audioId && mediaPlayer?.isPlaying == true
}
