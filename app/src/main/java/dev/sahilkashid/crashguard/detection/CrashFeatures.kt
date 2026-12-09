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
    /** Roll/pitch only: rotation about horizontal axes (rollover). Turning (yaw) is not counted. */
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
    /** Signed rotation about the gravity axis (turning), degrees, over the turn window. */
    val yawDeg: Double = 0.0,
    /** 0..1: how much this looks like an ordinary turn (yaw that matches the GPS bearing change, no big hit). */
    val turn: Double = 0.0,
    /** A short, sharp pulse above the sensitivity's impact floor. */
    val genuineImpact: Boolean = true,
    /** Rotation about horizontal axes plus a large tilt that persists. */
    val confirmedRollover: Boolean = false,
    /** How many independent signals back the impact (speed drop, stopped, pressure, bang, delta-v, extra hits, roll). */
    val corroboration: Int = 0,
    /** Fastest accurate GPS speed in the 10 s before the trigger: was a vehicle actually moving? */
    val vehicleSpeedKmh: Double? = null,
    /** Tilt from before the trigger, measured again at decision time. */
    val tiltNowDeg: Double? = null,
    /** Why the phone looked carried by someone on foot (gait, steps, Activity Recognition), or null. */
    val onFoot: String? = null,
    /** Half a turn or more of roll/pitch with no vehicle speed: a phone handled, dropped or tumbling. */
    val tumble: Boolean = false,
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
        "yawDeg" to yawDeg, "turn" to turn, "genuineImpact" to genuineImpact,
        "confirmedRollover" to confirmedRollover, "corroboration" to corroboration,
        "vehicleSpeedKmh" to vehicleSpeedKmh, "tiltNowDeg" to tiltNowDeg, "onFoot" to onFoot, "tumble" to tumble,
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
    /** Roll/pitch rotation (about horizontal axes), degrees. */
    val rotationDeg: Double,
    val orientationDeg: Double,
    val freeFallMs: Double,
    val pressureHpa: Double?,
    val loudnessDbfs: Double?,
    val soundShape: Double?,
    val accelHz: Double,
    /** Signed rotation about the gravity axis over the turn window, degrees. */
    val yawDeg: Double = 0.0,
)

/**
 * Gravity in phone coordinates over time, carried through rotations by the gyro from a reference
 * estimate. Lets the detector tell a phone that tilts (gravity moves in phone axes) from a real
 * impact, and split rotation into yaw (about gravity: turning) and roll/pitch (rollover).
 */
class GravityTrack(gyro: Vec3Ring, fromNs: Long, toNs: Long, refNs: Long, private val ref: V3) {
    private val ts: LongArray
    private val gs: Array<V3>
    private val ws: Array<V3>

    init {
        val t = ArrayList<Long>(); val w = ArrayList<V3>()
        gyro.forRange(fromNs, toNs) { t += gyro.time(it); w += V3(gyro.x(it).toDouble(), gyro.y(it).toDouble(), gyro.z(it).toDouble()) }
        ts = t.toLongArray()
        ws = w.toTypedArray()
        val mag = ref.norm
        val g = arrayOfNulls<V3>(ts.size)
        if (ts.isNotEmpty()) {
            var k0 = ts.indexOfFirst { it >= refNs }
            if (k0 < 0) k0 = ts.size - 1
            g[k0] = ref
            fun turn(v: V3, om: V3, dt: Double): V3 {
                // Body-frame rate of a fixed world vector: dv/dt = -ω × v.
                val c = V3(om.y * v.z - om.z * v.y, om.z * v.x - om.x * v.z, om.x * v.y - om.y * v.x)
                val n = v - c * dt
                return if (n.norm == 0.0) v else n.unit() * mag
            }
            for (k in k0 + 1 until ts.size) g[k] = turn(g[k - 1]!!, ws[k], (ts[k] - ts[k - 1]).coerceIn(0L, 50 * MS) / 1e9)
            for (k in k0 - 1 downTo 0) g[k] = turn(g[k + 1]!!, ws[k + 1] * -1.0, (ts[k + 1] - ts[k]).coerceIn(0L, 50 * MS) / 1e9)
        }
        gs = Array(ts.size) { g[it]!! }
    }

    val hasGyro get() = ts.isNotEmpty()

    /** Gravity at [tNs] (the latest gyro step at or before it), or the reference without gyro data. */
    fun at(tNs: Long): V3 {
        if (ts.isEmpty()) return ref
        var lo = 0; var hi = ts.size - 1
        if (tNs <= ts[0]) return gs[0]
        while (lo < hi) { val mid = (lo + hi + 1) / 2; if (ts[mid] <= tNs) lo = mid else hi = mid - 1 }
        return gs[lo]
    }

