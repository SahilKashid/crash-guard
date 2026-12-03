package dev.sahilkashid.crashguard.detection

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

private const val G = 9.80665
private const val MS = 1_000_000L

/** Everything the classifier sees for one candidate. Null = signal unavailable. */
data class CrashFeatures(
    val trigger: String,
    val peakG: Double,
    val deltaVKmh: Double,
    val jerkGps: Double,
    val durationMs: Double,
    val horizontalFrac: Double,
    val lateral: Double?,
    val direction: String,
    val rotationDeg: Double,
    val orientationDeg: Double,
    val freeFallMs: Double,
    val pressureHpa: Double?,
    val loudnessDbfs: Double?,
    val soundShape: Double?,
    val speedAtImpactKmh: Double?,
    val speedAfterKmh: Double?,
    val movingAfterKmh: Double?,
    val speedDropFrac: Double?,
    val headingChangeDeg: Double?,
    val stillAfterS: Double,
    val secondaryImpacts: Int,
    val inVehicle: Boolean,
    val gatePassed: Boolean,
    val accelHz: Double,
    val gyroAvailable: Boolean,
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "trigger" to trigger, "peakG" to peakG, "deltaVKmh" to deltaVKmh, "jerkGps" to jerkGps,
        "durationMs" to durationMs, "horizontalFrac" to horizontalFrac, "lateral" to lateral,
        "direction" to direction, "rotationDeg" to rotationDeg, "orientationDeg" to orientationDeg,
        "freeFallMs" to freeFallMs, "pressureHpa" to pressureHpa, "loudnessDbfs" to loudnessDbfs,
        "soundShape" to soundShape, "speedAtImpactKmh" to speedAtImpactKmh, "speedAfterKmh" to speedAfterKmh,
        "movingAfterKmh" to movingAfterKmh, "speedDropFrac" to speedDropFrac, "headingChangeDeg" to headingChangeDeg,
        "stillAfterS" to stillAfterS, "secondaryImpacts" to secondaryImpacts, "inVehicle" to inVehicle,
        "gatePassed" to gatePassed, "accelHz" to accelHz, "gyroAvailable" to gyroAvailable,
    )
}

/** The part of the features that comes from the IMU, barometer and mic around the impact. */
data class ImpactPart(
    val peakAtNs: Long,
    val peakG: Double,
    val deltaVKmh: Double,
    val jerkGps: Double,
    val durationMs: Double,
    val horizontalFrac: Double,
    val impactVector: V3,
    val gravityBefore: V3,
    val rotationDeg: Double,
    val orientationDeg: Double,
    val freeFallMs: Double,
    val pressureHpa: Double?,
    val loudnessDbfs: Double?,
    val soundShape: Double?,
    val accelHz: Double,
)

object FeatureExtractor {
    fun mean(ring: Vec3Ring, fromNs: Long, toNs: Long): V3? {
        var sx = 0.0; var sy = 0.0; var sz = 0.0; var n = 0
        ring.forRange(fromNs, toNs) { sx += ring.x(it); sy += ring.y(it); sz += ring.z(it); n++ }
        return if (n == 0) null else V3(sx / n, sy / n, sz / n)
    }

    /** Standard deviation of |a| in g over the range, or null without samples. */
    fun magnitudeStdG(ring: Vec3Ring, fromNs: Long, toNs: Long): Double? {
        var s = 0.0; var s2 = 0.0; var n = 0
        ring.forRange(fromNs, toNs) {
            val m = sqrt((ring.x(it) * ring.x(it) + ring.y(it) * ring.y(it) + ring.z(it) * ring.z(it)).toDouble()) / G
            s += m; s2 += m * m; n++
        }
        if (n < 5) return null
        val mean = s / n
        return sqrt((s2 / n - mean * mean).coerceAtLeast(0.0))
    }

