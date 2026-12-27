package com.hurghadanav.app.util

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.hurghadanav.app.R
import java.io.File

class AlertAudioManager(private val context: Context) {

    enum class AlertKind(val fileKey: String) {
        BUMP("bump"),
        RIGHT("right"),
        LEFT("left"),
        ARRIVED("arrived"),
        LOGGED("logged")
    }

    private val voiceDir = File(context.filesDir, "voices").apply { mkdirs() }
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val navAudioAttrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    private val speechAudioAttrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(speechAudioAttrs)
        .build()

    private val soundPool: SoundPool = SoundPool.Builder()
        .setMaxStreams(3)
        .setAudioAttributes(navAudioAttrs)
        .build()
    private val toneIds = HashMap<AlertKind, Int>()
    private var activePlayer: MediaPlayer? = null

    init {
        toneIds[AlertKind.BUMP] = soundPool.load(context, R.raw.tone_bump, 1)
        toneIds[AlertKind.RIGHT] = soundPool.load(context, R.raw.tone_right, 1)
        toneIds[AlertKind.LEFT] = soundPool.load(context, R.raw.tone_left, 1)
        toneIds[AlertKind.ARRIVED] = soundPool.load(context, R.raw.tone_arrived, 1)
        toneIds[AlertKind.LOGGED] = soundPool.load(context, R.raw.tone_logged, 1)
    }

    fun voiceFileFor(kind: AlertKind): File = File(voiceDir, "${kind.fileKey}.m4a")

    fun hasCustomVoice(kind: AlertKind): Boolean {
        val f = voiceFileFor(kind)
        return f.exists() && f.length() > 500L
    }

    fun deleteAllCustomVoices() {
        AlertKind.values().forEach { voiceFileFor(it).delete() }
    }

    fun play(kind: AlertKind, vibrate: Boolean = true, soundEnabled: Boolean = true) {
        if (vibrate) {
            when (kind) {
                AlertKind.BUMP -> vibrateMs(longArrayOf(0, 140, 80, 180))
                AlertKind.ARRIVED -> vibrateMs(longArrayOf(0, 100, 60, 100))
                AlertKind.LOGGED -> vibrateMs(longArrayOf(0, 65))
                else -> vibrateMs(longArrayOf(0, 90))
            }
        }
        if (!soundEnabled) return

        val customFile = voiceFileFor(kind)
        if (customFile.exists() && customFile.length() > 500L) {
            try {
                releaseActivePlayer()
                requestDuckFocus()
                val mp = MediaPlayer()
                activePlayer = mp
                mp.setAudioAttributes(speechAudioAttrs)
                mp.setDataSource(customFile.absolutePath)
                mp.setOnPreparedListener { player ->
                    if (activePlayer === player) {
                        try {
                            player.start()
                        } catch (_: Exception) {
                            cleanupPlayer(player)
                            playBuiltInTone(kind)
                        }
                    } else {
                        try { player.release() } catch (_: Exception) {}
                    }
                }
                mp.setOnCompletionListener { player ->
                    cleanupPlayer(player)
                }
                mp.setOnErrorListener { player, _, _ ->
                    cleanupPlayer(player)
                    playBuiltInTone(kind)
                    true
                }
                mp.prepareAsync()
                return
            } catch (_: Exception) {
                releaseActivePlayer()
            }
        }

        playBuiltInTone(kind)
    }

    private fun playBuiltInTone(kind: AlertKind) {
        requestDuckFocus()
        toneIds[kind]?.let { sid ->
            soundPool.play(sid, 1.0f, 1.0f, 1, 0, 1.0f)
        }
        // Release duck focus shortly after tone completes
        try {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (activePlayer == null) abandonDuckFocus()
            }, 900L)
        } catch (_: Exception) {}
    }

    private fun requestDuckFocus() {
        try { audioManager.requestAudioFocus(focusRequest) } catch (_: Exception) {}
    }

    private fun abandonDuckFocus() {
        try { audioManager.abandonAudioFocusRequest(focusRequest) } catch (_: Exception) {}
    }

    private fun cleanupPlayer(player: MediaPlayer) {
        if (activePlayer === player) {
            activePlayer = null
        }
        try { player.release() } catch (_: Exception) {}
        abandonDuckFocus()
    }

    private fun releaseActivePlayer() {
        val old = activePlayer
        activePlayer = null
        if (old != null) {
            try { old.release() } catch (_: Exception) {}
        }
    }

    private fun vibrateMs(pattern: LongArray) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } catch (_: Exception) { }
    }

    fun release() {
        releaseActivePlayer()
        abandonDuckFocus()
        soundPool.release()
    }
}
