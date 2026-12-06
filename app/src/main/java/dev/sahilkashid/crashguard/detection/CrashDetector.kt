package dev.sahilkashid.crashguard.detection

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

private const val G = 9.80665
private const val MS = 1_000_000L
private const val S = 1_000_000_000L

data class SpeedFix(val tNs: Long, val kmh: Double, val bearingDeg: Double?, val accuracyM: Float? = null)

/** One finished candidate: fired or not, with the reasons. */
data class CandidateResult(
    val features: CrashFeatures,
    val score: Score,
    val sensitivity: Sensitivity,
    val fired: Boolean,
    val verdict: String,
    val triggerAtNs: Long,
)

/**
 * Crash detector. Raw sensor streams go into ring buffers; a cheap trigger (impact
 * spike or fast rotation) opens a candidate; once the post-impact windows have
 * filled, features are extracted and scored by [CrashClassifier]. Pure Kotlin, one
 * thread, one clock (elapsed-realtime nanoseconds), so it runs the same in tests.
 */
class CrashDetector(config: DetectionConfig = DetectionConfig()) {
    var config: DetectionConfig = config
        private set

    private val accel = Vec3Ring(16_384)
    private val gyro = Vec3Ring(16_384)
    private val pressure = ScalarRing(2_048)
    private val sound = ArrayDeque<SoundFrame>()
    private val speeds = ArrayDeque<SpeedFix>()
    private val heading = HeadingAxis()
    /** Pairs of fixes waiting for accelerometer data to cover them (sensors arrive batched). */
    private val pendingLearn = ArrayDeque<Pair<SpeedFix, SpeedFix>>()

    private var gravityLp: V3? = null
    /** Much slower gravity estimate, so a sustained speed-up or braking isn't absorbed into it. */
    private var gravitySlow: V3? = null
    private var lastAccelNs = -1L
    private var lastGyroNs = -1L
    private var rotationAccumDeg = 0.0
    private var inVehicle = false
    private var sawGyro = false
    /** Last time two accurate fixes in a row showed vehicle speed. */
    private var lastVehicleNs = Long.MIN_VALUE
    private var lastGoodFix: SpeedFix? = null
    private val steps = ArrayDeque<Pair<Long, Int>>()
    private var lastFootNs = Long.MIN_VALUE

    private class Candidate(val t0: Long, val trigger: String, val gate: Boolean, val inVehicle: Boolean) {
        var lastTriggerNs = t0
        var secondary = 0
        var impact: ImpactPart? = null
        var stoppedAtNs: Long? = null
    }

    private var candidate: Candidate? = null
    var fired: CandidateResult? = null
        private set

    val busy: Boolean get() = candidate != null

    fun updateConfig(c: DetectionConfig) { config = c }

    /** Re-arms after an alert has been handled. Sensor history is kept. */
    fun reset() {
        candidate = null
        fired = null
        rotationAccumDeg = 0.0
    }

    fun onVehicle(inVehicle: Boolean) { this.inVehicle = inVehicle }

    /** The step detector counted [count] steps at [tNs] (sensor clock). */
    /** The step detector counted [count] steps at [tNs] (sensor clock; batched, so possibly in the past). */
    fun onSteps(tNs: Long, count: Int = 1) {
        steps.addLast(tNs to count)
        while (steps.isNotEmpty() && steps.last().first - steps.first().first > 60 * S) steps.removeFirst()
    }

    /** Activity Recognition says walking, running or on foot (at [tNs], sensor clock). */
    fun onFoot(tNs: Long) { lastFootNs = tNs }

    private fun stepsIn(fromNs: Long, toNs: Long) = steps.filter { it.first in fromNs..toNs }.sumOf { it.second }

    /** Raw accelerometer, m/s², gravity included. */
    fun onAccel(tNs: Long, x: Float, y: Float, z: Float): CandidateResult? {
        accel.add(tNs, x, y, z)
        val raw = V3(x.toDouble(), y.toDouble(), z.toDouble())
        val g = gravityLp
        val dt = if (lastAccelNs < 0) 0.0 else (tNs - lastAccelNs) / 1e9
        lastAccelNs = tNs
        gravityLp = if (g == null) raw else g + (raw - g) * (dt / (1.0 + dt))
        val gs = gravitySlow
        gravitySlow = if (gs == null) raw else gs + (raw - gs) * (dt / (config.headingGravityTauS + dt))
        val lin = (raw - (g ?: raw)).norm / G
        if (lin >= config.triggerG) trigger(tNs, "impact", lin)
        drainLearning(tNs)
        return advance(tNs)
    }