    fun impact(
        t0: Long,
        accel: Vec3Ring,
        gyro: Vec3Ring,
        pressure: ScalarRing,
        sound: List<SoundFrame>,
        cfg: DetectionConfig,
    ): ImpactPart {
        val gBefore = mean(accel, t0 + cfg.gravityBeforeFromMs * MS, t0 + cfg.gravityBeforeToMs * MS) ?: V3(0.0, 0.0, G)
        val gAfter = mean(accel, t0 + cfg.gravityAfterFromMs * MS, t0 + cfg.gravityAfterToMs * MS) ?: gBefore
        fun lin(i: Int) = V3(accel.x(i) - gBefore.x, accel.y(i) - gBefore.y, accel.z(i) - gBefore.z)

        // Rotation (rollover): degrees turned around any axis.
        var rot = 0.0
        var lastG = -1L
        gyro.forRange(t0 + cfg.rotationFromMs * MS, t0 + cfg.rotationToMs * MS) {
            val tt = gyro.time(it)
            if (lastG >= 0) {
                val dt = ((tt - lastG).coerceIn(0L, 50 * MS)) / 1e9
                val w = sqrt((gyro.x(it) * gyro.x(it) + gyro.y(it) * gyro.y(it) + gyro.z(it) * gyro.z(it)).toDouble())
                rot += Math.toDegrees(w * dt)
            }
            lastG = tt
        }

        // Barometer: rise over the pre-impact median.
        val base = pressure.valuesIn(t0 + cfg.pressureBaselineFromMs * MS, t0 + cfg.pressureBaselineToMs * MS).sorted()
        val after = pressure.valuesIn(t0, t0 + cfg.pressureSpikeToMs * MS)
        val pressureRise = if (base.isEmpty() || after.isEmpty()) null else (after.max() - base[base.size / 2]).coerceAtLeast(0.0)

        // Sound.
        val near = sound.filter { it.tNs in (t0 + cfg.soundFromMs * MS)..(t0 + cfg.soundToMs * MS) }
        val loudest = near.maxByOrNull { it.peakDbfs }
        val bg = sound.filter { it.tNs in (t0 + cfg.soundBackgroundFromMs * MS)..(t0 + cfg.soundFromMs * MS) }.map { it.rmsDbfs }.sorted()
        val bgRms = if (bg.isEmpty()) -60.0 else bg[bg.size / 2]

        // Peak.
        var peakIdx = -1
        var peak = 0.0
        accel.forRange(t0 - 50 * MS, t0 + cfg.peakSearchMs * MS) {
            val m = lin(it).norm / G
            if (peakIdx < 0 || m > peak) { peak = m; peakIdx = it }
        }
        if (peakIdx < 0) {
            return ImpactPart(
                t0, 0.0, 0.0, 0.0, 0.0, 0.0, V3.ZERO, gBefore, rot, gBefore.angleDeg(gAfter), 0.0, pressureRise,
                loudest?.peakDbfs, loudest?.let { SoundAnalyzer.crashShape(it, bgRms) }, 0.0,
            )
        }
        val peakAt = accel.time(peakIdx)

        // Pulse: contiguous region above the floor around the peak, bridging short gaps.
        val gapNs = (cfg.pulseGapMs * MS).toLong()
        val maxHalf = (cfg.pulseMaxHalfMs * MS).toLong()
        var start = peakIdx
        var lastAbove = peakIdx
        var i = peakIdx - 1
        while (i >= 0 && peakAt - accel.time(i) <= maxHalf) {
            if (lin(i).norm / G >= cfg.pulseFloorG) { lastAbove = i; start = i } else if (accel.time(lastAbove) - accel.time(i) > gapNs) break
            i--
        }
        var end = peakIdx
        lastAbove = peakIdx
        i = peakIdx + 1
        while (i < accel.size && accel.time(i) - peakAt <= maxHalf) {
            if (lin(i).norm / G >= cfg.pulseFloorG) { lastAbove = i; end = i } else if (accel.time(i) - accel.time(lastAbove) > gapNs) break
            i++
        }
        var dv = V3.ZERO
        var jerk = 0.0
        for (k in start..end) {
            val dtNs = if (k + 1 < accel.size) accel.time(k + 1) - accel.time(k) else if (k > 0) accel.time(k) - accel.time(k - 1) else 0L
            val dt = dtNs.coerceIn(0L, 20 * MS) / 1e9
            dv += lin(k) * dt
            if (k > start) {
                val d = (accel.time(k) - accel.time(k - 1)) / 1e9
                if (d > 0) jerk = max(jerk, abs(lin(k).norm - lin(k - 1).norm) / G / d)
            }
        }
        val sampleNs = if (accel.size > 1) ((accel.time(accel.size - 1) - accel.time(0)) / (accel.size - 1)).coerceAtLeast(1) else MS
        val durationMs = (accel.time(end) - accel.time(start) + sampleNs) / 1e6
        val dvNorm = dv.norm
        val horizontal = if (dvNorm == 0.0) 0.0 else dv.rejectFrom(gBefore.unit()).norm / dvNorm

        // Free fall before the trigger: the signature of a dropped or tossed phone.
        var freeFall = 0.0
        var runStart = -1L
        var prevT = -1L
        accel.forRange(t0 - cfg.freeFallLookbackMs * MS, t0) {
            val raw = sqrt((accel.x(it) * accel.x(it) + accel.y(it) * accel.y(it) + accel.z(it) * accel.z(it)).toDouble()) / G
            val tt = accel.time(it)
            if (raw < cfg.freeFallG) {
                if (runStart < 0) runStart = tt
                freeFall = max(freeFall, (tt - runStart + sampleNs) / 1e6)
            } else {
                runStart = -1
            }
            prevT = tt
        }

        var n = 0
        accel.forRange(t0 + cfg.gravityBeforeFromMs * MS, t0 + cfg.gravityAfterToMs * MS) { n++ }
        val spanS = (cfg.gravityAfterToMs - cfg.gravityBeforeFromMs) / 1000.0

        return ImpactPart(
            peakAtNs = peakAt,
            peakG = peak,
            deltaVKmh = dvNorm * 3.6,
            jerkGps = jerk,
            durationMs = durationMs,
            horizontalFrac = horizontal,
            impactVector = dv,
            gravityBefore = gBefore,
            rotationDeg = rot,
            orientationDeg = gBefore.angleDeg(gAfter),
            freeFallMs = freeFall,
            pressureHpa = pressureRise,
            loudnessDbfs = loudest?.peakDbfs,
            soundShape = loudest?.let { SoundAnalyzer.crashShape(it, bgRms) },
            accelHz = n / spanS,
        )
    }
}

