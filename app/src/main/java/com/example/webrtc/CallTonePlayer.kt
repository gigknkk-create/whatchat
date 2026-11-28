package com.example.webrtc

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Manages call audio cues cleanly:
 * - Incoming normal calls: looping device ringtone + looping vibration (respects ringer mode).
 * - Outgoing normal calls: repeating ringback tone until answered or terminated.
 * - Instant Voice drop-in: brief non-blocking chime before immediate two-way WebRTC audio.
 */
class CallTonePlayer(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    private var mediaPlayer: MediaPlayer? = null
    private var ringbackJob: Job? = null
    private var fallbackRingtoneJob: Job? = null
    private var activeToneGenerator: ToneGenerator? = null

    private var isIncomingActive = false
    private var isOutgoingActive = false

    fun startIncomingRingtone() {
        synchronized(lock) {
            if (isIncomingActive) return
            stopAllInternal()
            isIncomingActive = true

            val ringerMode = try {
                audioManager.ringerMode
            } catch (_: Exception) {
                AudioManager.RINGER_MODE_NORMAL
            }
            if (ringerMode == AudioManager.RINGER_MODE_SILENT) return

            startVibration()
            if (ringerMode == AudioManager.RINGER_MODE_NORMAL) {
                startIncomingAudio()
            }
        }
    }

    fun startOutgoingRingback() {
        synchronized(lock) {
            if (isOutgoingActive) return
            stopAllInternal()
            isOutgoingActive = true

            ringbackJob = scope.launch {
                val generator = try {
                    ToneGenerator(AudioManager.STREAM_VOICE_CALL, 72)
                } catch (e: Exception) {
                    Log.w(TAG, "Unable to create ringback ToneGenerator: ${e.message}")
                    null
                } ?: return@launch

                synchronized(lock) {
                    activeToneGenerator = generator
                }

                try {
                    while (isActive) {
                        generator.startTone(ToneGenerator.TONE_SUP_RINGTONE, 1200)
                        delay(3200L)
                    }
                } catch (_: Exception) {
                } finally {
                    try {
                        generator.stopTone()
                    } catch (_: Exception) {
                    }
                    try {
                        generator.release()
                    } catch (_: Exception) {
                    }
                    synchronized(lock) {
                        if (activeToneGenerator === generator) {
                            activeToneGenerator = null
                        }
                    }
                }
            }
        }
    }

    fun playInstantDropInChime() {
        stopAll()
        scope.launch {
            val generator = try {
                ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85)
            } catch (_: Exception) {
                null
            } ?: return@launch

            try {
                generator.startTone(ToneGenerator.TONE_PROP_BEEP2, 220)
                delay(280L)
                generator.stopTone()
            } catch (_: Exception) {
            } finally {
                try {
                    generator.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun stopAll() {
        synchronized(lock) {
            stopAllInternal()
        }
    }

    fun release() {
        stopAll()
        scope.cancel()
    }

    private fun startIncomingAudio() {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        if (uri != null) {
            try {
                val player = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    setDataSource(appContext, uri)
                    isLooping = true
                    prepare()
                    start()
                }
                mediaPlayer = player
                return
            } catch (e: Exception) {
                Log.w(TAG, "MediaPlayer ringtone failed, falling back to ToneGenerator: ${e.message}")
            }
        }

        fallbackRingtoneJob = scope.launch {
            val generator = try {
                ToneGenerator(AudioManager.STREAM_RING, 80)
            } catch (_: Exception) {
                null
            } ?: return@launch

            synchronized(lock) {
                activeToneGenerator = generator
            }
            try {
                while (isActive) {
                    generator.startTone(ToneGenerator.TONE_SUP_RINGTONE, 1000)
                    delay(2200L)
                }
            } catch (_: Exception) {
            } finally {
                try {
                    generator.stopTone()
                } catch (_: Exception) {
                }
                try {
                    generator.release()
                } catch (_: Exception) {
                }
                synchronized(lock) {
                    if (activeToneGenerator === generator) {
                        activeToneGenerator = null
                    }
                }
            }
        }
    }

    private fun startVibration() {
        try {
            val pattern = longArrayOf(0L, 700L, 700L)
            val vibrator = obtainVibrator() ?: return
            if (!vibrator.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(pattern, 0)
            }
        } catch (e: Exception) {
            Log.w(TAG, "startVibration warning: ${e.message}")
        }
    }

    private fun stopVibration() {
        try {
            obtainVibrator()?.cancel()
        } catch (_: Exception) {
        }
    }

    private fun obtainVibrator(): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            manager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private fun stopAllInternal() {
        isIncomingActive = false
        isOutgoingActive = false

        ringbackJob?.cancel()
        ringbackJob = null
        fallbackRingtoneJob?.cancel()
        fallbackRingtoneJob = null

        try {
            activeToneGenerator?.stopTone()
            activeToneGenerator?.release()
        } catch (_: Exception) {
        }
        activeToneGenerator = null

        try {
            mediaPlayer?.let { player ->
                if (player.isPlaying) {
                    player.stop()
                }
                player.release()
            }
        } catch (_: Exception) {
        }
        mediaPlayer = null

        stopVibration()
    }

    companion object {
        private const val TAG = "CallTonePlayer"
    }
}