    /** Gyroscope, rad/s. */
    fun onGyro(tNs: Long, x: Float, y: Float, z: Float): CandidateResult? {
        sawGyro = true
        gyro.add(tNs, x, y, z)
        val dt = if (lastGyroNs < 0) 0.0 else ((tNs - lastGyroNs).coerceAtMost(100 * MS)) / 1e9
        lastGyroNs = tNs
        // Only roll/pitch (rotation about horizontal axes) can open a candidate. Yaw about gravity is the car turning.
        val om = V3(x.toDouble(), y.toDouble(), z.toDouble())
        val up = gravityLp?.unit()
        val w = if (up == null || up.norm == 0.0) om.norm else (om - up * (om dot up)).norm
        rotationAccumDeg = rotationAccumDeg * exp(-dt / config.rotationDecayS) + Math.toDegrees(w * dt)
        if (rotationAccumDeg >= config.rotationTriggerDeg) trigger(tNs, "rotation", 0.0)
        return advance(tNs)
    }

    fun onPressure(tNs: Long, hPa: Double): CandidateResult? {
        pressure.add(tNs, hPa)
        return advance(tNs)
    }

    fun onSound(frame: SoundFrame): CandidateResult? {
        sound.addLast(frame)
        while (sound.isNotEmpty() && frame.tNs - sound.first().tNs > 8 * S) sound.removeFirst()
        return advance(frame.tNs)
    }

    fun onLocation(tNs: Long, kmh: Double, bearingDeg: Double?, accuracyM: Float? = null): CandidateResult? {
        val prev = speeds.lastOrNull()
        if (prev != null && tNs <= prev.tNs) return null // duplicate (fused + passive) or out of order
        val fix = SpeedFix(tNs, kmh, bearingDeg, accuracyM)
        if (accuracyM == null || accuracyM <= config.vehicleMaxAccuracyM) {
            val g = lastGoodFix
            if (kmh >= config.vehicleKmh && g != null && g.kmh >= config.vehicleKmh && tNs - g.tNs <= config.vehicleSustainGapMs * MS) {
                lastVehicleNs = tNs
            }
            lastGoodFix = fix
        }
        speeds.addLast(fix)
        while (speeds.isNotEmpty() && tNs - speeds.first().tNs > 90 * S) speeds.removeFirst()
        // Learn only in normal driving; an impact would teach it the wrong way round.
        if (prev != null && candidate == null && fired == null && tNs - prev.tNs in 1..(config.headingLearnMaxGapMs * MS)) {
            pendingLearn.addLast(prev to fix)
            drainLearning(lastAccelNs)
        }
        candidate?.let { updateStopped(it, fix) }
        return advance(tNs)
    }

    private fun updateStopped(c: Candidate, fix: SpeedFix) {
        if (fix.tNs <= c.t0) return
        if (fix.kmh <= config.stoppedKmh) {
            if (c.stoppedAtNs == null) c.stoppedAtNs = fix.tNs
        } else {
            c.stoppedAtNs = null
        }
    }

    /** Learns from fix pairs once accelerometer samples cover them. */
    private fun drainLearning(accelNowNs: Long) {
        while (pendingLearn.isNotEmpty() && pendingLearn.first().second.tNs <= accelNowNs) {
            val (a, b) = pendingLearn.removeFirst()
            if (candidate == null && fired == null) learnHeading(a, b.tNs, b.kmh)
        }
        while (pendingLearn.size > 32) pendingLearn.removeFirst()
    }

    /**
     * The clock the windows are judged on. With batched sensors, location and ticks run ahead
     * of the accelerometer; features must wait until the accelerometer has caught up.
     */
    private fun dataNow(tNs: Long): Long =
        if (lastAccelNs >= 0 && tNs - lastAccelNs < config.accelStaleMs * MS) minOf(tNs, lastAccelNs) else tNs

    fun onTick(tNs: Long): CandidateResult? = advance(tNs)

    /** Std-dev of |a| in g over the newest [ms] of accelerometer data, for the power plan's motion check. */
    fun recentMotionStdG(ms: Long = 2_000): Double? {
        val end = lastAccelNs.takeIf { it >= 0 } ?: return null
        return FeatureExtractor.magnitudeStdG(accel, end - ms * MS, end)
    }

