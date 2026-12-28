package com.hurghadanav.app.util

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.SoundPool
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.hurghadanav.app.R
import com.hurghadanav.app.service.WorkModeService
import java.io.File

class AlertAudioManager(private val context: Context) {

    enum class VoicePack(val prefValue: String, val labelAr: String) {
        AR_CLONED("ar_cloned", "صوتي (عربي)"),
        EN_CLONED("en_cloned", "My Voice (English)"),
        TONES("tones", "نغمات فقط");

        companion object {
            fun fromPref(raw: String?): VoicePack = when (raw) {
                "en_cloned" -> EN_CLONED
                "tones" -> TONES
                else -> AR_CLONED
            }
        }
    }

    enum class AlertKind(val fileKey: String, val fallbackToneKey: String) {
        BUMP("bump", "bump"),
        POTHOLE("pothole", "bump"),
        RIGHT("right", "right"),
        SLIGHT_RIGHT("slight_right", "right"),
        LEFT("left", "left"),
        SLIGHT_LEFT("slight_left", "left"),
        UTURN("uturn", "left"),
        ROUNDABOUT_RIGHT("rb_right", "right"),
        ROUNDABOUT_LEFT("rb_left", "left"),
        ROUNDABOUT_STRAIGHT("rb_straight", "right"),
        ROUNDABOUT_UTURN("rb_uturn", "left"),
        STRAIGHT("straight", "right"),
        ARRIVED("arrived", "arrived"),
        LOGGED("logged", "logged"),
        POTHOLE_LOGGED("pothole_logged", "logged"),
        REROUTE("reroute", "left"),
        SHORTCUT_START("shortcut_start", "logged"),
        SHORTCUT_SAVED("shortcut_saved", "arrived"),
        AVOIDED("avoided", "logged"),
        WORK_START("work_start", "arrived"),
        WORK_STOP("work_stop", "logged")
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
    private val toneIds = HashMap<String, Int>()
    private var activePlayer: MediaPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        toneIds["bump"] = soundPool.load(context, R.raw.tone_bump, 1)
        toneIds["right"] = soundPool.load(context, R.raw.tone_right, 1)
        toneIds["left"] = soundPool.load(context, R.raw.tone_left, 1)
        toneIds["arrived"] = soundPool.load(context, R.raw.tone_arrived, 1)
        toneIds["logged"] = soundPool.load(context, R.raw.tone_logged, 1)
    }

    fun getVoicePack(): VoicePack {
        val prefs = context.getSharedPreferences(WorkModeService.PREFS_NAME, Context.MODE_PRIVATE)
        return VoicePack.fromPref(prefs.getString(WorkModeService.KEY_VOICE_PACK, VoicePack.AR_CLONED.prefValue))
    }

