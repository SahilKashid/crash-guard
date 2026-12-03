package dev.sahilkashid.crashguard.driving

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import dev.sahilkashid.crashguard.detection.SoundAnalyzer
import dev.sahilkashid.crashguard.detection.SoundFrame
import kotlin.math.max

/**
 * Reads the mic in 32 ms frames and reports only [SoundFrame] features
 * (loudness and band-energy shares). No audio is stored or sent anywhere.
 */
class SoundMonitor(private val onFrame: (SoundFrame) -> Unit) {
    @Volatile private var running = false

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running) return true
        val rate = 16_000
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val record = try {
            AudioRecord(MediaRecorder.AudioSource.MIC,
                rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, SoundAnalyzer.FRAME * 8))
        } catch (_: Exception) {
            null
        } ?: return false
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }
        running = true
        Thread({
            val buf = ShortArray(SoundAnalyzer.FRAME)
            try {
                record.startRecording()
                while (running) {
                    val n = record.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    onFrame(SoundAnalyzer.analyze(SystemClock.elapsedRealtimeNanos(), buf, n, rate))
                }
            } catch (_: Exception) {
            } finally {
                try { record.stop() } catch (_: Exception) {}
                record.release()
            }
        }, "CrashGuard-sound").apply { isDaemon = true; start() }
        return true
    }

    fun stop() { running = false }
}
