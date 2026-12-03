package dev.sahilkashid.crashguard.driving

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max

/** Reports the peak mic level (dBFS) of each ~100 ms block. Nothing is recorded or stored. */
class SoundMonitor(private val onPeak: (atMs: Long, dbfs: Double) -> Unit) {
    @Volatile private var running = false
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running) return true
        val rate = 16_000
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val record = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, rate / 5 * 2))
        } catch (_: Exception) {
            return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }
        running = true
        thread = Thread({
            val buf = ShortArray(rate / 10)
            try {
                record.startRecording()
                while (running) {
                    val n = record.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    var peak = 0
                    for (i in 0 until n) peak = max(peak, abs(buf[i].toInt()))
                    onPeak(SystemClock.elapsedRealtime(), toDbfs(peak))
                }
            } catch (_: Exception) {
            } finally {
                try { record.stop() } catch (_: Exception) {}
                record.release()
            }
        }, "CrashGuard-sound").apply { isDaemon = true; start() }
        return true
    }

    fun stop() {
        running = false
        thread = null
    }

    companion object {
        fun toDbfs(peak: Int): Double = if (peak <= 0) -120.0 else 20 * log10(peak / 32768.0)
    }
}
