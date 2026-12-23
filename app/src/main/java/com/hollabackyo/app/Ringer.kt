package com.hollabackyo.app

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Rings this phone at full volume through silent and vibrate:
 * plays the alarm sound on the alarm audio stream (which silent mode doesn't mute),
 * turns the alarm volume all the way up, briefly lifts Do Not Disturb if allowed,
 * vibrates, and strobes the flashlight. Everything is put back when it stops.
 */
object Ringer {
    const val DURATION_MS = 90_000L

    private val main = Handler(Looper.getMainLooper())
    private val _ringing = MutableStateFlow(false)
    val ringing: StateFlow<Boolean> = _ringing

    @Volatile var lastFrom: String = ""
        private set
    @Volatile var lastVia: String = ""
        private set
    @Volatile var lastMessage: String = ""
        private set

    private var player: MediaPlayer? = null
    private var tone: ToneGenerator? = null
    private var savedAlarmVolume = -1
    private var savedFilter = -1
    private var wakeLock: PowerManager.WakeLock? = null
    private var torchId: String? = null
    private var torchOn = false
    private val stopTask = Runnable { stopNow(appCtx) }
    private val torchTask = object : Runnable {
        override fun run() {
            setTorch(!torchOn)
            main.postDelayed(this, 350)
        }
    }
    private lateinit var appCtx: Context

    fun start(ctx: Context, from: String, via: String, durationMs: Long = DURATION_MS, message: String = "") {
        val app = ctx.applicationContext
        main.post { startNow(app, from, via, durationMs, message) }
    }

    fun stop(ctx: Context) {
        val app = ctx.applicationContext
        main.post { stopNow(app) }
    }

    private fun startNow(ctx: Context, from: String, via: String, durationMs: Long, message: String) {
        appCtx = ctx
        lastFrom = from
        lastVia = via
        lastMessage = message
        main.removeCallbacks(stopTask)
        main.postDelayed(stopTask, durationMs)
        val alreadyRinging = _ringing.value
        _ringing.value = true
        Notifications.ensureChannels(ctx)
        Notifications.showRinging(ctx, from, via)
        if (alreadyRinging) return // just extend it

        // Woken by a push with no Bluetooth service running: keep the app alive while ringing.
        if (!HollaService.running) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, RingService::class.java))
            } catch (e: Exception) {
            }
        }

        val am = ctx.getSystemService(AudioManager::class.java)
        val nm = ctx.getSystemService(NotificationManager::class.java)

        // Lift Do Not Disturb for the ring, if the owner allowed it.
        try {
            if (nm != null && nm.isNotificationPolicyAccessGranted &&
                nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
            ) {
                savedFilter = nm.currentInterruptionFilter
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            }
        } catch (e: Exception) {
            savedFilter = -1
        }

        // Alarm stream to max. Silent/vibrate mode only mutes the ringer and notification streams.
        try {
            if (am != null) {
                savedAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
                am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            }
        } catch (e: Exception) {
            savedAlarmVolume = -1
        }

        player = try {
            val uri = RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                setDataSource(ctx, uri)
                isLooping = true
                prepare()
                start()
            }
        } catch (e: Exception) {
            null
        }
        if (player == null) {
            // No alarm sound available: fall back to a loud built-in tone.
            tone = try {
                ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME).also {
                    it.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, durationMs.toInt())
                }
            } catch (e: Exception) {
                null
            }
        }

        vibrate(ctx)
        startTorch(ctx)

        try {
            val pm = ctx.getSystemService(PowerManager::class.java)
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "holla:ring")?.apply {
                setReferenceCounted(false)
                acquire(durationMs + 5_000)
            }
        } catch (e: Exception) {
        }

        // Try to show the big Stop screen directly (works when the app is allowed to; the
        // notification's full-screen intent covers the lock screen otherwise).
        try {
            ctx.startActivity(Intent(ctx, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
        }
    }

    private fun stopNow(ctx: Context) {
        main.removeCallbacks(stopTask)
        if (!_ringing.value) {
            Notifications.cancelRinging(ctx)
            return
        }
        try { player?.stop() } catch (e: Exception) {}
        try { player?.release() } catch (e: Exception) {}
        player = null
        try { tone?.stopTone(); tone?.release() } catch (e: Exception) {}
        tone = null

        try { vibrator(ctx)?.cancel() } catch (e: Exception) {}
        stopTorch()

        val am = ctx.getSystemService(AudioManager::class.java)
        try {
            if (savedAlarmVolume >= 0) am?.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarmVolume, 0)
        } catch (e: Exception) {}
        savedAlarmVolume = -1

        val nm = ctx.getSystemService(NotificationManager::class.java)
        try {
            if (savedFilter > 0 && nm != null && nm.isNotificationPolicyAccessGranted) nm.setInterruptionFilter(savedFilter)
        } catch (e: Exception) {}
        savedFilter = -1

        try { wakeLock?.release() } catch (e: Exception) {}
        wakeLock = null

        try { ctx.stopService(Intent(ctx, RingService::class.java)) } catch (e: Exception) {}
        Notifications.cancelRinging(ctx)
        _ringing.value = false
    }

    @Suppress("DEPRECATION")
    private fun vibrator(ctx: Context): Vibrator? = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    @Suppress("DEPRECATION")
    private fun vibrate(ctx: Context) {
        try {
            val v = vibrator(ctx) ?: return
            if (!v.hasVibrator()) return
            val effect = VibrationEffect.createWaveform(longArrayOf(0, 900, 500), 0)
            v.vibrate(
                effect,
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build(),
            )
        } catch (e: Exception) {
        }
    }

    private fun startTorch(ctx: Context) {
        try {
            val cm = ctx.getSystemService(CameraManager::class.java) ?: return
            torchId = cm.cameraIdList.firstOrNull { id ->
                val c = cm.getCameraCharacteristics(id)
                c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }
            if (torchId != null) main.post(torchTask)
        } catch (e: Exception) {
            torchId = null
        }
    }

    private fun stopTorch() {
        main.removeCallbacks(torchTask)
        if (torchOn) setTorch(false)
        torchId = null
    }

    private fun setTorch(on: Boolean) {
        val id = torchId ?: return
        try {
            appCtx.getSystemService(CameraManager::class.java)?.setTorchMode(id, on)
            torchOn = on
        } catch (e: Exception) {
            // Camera in use, or no permission on this device: skip the flashing.
            main.removeCallbacks(torchTask)
            torchId = null
        }
    }
}