    /** Integrated yaw (signed, about gravity) and roll/pitch (unsigned) over the range, degrees. */
    fun split(fromNs: Long, toNs: Long): Pair<Double, Double> {
        var yaw = 0.0; var tilt = 0.0
        for (k in 1 until ts.size) {
            if (ts[k] < fromNs || ts[k] > toNs) continue
            val dt = (ts[k] - ts[k - 1]).coerceIn(0L, 50 * MS) / 1e9
            val up = gs[k].unit()
            val along = ws[k] dot up
            yaw += Math.toDegrees(along * dt)
            tilt += Math.toDegrees((ws[k] - up * along).norm * dt)
        }
        return yaw to tilt
    }
}

object FeatureExtractor {
    fun mean(ring: Vec3Ring, fromNs: Long, toNs: Long): V3? {
        var sx = 0.0; var sy = 0.0; var sz = 0.0; var n = 0
        ring.forRange(fromNs, toNs) { sx += ring.x(it); sy += ring.y(it); sz += ring.z(it); n++ }
        return if (n == 0) null else V3(sx / n, sy / n, sz / n)
    }

    /** Standard deviation of |a| in g over the range, or null without samples. */
    /**
     * Gait in |a|: regular peaks of at least [minPeakG] above 1 g, 0.25–0.8 s apart (75–240 steps a
     * minute), at least 6 of them over 2.5 s or more, with steady spacing. A car's vibration is faster
     * and weaker, and road bumps are irregular. Returns the cadence in steps per second, or null.
     */
    fun gaitCadence(ring: Vec3Ring, fromNs: Long, toNs: Long, minPeakG: Double = 0.3): Double? {
        val peaks = ArrayList<Long>()
        var smooth = Double.NaN
        var lastT = -1L
        var prev = Double.NaN; var prevT = 0L; var rising = false
        ring.forRange(fromNs, toNs) {
            val t = ring.time(it)
            val m = sqrt((ring.x(it) * ring.x(it) + ring.y(it) * ring.y(it) + ring.z(it) * ring.z(it)).toDouble()) / G - 1.0
            val dt = if (lastT < 0) 0.0 else (t - lastT) / 1e9
            lastT = t
            // ~8 Hz low-pass: keeps footfalls, drops engine and road buzz.
            smooth = if (smooth.isNaN()) m else smooth + (m - smooth) * (dt / (0.02 + dt))
            if (!prev.isNaN()) {
                if (smooth > prev) rising = true
                else if (rising && smooth < prev) {
                    if (prev >= minPeakG && (peaks.isEmpty() || prevT - peaks.last() >= 250 * MS)) peaks += prevT
                    rising = false
                }
            }
            prev = smooth; prevT = t
        }
        if (peaks.size < 6 || peaks.last() - peaks.first() < 2_500 * MS) return null
        val gaps = peaks.zipWithNext { a, b -> (b - a) / 1e9 }.sorted()
        val median = gaps[gaps.size / 2]
        if (median !in 0.25..0.8) return null
        val mean = gaps.average()
        val sd = sqrt(gaps.sumOf { (it - mean) * (it - mean) } / gaps.size)
        if (sd / mean > 0.35) return null
        return 1.0 / median
    }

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
        // Gravity follows the phone's rotation (gyro), so a phone tipping in a cupholder or a car turning
        // isn't mistaken for linear acceleration. Without a gyro it stays at the pre-impact estimate.
        val track = GravityTrack(
            gyro,
            t0 + minOf(cfg.yawFromMs, cfg.rotationFromMs, cfg.gravityBeforeFromMs) * MS,
            t0 + maxOf(cfg.yawToMs, cfg.rotationToMs, cfg.gravityAfterToMs) * MS,
            t0 + cfg.gravityBeforeToMs * MS,
            gBefore,
        )
        val trackFrom = t0 + cfg.gravityBeforeToMs * MS
        fun lin(i: Int): V3 {
            val g = if (accel.time(i) < trackFrom) gBefore else track.at(accel.time(i))
            return V3(accel.x(i) - g.x, accel.y(i) - g.y, accel.z(i) - g.z)
        }

        // Rotation split: yaw (about gravity) is turning; roll/pitch (about horizontal axes) is rollover.
        val rot = track.split(t0 + cfg.rotationFromMs * MS, t0 + cfg.rotationToMs * MS).second
        val yaw = track.split(t0 + cfg.yawFromMs * MS, t0 + cfg.yawToMs * MS).first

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
                loudest?.peakDbfs, loudest?.let { SoundAnalyzer.crashShape(it, bgRms) }, 0.0, yaw,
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
            yawDeg = yaw,
        )
    }
}

data class Score(val z: Double, val probability: Double, val contributions: Map<String, Double>)

