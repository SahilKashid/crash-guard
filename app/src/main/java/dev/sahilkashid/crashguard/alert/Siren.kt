package dev.sahilkashid.crashguard.alert

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** Loud looping alarm on the alarm stream at full volume, plus strong vibration. */
object Siren {
    private val lock = Any()
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var savedAlarmVolume: Int? = null

    fun start(context: Context) = synchronized(lock) {
        if (player != null) return
        val app = context.applicationContext
        raiseVolume(app)
        player = startPlayer(app)
        vibrate(app)
    }

    fun stop(context: Context) = synchronized(lock) {
        player?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        player = null
        vibrator?.cancel()
        vibrator = null
        restoreVolume(context.applicationContext)
    }

    private fun raiseVolume(context: Context) {
        val am = context.getSystemService(AudioManager::class.java) ?: return
        try {
            savedAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (_: Exception) {
            savedAlarmVolume = null
        }
    }

    private fun restoreVolume(context: Context) {
        val saved = savedAlarmVolume ?: return
        savedAlarmVolume = null
        try {
            context.getSystemService(AudioManager::class.java)?.setStreamVolume(AudioManager.STREAM_ALARM, saved, 0)
        } catch (_: Exception) {}
    }

    private fun startPlayer(context: Context): MediaPlayer? {
        val uris = LinkedHashSet<Uri>()
        for (type in intArrayOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION)) {
            RingtoneManager.getActualDefaultRingtoneUri(context, type)?.let(uris::add)
            RingtoneManager.getDefaultUri(type)?.let(uris::add)
        }
        for (uri in uris) {
            val mp = MediaPlayer()
            try {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                mp.setDataSource(context, uri)
                mp.isLooping = true
                mp.prepare()
                mp.start()
                return mp
            } catch (_: Exception) {
                mp.release()
            }
        }
        return null
    }

    private fun vibrate(context: Context) {
        val v = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        vibrator = v
        if (!v.hasVibrator()) return
        val timings = longArrayOf(0, 600, 200, 600, 200, 1200, 400)
        val amps = intArrayOf(0, 255, 0, 255, 0, 255, 0)
        val effect = if (v.hasAmplitudeControl()) {
            VibrationEffect.createWaveform(timings, amps, 0)
        } else {
            VibrationEffect.createWaveform(timings, 0)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
    }
}