    private fun learnHeading(prev: SpeedFix, tNs: Long, kmh: Double) {
        val g = gravitySlow ?: return
        val m = FeatureExtractor.mean(accel, prev.tNs, tNs) ?: return
        val dvdt = (kmh - prev.kmh) / 3.6 / ((tNs - prev.tNs) / 1e9)
        heading.observe(g, m - g, dvdt)
    }

    /**
     * Armed only in a real vehicle context: sustained vehicle speed in the last 90 s, or in the last
     * 3 min while Activity Recognition says in a vehicle. Activity Recognition alone never arms it.
     */
    private fun gate(tNs: Long): Boolean {
        if (lastVehicleNs == Long.MIN_VALUE) return false
        val since = tNs - lastVehicleNs
        return since <= config.gateVehicleLookbackMs * MS || (inVehicle && since <= config.gateArVehicleLookbackMs * MS)
    }

    /** Why this looks like someone on foot carrying the phone, or null. */
    private fun onFootReason(c: Candidate, tNs: Long, vehicleKmh: Double?): String? {
        if ((vehicleKmh ?: 0.0) >= config.onFootOverrideKmh) return null // clearly a moving vehicle
        FeatureExtractor.gaitCadence(accel, c.t0 + config.gaitFromMs * MS, c.t0 + config.gaitToMs * MS)?.let {
            return "gait %.1f steps/s".format(java.util.Locale.US, it)
        }
        val before = stepsIn(c.t0 - config.stepsBeforeMs * MS, c.t0)
        if (before >= config.stepsBeforeMin) return "$before steps before"
        val after = stepsIn(c.t0 + 1, tNs)
        if (after >= config.stepsAfterMin) return "$after steps after"
        if (lastFootNs != Long.MIN_VALUE && c.t0 - lastFootNs <= config.arFootRecentMs * MS &&
            (lastVehicleNs == Long.MIN_VALUE || lastFootNs >= lastVehicleNs)
        ) return "Activity Recognition: on foot"
        return null
    }

    private fun trigger(tNs: Long, kind: String, linG: Double) {
        if (fired != null) return
        val c = candidate
        if (c != null) {
            if (tNs - c.lastTriggerNs > 300 * MS) c.secondary++
            c.lastTriggerNs = tNs
            return
        }
        val gate = gate(tNs)
        if (!gate && !(kind == "impact" && linG >= config.logGateRejectsAboveG)) return
        val c2 = Candidate(tNs, kind, gate, inVehicle)
        candidate = c2
        // Fixes newer than the trigger may already be here when sensor data comes batched.
        speeds.forEach { updateStopped(c2, it) }
        if (kind == "rotation") rotationAccumDeg = 0.0
    }

    private fun advance(wallNs: Long): CandidateResult? {
        val c = candidate ?: return null
        val tNs = dataNow(wallNs)
        if (c.impact == null) {
            if (tNs < c.t0 + config.featuresReadyMs * MS) return null
            c.impact = FeatureExtractor.impact(c.t0, accel, gyro, pressure, sound.toList(), config)
            if (!c.gate) return finish(c, tNs)
        }
        val movingAfter = speeds.filter { it.tNs >= c.t0 + config.movingAfterMinDelayMs * MS }.maxOfOrNull { it.kmh }
        val stopped = c.stoppedAtNs
        val done = (stopped != null && tNs - stopped >= config.stillConfirmMs * MS) ||
            (movingAfter != null && movingAfter >= config.weights.movingAfter.ramp.hi) ||
            tNs >= c.t0 + config.decisionDeadlineMs * MS
        return if (done) finish(c, tNs) else null
    }