    fun setVoicePack(pack: VoicePack) {
        context.getSharedPreferences(WorkModeService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(WorkModeService.KEY_VOICE_PACK, pack.prefValue).apply()
    }

    fun voiceFileFor(kind: AlertKind): File = File(voiceDir, "${kind.fileKey}.m4a")

    fun hasCustomVoice(kind: AlertKind): Boolean {
        val f = voiceFileFor(kind)
        return f.exists() && f.length() > 500L
    }

    fun deleteAllCustomVoices() {
        AlertKind.values().forEach { voiceFileFor(it).delete() }
    }

    private fun bundledResIdFor(kind: AlertKind, pack: VoicePack): Int {
        val prefix = when (pack) {
            VoicePack.AR_CLONED -> "v_ar_"
            VoicePack.EN_CLONED -> "v_en_"
            VoicePack.TONES -> return 0
        }
        return context.resources.getIdentifier(prefix + kind.fileKey, "raw", context.packageName)
    }

    fun play(kind: AlertKind, vibrate: Boolean = true, soundEnabled: Boolean = true) {
        // Distinct haptic signatures so riders feel turns without looking at the screen:
        // RIGHT = 1 long pulse | LEFT = 2 short pulses | UTURN = 2 long | BUMP = 3 rapid | POTHOLE = heavy triple
        if (vibrate) {
            when (kind) {
                AlertKind.RIGHT, AlertKind.SLIGHT_RIGHT, AlertKind.ROUNDABOUT_RIGHT ->
                    vibrateMs(longArrayOf(0, 260))
                AlertKind.LEFT, AlertKind.SLIGHT_LEFT, AlertKind.ROUNDABOUT_LEFT ->
                    vibrateMs(longArrayOf(0, 85, 85, 85))
                AlertKind.UTURN, AlertKind.ROUNDABOUT_UTURN ->
                    vibrateMs(longArrayOf(0, 200, 100, 200))
                AlertKind.BUMP ->
                    vibrateMs(longArrayOf(0, 80, 55, 80, 55, 80))
                AlertKind.POTHOLE ->
                    vibrateMs(longArrayOf(0, 170, 65, 170, 65, 170))
                AlertKind.ARRIVED, AlertKind.SHORTCUT_SAVED ->
                    vibrateMs(longArrayOf(0, 75, 65, 160))
                AlertKind.LOGGED, AlertKind.POTHOLE_LOGGED, AlertKind.SHORTCUT_START ->
                    vibrateMs(longArrayOf(0, 65))
                else -> vibrateMs(longArrayOf(0, 75))
            }
        }
        if (!soundEnabled) return

        // Priority 1: User's own freshly recorded override (.m4a)
        val customFile = voiceFileFor(kind)
        if (customFile.exists() && customFile.length() > 500L) {
            if (playFileAsync(customFile.absolutePath, kind)) return
        }

        // Priority 2: Bundled cloned user voice pack (Arabic default, or English)
        val pack = getVoicePack()
        val resId = bundledResIdFor(kind, pack)
        if (resId != 0) {
            if (playRawResAsync(resId, kind)) return
        }

        // Priority 3: Built-in crisp tones fallback
        playBuiltInTone(kind)
    }

    fun playPackPreview(kind: AlertKind, pack: VoicePack) {
        val custom = voiceFileFor(kind)
        if (custom.exists() && custom.length() > 500L && playFileAsync(custom.absolutePath, kind)) return
        val resId = bundledResIdFor(kind, pack)
        if (resId != 0 && playRawResAsync(resId, kind)) return
        playBuiltInTone(kind)
    }

    companion object {
        fun labelAr(kind: AlertKind): String = when (kind) {
            AlertKind.BUMP -> "تحذير مطب"
            AlertKind.POTHOLE -> "تحذير حفرة"
            AlertKind.RIGHT -> "لف يمين"
            AlertKind.SLIGHT_RIGHT -> "اميل يمين"
            AlertKind.LEFT -> "لف شمال"
            AlertKind.SLIGHT_LEFT -> "اميل شمال"
            AlertKind.UTURN -> "يوتيرن"
            AlertKind.ROUNDABOUT_RIGHT -> "صينية يمين"
            AlertKind.ROUNDABOUT_LEFT -> "صينية شمال"
            AlertKind.ROUNDABOUT_STRAIGHT -> "عدّي الصينية"
            AlertKind.ROUNDABOUT_UTURN -> "لف الصينية وارجع"
            AlertKind.STRAIGHT -> "كمل طوالي"
            AlertKind.ARRIVED -> "وصلت"
            AlertKind.LOGGED -> "تم تسجيل المطب"
            AlertKind.POTHOLE_LOGGED -> "تم تسجيل الحفرة"
            AlertKind.REROUTE -> "إعادة التوجيه"
            AlertKind.SHORTCUT_START -> "بدأ تسجيل اختصار"
            AlertKind.SHORTCUT_SAVED -> "تم حفظ الاختصار"
            AlertKind.AVOIDED -> "تم تجنب الشارع"
            AlertKind.WORK_START -> "بداية وضع الشغل"
            AlertKind.WORK_STOP -> "إنهاء وضع الشغل"
        }
    }

    private fun playFileAsync(path: String, fallbackKind: AlertKind): Boolean {
        return try {
            releaseActivePlayer()
            requestDuckFocus()
            val mp = MediaPlayer()
            activePlayer = mp
            mp.setAudioAttributes(speechAudioAttrs)
            mp.setDataSource(path)
            wireAndPrepare(mp, fallbackKind)
            true
        } catch (_: Exception) {
            releaseActivePlayer()
            false
        }
    }

    private fun playRawResAsync(resId: Int, fallbackKind: AlertKind): Boolean {
        return try {
            val afd = context.resources.openRawResourceFd(resId) ?: return false
            releaseActivePlayer()
            requestDuckFocus()
            val mp = MediaPlayer()
            activePlayer = mp
            mp.setAudioAttributes(speechAudioAttrs)
            mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            afd.close()
            wireAndPrepare(mp, fallbackKind)
            true
        } catch (_: Exception) {
            releaseActivePlayer()
            false
        }
    }

    private fun wireAndPrepare(mp: MediaPlayer, fallbackKind: AlertKind) {
        mp.setOnPreparedListener { player ->
            if (activePlayer === player) {
                try {
                    player.start()
                } catch (_: Exception) {
                    cleanupPlayer(player)
                    playBuiltInTone(fallbackKind)
                }
            } else {
                try { player.release() } catch (_: Exception) {}
            }
        }
        mp.setOnCompletionListener { player -> cleanupPlayer(player) }
        mp.setOnErrorListener { player, _, _ ->
            cleanupPlayer(player)
            playBuiltInTone(fallbackKind)
            true
        }
        mp.prepareAsync()
    }

    private fun playBuiltInTone(kind: AlertKind) {
        requestDuckFocus()
        toneIds[kind.fallbackToneKey]?.let { sid ->
            soundPool.play(sid, 1.0f, 1.0f, 1, 0, 1.0f)
        }
        mainHandler.postDelayed({
            if (activePlayer == null) abandonDuckFocus()
        }, 900L)
    }

    private fun requestDuckFocus() {
        try { audioManager.requestAudioFocus(focusRequest) } catch (_: Exception) {}
    }

    private fun abandonDuckFocus() {
        try { audioManager.abandonAudioFocusRequest(focusRequest) } catch (_: Exception) {}
    }

    private fun cleanupPlayer(player: MediaPlayer) {
        if (activePlayer === player) activePlayer = null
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
        mainHandler.removeCallbacksAndMessages(null)
        releaseActivePlayer()
        abandonDuckFocus()
        soundPool.release()
    }
}