/** Logistic score: p = sigmoid(bias + Σ weight·ramp(feature)). Unknown features add nothing. */
/** The verdict on one candidate's features. Pure, so recorded events can be replayed through it. */
data class Decision(
    val score: Score,
    val fire: Boolean,
    val verdict: String,
    val genuineImpact: Boolean,
    val confirmedRollover: Boolean,
    val corroboration: Int,
    val vehicleMoving: Boolean,
    val tumble: Boolean,
)

object CrashDecision {
    /**
     * Rules on top of the score:
     * - No alert outside a vehicle context ([CrashFeatures.gatePassed]) or while carried on foot.
     * - Rotation, tilt, rollover and a speed drop only mean something when a vehicle was moving
     *   (≥ [DetectionConfig.vehicleKmh] at impact). Without that, they are a phone being handled,
     *   pocketed, dropped or swung, and lots of rotation ending upright is a tumble, never a crash.
     * - A rollover needs vehicle speed at the trigger, and stopping from walking pace is not a speed drop.
     * - A genuine sharp impact (or a confirmed rollover at speed), backed by enough independent signals.
     */
    fun decide(f: CrashFeatures, cfg: DetectionConfig): Decision {
        val sens = cfg.sensitivity
        val v = f.vehicleSpeedKmh ?: f.speedAtImpactKmh ?: 0.0
        val moving = v >= cfg.vehicleKmh
        val tumble = (!moving || (f.speedAtImpactKmh ?: v) < cfg.vehicleKmh) && f.rotationDeg >= cfg.tumbleRotationDeg
        val genuine = f.peakG >= sens.impactFloorG && f.jerkGps >= sens.jerkFloorGps
        // Speed when the event began (last fix before the trigger), not the fastest of the 10 s before:
        // 55 km/h ten seconds ago and 7 km/h now is a car pulling in, not a car that rolled.
        val atTrigger = f.speedAtImpactKmh ?: v
        val atSpeed = !cfg.rolloverNeedsSpeedAtTrigger || atTrigger >= cfg.vehicleKmh
        val rollover = moving && atSpeed && f.peakG >= cfg.rolloverMinPeakG && f.rotationDeg >= cfg.rolloverRotationDeg &&
            f.orientationDeg >= cfg.rolloverTiltDeg && (f.tiltNowDeg ?: f.orientationDeg) >= cfg.rolloverTiltDeg
        val slowDrop = (f.speedAtImpactKmh ?: v) < cfg.speedDropMinKmh
        val scored = when {
            !moving -> f.copy(rotationDeg = 0.0, orientationDeg = 0.0, speedDropFrac = null)
            slowDrop -> f.copy(speedDropFrac = null)
            else -> f
        }
        val corroboration = listOf(
            (scored.speedDropFrac ?: 0.0) >= 0.5,
            f.stillAfterS >= 2.0,
            (f.pressureHpa ?: 0.0) >= 0.3,
            (f.loudnessDbfs ?: -99.0) >= -6.0 && (f.soundShape ?: 0.0) >= 0.5,
            f.deltaVKmh >= 8.0,
            f.secondaryImpacts >= 1,
            scored.rotationDeg >= 90.0,
        ).count { it }
        val score = CrashClassifier.score(scored, cfg.weights)
        val impactOk = genuine || rollover
        val backed = corroboration >= sens.minCorroboration || rollover
        val armed = f.gatePassed && f.onFoot == null && !tumble
        // Driving on at speed afterwards means the car was not stopped by whatever happened to the phone.
        val droveOn = f.movingAfterKmh != null && f.movingAfterKmh >= cfg.weights.movingAfter.ramp.hi
        val fire = armed && !droveOn && impactOk && backed && score.probability >= sens.fireProbability
        val verdict = when {
            !f.gatePassed -> "not in a vehicle"
            f.onFoot != null -> "on foot (${f.onFoot})"
            tumble -> "phone handled, no vehicle speed"
            fire -> "fired"
            droveOn -> "kept driving"
            !impactOk -> if (f.turn >= 0.5) "turn, no impact" else "no sharp impact"
            !backed -> "not enough corroboration"
            else -> "below threshold"
        }
        return Decision(score, fire, verdict, genuine, rollover, corroboration, moving, tumble)
    }
}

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
        // A GPS bearing change that matches the gyro's yaw is a turn, not a spin.
        add("headingChange", w.headingChange, if (f.turn >= 0.5) null else f.headingChangeDeg)
        if (f.turn > 0) c["turn"] = w.turn * f.turn
        add("secondaryImpacts", w.secondaryImpacts, f.secondaryImpacts.toDouble())
        add("movingAfter", w.movingAfter, f.movingAfterKmh)
        add("freeFall", w.freeFall, f.freeFallMs)
        val z = w.bias + c.values.sum()
        return Score(z, 1.0 / (1.0 + kotlin.math.exp(-z)), c)
    }
}