data class Score(val z: Double, val probability: Double, val contributions: Map<String, Double>)

/** Logistic score: p = sigmoid(bias + Σ weight·ramp(feature)). Unknown features add nothing. */
object CrashClassifier {
    fun score(f: CrashFeatures, w: Weights): Score {
        val c = linkedMapOf<String, Double>()
        fun add(name: String, term: Term, v: Double?) { if (v != null) c[name] = term.weight * term.ramp.of(v) }
        add("peak", w.peak, f.peakG)
        add("deltaV", w.deltaV, f.deltaVKmh)
        add("jerk", w.jerk, f.jerkGps)
        add("duration", w.duration, f.durationMs)
        add("horizontal", w.horizontal, f.horizontalFrac)
        add("lateral", w.lateral, f.lateral)
        add("rotation", w.rotation, f.rotationDeg)
        add("orientation", w.orientation, f.orientationDeg)
        add("pressure", w.pressure, f.pressureHpa)
        add("loudness", w.loudness, f.loudnessDbfs)
        add("soundShape", w.soundShape, f.soundShape)
        add("speedAtImpact", w.speedAtImpact, f.speedAtImpactKmh)
        add("speedDrop", w.speedDrop, f.speedDropFrac)
        add("stillAfter", w.stillAfter, f.stillAfterS)
        add("headingChange", w.headingChange, f.headingChangeDeg)
        add("secondaryImpacts", w.secondaryImpacts, f.secondaryImpacts.toDouble())
        add("movingAfter", w.movingAfter, f.movingAfterKmh)
        add("freeFall", w.freeFall, f.freeFallMs)
        val z = w.bias + c.values.sum()
        return Score(z, 1.0 / (1.0 + kotlin.math.exp(-z)), c)
    }
}
