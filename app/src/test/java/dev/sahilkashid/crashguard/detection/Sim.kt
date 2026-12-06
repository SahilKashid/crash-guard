package dev.sahilkashid.crashguard.detection

import dev.sahilkashid.crashguard.power.LocationPlan
import dev.sahilkashid.crashguard.power.PowerConfig
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

const val GRAV = 9.80665

/**
 * How the phone delivers data. [FULL] is the v0.2 way: everything at 400 Hz, at once, GPS every second.
 * [WATCH] is the battery plan: accelerometer and gyro decimated to the watch rates, IMU data delivered
 * in 2 s batches (so GPS and ticks run ahead of it), adaptive GPS intervals, ticks only while a
 * candidate is open, and full rate only after the service has seen the jolt.
 */
data class SimProfile(
    val name: String,
    val accelEvery: Int,
    val gyroEvery: Int,
    val batchMs: Long,
    val adaptiveGps: Boolean,
    val ticksOnlyWhenBusy: Boolean,
    /** Time from the candidate opening until full rate is running (flush + re-register). */
    val burstDelayMs: Long,
    /** Extra time until Fused Location switches to 1 s fixes. */
    val gpsBurstDelayMs: Long,
) {
    companion object {
        val FULL = SimProfile("full", 1, 1, 0, adaptiveGps = false, ticksOnlyWhenBusy = false, burstDelayMs = 0, gpsBurstDelayMs = 0)
        val WATCH = SimProfile(
            "watch",
            accelEvery = 400 / PowerConfig.ACCEL_WATCH_HZ,
            gyroEvery = 400 / PowerConfig.GYRO_WATCH_HZ,
            batchMs = PowerConfig.TARGET_LATENCY_MS.toLong(),
            adaptiveGps = true,
            ticksOnlyWhenBusy = true,
            burstDelayMs = 500,
            gpsBurstDelayMs = 2_500,
        )
        /** FIFO-limited phone: the planner's floors (100 Hz accel, 50 Hz gyro). */
        val WATCH_FLOOR = WATCH.copy(name = "watch-floor", accelEvery = 400 / PowerConfig.ACCEL_MIN_HZ, gyroEvery = 400 / PowerConfig.GYRO_MIN_HZ)
    }
}

/**
 * Synthetic sensor traces generated at 400 Hz. The phone sits in a mount with gravity on +z
 * and the car's nose along phone +y, unless a test rotates it.
 */
