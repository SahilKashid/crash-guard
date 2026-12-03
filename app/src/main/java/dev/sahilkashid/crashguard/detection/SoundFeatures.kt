package dev.sahilkashid.crashguard.detection

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Features of one short audio frame. Only these numbers leave the audio thread;
 * the samples themselves are never stored.
 */
data class SoundFrame(
    val tNs: Long,
    val peakDbfs: Double,
    val rmsDbfs: Double,
    /** Share of spectral energy below 300 Hz: thumps, airbag boom. */
    val lowRatio: Double,
    /** Share of spectral energy above 3 kHz: breaking glass, scraping metal. */
    val highRatio: Double,
)

object SoundAnalyzer {
    const val FRAME = 512

    fun dbfs(amplitude: Double): Double = if (amplitude <= 0.0) -120.0 else 20 * log10(amplitude / 32768.0)

    fun analyze(tNs: Long, samples: ShortArray, count: Int, sampleRate: Int): SoundFrame {
        val n = FRAME
        val re = DoubleArray(n)
        val im = DoubleArray(n)
        var peak = 0
        var sumSq = 0.0
        val used = minOf(count, n)
        for (i in 0 until used) {
            val s = samples[i].toInt()
            peak = max(peak, abs(s))
            sumSq += s.toDouble() * s
            val hann = 0.5 - 0.5 * cos(2 * PI * i / (n - 1))
            re[i] = s * hann
        }
        fft(re, im)
        var low = 0.0
        var high = 0.0
        var total = 0.0
        val binHz = sampleRate.toDouble() / n
        for (k in 1 until n / 2) {
            val e = re[k] * re[k] + im[k] * im[k]
            val hz = k * binHz
            total += e
            if (hz < 300) low += e
            if (hz > 3_000) high += e
        }
        val rms = if (used == 0) 0.0 else sqrt(sumSq / used)
        return SoundFrame(
            tNs = tNs,
            peakDbfs = dbfs(peak.toDouble()),
            rmsDbfs = dbfs(rms),
            lowRatio = if (total > 0) low / total else 0.0,
            highRatio = if (total > 0) high / total else 0.0,
        )
    }

    /**
     * 0..1 crash-likeness for the loudest frame: a sharp rise above the background,
     * plus broadband energy with either a strong low thump or a strong high crackle.
     */
    fun crashShape(loudest: SoundFrame, backgroundRmsDbfs: Double): Double {
        val onset = Ramp(10.0, 30.0).of(loudest.rmsDbfs - backgroundRmsDbfs)
        val glass = Ramp(0.2, 0.5).of(loudest.highRatio)
        val thump = Ramp(0.3, 0.6).of(loudest.lowRatio)
        return (0.5 * onset + 0.25 * glass + 0.25 * thump).coerceIn(0.0, 1.0)
    }

    /** In-place iterative radix-2 FFT. */
    fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang)
            val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0
                var ci = 0.0
                for (k in 0 until len / 2) {
                    val ar = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val ai = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k + len / 2] = re[i + k] - ar
                    im[i + k + len / 2] = im[i + k] - ai
                    re[i + k] += ar
                    im[i + k] += ai
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