    private fun finish(c: Candidate, tNs: Long): CandidateResult {
        val imp = c.impact!!
        val latest = speeds.lastOrNull()
        val gpsFresh = latest != null && tNs - latest.tNs <= config.gpsFreshMs * MS && latest.tNs > c.t0
        // Speed right before the trigger: the newest fix, not the fastest of the last few seconds,
        // so slowing down for a turn isn't later read as a crash-like speed drop.
        val atImpact = speeds.lastOrNull { it.tNs in (c.t0 - config.speedAtImpactMaxAgeMs * MS)..(c.t0 + 500 * MS) }?.kmh
        val after = if (gpsFresh) latest!!.kmh else null
        val movingAfter = speeds.filter { it.tNs >= c.t0 + config.movingAfterMinDelayMs * MS }.maxOfOrNull { it.kmh }
        val drop = if (atImpact != null && atImpact >= config.stoppedKmh && after != null) {
            ((atImpact - after) / atImpact).coerceIn(0.0, 1.0)
        } else {
            null
        }
        val stopped = c.stoppedAtNs
        val still = if (gpsFresh) {
            if (stopped != null) (tNs - stopped) / 1e9 else 0.0
        } else {
            imuStillSeconds(tNs)
        }
        val pre = speeds.lastOrNull { it.tNs in (c.t0 - 3 * S)..c.t0 && it.kmh >= 10 && it.bearingDeg != null }?.bearingDeg
        val headingChange = pre?.let { p ->
            speeds.filter { it.tNs in (c.t0 + 1)..(c.t0 + 4 * S) && it.kmh >= 8 && it.bearingDeg != null }
                .maxOfOrNull { bearingDiff(p, it.bearingDeg!!) }
        }
        val gNow = imp.gravityBefore
        // The tilt must still be there at decision time, not just a phone that wobbled.
        val tiltNow = FeatureExtractor.mean(accel, tNs - S, tNs)?.let { gNow.angleDeg(it) } ?: imp.orientationDeg
        val turn = turnEvidence(imp, headingChange)
        val vehicleKmh = speeds.filter {
            it.tNs in (c.t0 - config.vehicleSpeedLookbackMs * MS)..(c.t0 + 500 * MS) &&
                (it.accuracyM == null || it.accuracyM <= config.vehicleMaxAccuracyM)
        }.maxOfOrNull { it.kmh }
        val draft = CrashFeatures(
            trigger = c.trigger,
            peakG = imp.peakG,
            deltaVKmh = imp.deltaVKmh,
            jerkGps = imp.jerkGps,
            durationMs = imp.durationMs,
            horizontalFrac = imp.horizontalFrac,
            lateral = heading.lateralness(imp.impactVector, gNow),
            direction = heading.direction(imp.impactVector, gNow),
            rotationDeg = imp.rotationDeg,
            orientationDeg = imp.orientationDeg,
            freeFallMs = imp.freeFallMs,
            pressureHpa = imp.pressureHpa,
            loudnessDbfs = imp.loudnessDbfs,
            soundShape = imp.soundShape,
            speedAtImpactKmh = atImpact,
            speedAfterKmh = after,
            movingAfterKmh = movingAfter,
            speedDropFrac = drop,
            headingChangeDeg = headingChange,
            stillAfterS = still,
            secondaryImpacts = c.secondary,
            inVehicle = c.inVehicle,
            gatePassed = c.gate,
            accelHz = imp.accelHz,
            gyroAvailable = sawGyro,
            yawDeg = imp.yawDeg,
            turn = turn,
            vehicleSpeedKmh = vehicleKmh,
            tiltNowDeg = tiltNow,
            onFoot = if (c.gate) onFootReason(c, tNs, vehicleKmh) else null,
        )
        val d = CrashDecision.decide(draft, config)
        val features = draft.copy(
            genuineImpact = d.genuineImpact, confirmedRollover = d.confirmedRollover,
            corroboration = d.corroboration, tumble = d.tumble,
        )
        val score = d.score
        val fire = d.fire
        val verdict = d.verdict
        val result = CandidateResult(features, score, config.sensitivity, fire, verdict, c.t0)
        candidate = null
        if (fire) fired = result
        return result
    }

    /** Seconds, counting back from now, that the phone has been motionless. */
    private fun imuStillSeconds(tNs: Long): Double {
        var s = 0
        while (s < 8) {
            val std = FeatureExtractor.magnitudeStdG(accel, tNs - (s + 1) * S, tNs - s * S) ?: break
            if (std > config.stillAccelStdG) break
            s++
        }
        return s.toDouble()
    }

    /**
     * 0..1 evidence that the event was an ordinary turn: real yaw about gravity, a GPS bearing change
     * that agrees with it, little roll/pitch, and no hard hit. 0.5 when GPS can't confirm the bearing.
     */
    private fun turnEvidence(imp: ImpactPart, headingChange: Double?): Double {
        val yaw = abs(imp.yawDeg)
        if (yaw < config.turnMinYawDeg || imp.peakG >= config.turnMaxPeakG || imp.rotationDeg >= 90.0) return 0.0
        if (headingChange == null) return 0.5
        val expected = minOf(yaw, 180.0)
        return if (headingChange >= 0.5 * expected) 1.0 else 0.0
    }

    private fun bearingDiff(a: Double, b: Double): Double {
        val d = abs(a - b) % 360
        return if (d > 180) 360 - d else d
    }
}