class Sim(
    val detector: CrashDetector = CrashDetector(),
    private val hz: Int = 400,
    var mic: Boolean = false,
    var barometer: Boolean = true,
    var gyroscope: Boolean = true,
    val profile: SimProfile = SimProfile.FULL,
) {
    var tNs = 1_000_000_000L
    var speedKmh = 0.0
    var bearing = 90.0
    var gps = true
    var gravity = V3(0.0, 0.0, GRAV)
    var pressureHpa = 1013.0
    val results = mutableListOf<CandidateResult>()
    private var nextGps = tNs
    private var nextBaro = tNs
    private var nextSound = tNs
    private var nextTick = tNs
    private var pendingSound: SoundFrame? = null
    private var n = 0L
    private val queue = ArrayList<() -> CandidateResult?>()
    private var queueStartNs = -1L
    private var burstSinceNs = -1L
    private var calmSinceNs = -1L
    private val fixKmh = ArrayList<Double>()

    private val dtNs get() = 1_000_000_000L / hz

    val fired get() = results.filter { it.fired }
    val last get() = results.lastOrNull()

    private val fullRate: Boolean
        get() = (profile.accelEvery == 1 && profile.gyroEvery == 1 && profile.batchMs == 0L) ||
            (burstSinceNs >= 0 && tNs - burstSinceNs >= profile.burstDelayMs * 1_000_000)
    private val gpsBurst: Boolean
        get() = burstSinceNs >= 0 && tNs - burstSinceNs >= (profile.burstDelayMs + profile.gpsBurstDelayMs) * 1_000_000

    /** Advances one sample with [linear] m/s² on top of gravity and [rate] rad/s on the gyro. */
    fun step(linear: V3 = V3.ZERO, rate: V3 = V3.ZERO, rawOverride: V3? = null) {
        tNs += dtNs
        n++
        val t = tNs
        val vib = if (speedKmh > 1) 1.0 else 0.08
        val noise = V3(0.4 * vib * sin(t / 1e9 * 2 * PI * 11), 0.3 * vib * sin(t / 1e9 * 2 * PI * 7), vib * sin(t / 1e9 * 2 * PI * 13))
        val a = rawOverride ?: (gravity + linear + noise)
        val full = fullRate
        if (full || n % profile.accelEvery == 0L) imu { detector.onAccel(t, a.x.toFloat(), a.y.toFloat(), a.z.toFloat()) }
        if (gyroscope && (full || n % profile.gyroEvery == 0L)) imu { detector.onGyro(t, rate.x.toFloat(), rate.y.toFloat(), rate.z.toFloat()) }
        if (barometer && t >= nextBaro) { val p = pressureHpa; imu { detector.onPressure(t, p) }; nextBaro += 40_000_000L }
        if (mic && t >= nextSound) {
            collect(detector.onSound(pendingSound?.copy(tNs = t) ?: SoundFrame(t, -40.0, -50.0, 0.2, 0.05)))
            pendingSound = null
            nextSound += 32_000_000L
        }
        if (t >= nextGps) {
            if (gps) { collect(detector.onLocation(t, speedKmh, bearing)); fixKmh += speedKmh }
            nextGps += if (profile.adaptiveGps) LocationPlan.tier(fixKmh.takeLast(2), gpsBurst).intervalMs.coerceAtLeast(1_000) * 1_000_000 else 1_000_000_000L
        }
        val busy = detector.busy
        if (t >= nextTick) {
            if (!profile.ticksOnlyWhenBusy || busy) collect(detector.onTick(t))
            nextTick += 500_000_000L
        }
        if (queue.isNotEmpty() && (full || t - queueStartNs >= profile.batchMs * 1_000_000)) flush()
        updateBurst()
    }

    private fun imu(f: () -> CandidateResult?) {
        if (profile.batchMs == 0L || fullRate) {
            flush()
            collect(f())
        } else {
            if (queue.isEmpty()) queueStartNs = tNs
            queue += f
        }
    }

    private fun flush() {
        val batch = queue.toList()
        queue.clear()
        batch.forEach { collect(it()) }
    }

    /** The service enters burst once it has *processed* a jolt, i.e. after the batch arrives. */
    private fun updateBurst() {
        val active = detector.busy || detector.fired != null
        if (active) {
            calmSinceNs = -1
            if (burstSinceNs < 0) burstSinceNs = tNs
        } else if (burstSinceNs >= 0) {
            if (calmSinceNs < 0) calmSinceNs = tNs
            if (tNs - calmSinceNs >= PowerConfig.BURST_HOLD_MS * 1_000_000) { burstSinceNs = -1; calmSinceNs = -1 }
        }
    }

    private fun collect(r: CandidateResult?) { if (r != null) results += r }

    fun hold(seconds: Double, linear: V3 = V3.ZERO) { repeat((seconds * hz).toInt()) { step(linear) } }

    /** Linear speed change; the car's acceleration shows up along +y. */
    fun ramp(seconds: Double, toKmh: Double) {
        val from = speedKmh
        val steps = (seconds * hz).toInt()
        val accel = (toKmh - from) / 3.6 / seconds
        for (i in 1..steps) { speedKmh = from + (toKmh - from) * i / steps; step(V3(0.0, accel, 0.0)) }
    }

    /** Drive off from rest to [kmh] and cruise, so the heading axis is learnt. */
    fun driveTo(kmh: Double, cruise: Double = 12.0) { if (speedKmh == 0.0) hold(2.0); ramp(8.0, kmh); hold(cruise) }

    /** Half-sine pulse of [g] peak along [dir] (phone axes) lasting [ms]. */
    fun pulse(ms: Double, g: Double, dir: V3) {
        val steps = (ms / 1000 * hz).toInt().coerceAtLeast(1)
        val u = dir.unit()
        for (i in 0 until steps) step(u * (g * GRAV * sin(PI * (i + 0.5) / steps)))
    }

    fun freeFall(ms: Double) { repeat((ms / 1000 * hz).toInt()) { step(rawOverride = V3(0.05, 0.03, 0.1)) } }

    /** Spins the phone (and car) around [axis] at [degPerS], rotating gravity with it. */
    fun rotate(seconds: Double, degPerS: Double, axis: V3) {
        val u = axis.unit()
        val w = Math.toRadians(degPerS)
        repeat((seconds * hz).toInt()) {
            val th = w / hz
            val c = cos(-th); val s = sin(-th)
            val g = gravity
            val cross = V3(u.y * g.z - u.z * g.y, u.z * g.x - u.x * g.z, u.x * g.y - u.y * g.x)
            gravity = g * c + cross * s + u * ((u dot g) * (1 - c))
            step(rate = u * w)
        }
    }

    /**
     * The car turns at constant speed: yaw about gravity at [degPerS] (positive = left), the GPS bearing
     * follows, and the phone feels the centripetal pull sideways. [tilt] (rad/s, phone axes) adds the
     * phone tipping in its holder at the same time; [spin] (deg/s) the phone swivelling in a cupholder
     * on top of the car's yaw; [extra] is added linear acceleration.
     */
    fun turn(seconds: Double, degPerS: Double, tilt: V3 = V3.ZERO, extra: V3 = V3.ZERO, spin: Double = 0.0) {
        val w = Math.toRadians(degPerS)
        repeat((seconds * hz).toInt()) {
            val up = gravity.unit()
            val rate = up * (w + Math.toRadians(spin)) + tilt
            if (tilt.norm > 0) {
                val th = tilt.norm / hz
                val u = tilt.unit()
                val c = cos(-th); val s = sin(-th)
                val g = gravity
                val cross = V3(u.y * g.z - u.z * g.y, u.z * g.x - u.x * g.z, u.x * g.y - u.y * g.x)
                gravity = g * c + cross * s + u * ((u dot g) * (1 - c))
            }
            bearing = ((bearing - degPerS / hz) % 360 + 360) % 360
            val centripetal = speedKmh / 3.6 * w // toward the inside of the turn
            step(SIDE * (-centripetal) + extra, rate)
        }
    }

    /** The phone tips by [deg] about [axis] over [seconds] (sliding in a cupholder), car going straight. */
    fun tip(seconds: Double, deg: Double, axis: V3) = turn(seconds, 0.0, axis.unit() * Math.toRadians(deg / seconds))

    /**
     * On foot with the phone in a hand or pocket: footfalls peaking at [peakG] at [cadenceHz], the phone
     * swinging ±[swingDeg] about its side axis once every two steps. GPS reports [kmh].
     */
    fun gait(seconds: Double, cadenceHz: Double, peakG: Double, kmh: Double, swingDeg: Double = 40.0) {
        speedKmh = kmh
        val period = 1.0 / cadenceHz
        val pulse = minOf(0.12, period * 0.4)
        val baseline = -peakG * pulse * 2 / PI / (period - pulse)
        val amp = Math.toRadians(swingDeg)
        val wSwing = 2 * PI * cadenceHz / 2
        repeat((seconds * hz).toInt()) { i ->
            val t = i.toDouble() / hz
            val ph = t % period
            val up = gravity.unit()
            val lin = up * (GRAV * if (ph < pulse) peakG * sin(PI * ph / pulse) else baseline)
            val wNow = amp * wSwing * cos(wSwing * t)
            val u = SIDE.unit()
            val rate = u * wNow
            val th = wNow / hz
            val c = cos(-th); val s = sin(-th)
            val g = gravity
            val cross = V3(u.y * g.z - u.z * g.y, u.z * g.x - u.x * g.z, u.x * g.y - u.y * g.x)
            gravity = g * c + cross * s + u * ((u dot g) * (1 - c))
            step(lin, rate)
        }
    }

    /** The step detector reports [count] steps now. */
    fun steps(count: Int) { detector.onSteps(tNs, count) }

    fun bang(peakDbfs: Double = -0.5, low: Double = 0.5, high: Double = 0.4) {
        pendingSound = SoundFrame(0, peakDbfs, peakDbfs - 6, low, high)
    }

    /** Car stopped, phone motionless, for [seconds]. */
    fun stopped(seconds: Double) { speedKmh = 0.0; hold(seconds) }

    companion object {
        val FORWARD = V3(0.0, 1.0, 0.0)
        val BACKWARD = V3(0.0, -1.0, 0.0)
        val SIDE = V3(1.0, 0.0, 0.0)
        val UP = V3(0.0, 0.0, 1.0)
    }
}
