package dev.sahilkashid.crashguard.detection

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

const val GRAV = 9.80665

/**
 * Synthetic sensor traces at 400 Hz. The phone sits in a mount with gravity on +z
 * and the car's nose along phone +y, unless a test rotates it.
 */
class Sim(
    val detector: CrashDetector = CrashDetector(),
    private val hz: Int = 400,
    var mic: Boolean = false,
    var barometer: Boolean = true,
    var gyroscope: Boolean = true,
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

    private val dtNs get() = 1_000_000_000L / hz

    val fired get() = results.filter { it.fired }
    val last get() = results.lastOrNull()

    /** Advances one sample with [linear] m/s² on top of gravity and [rate] rad/s on the gyro. */
    fun step(linear: V3 = V3.ZERO, rate: V3 = V3.ZERO, rawOverride: V3? = null) {
        tNs += dtNs
        val vib = if (speedKmh > 1) 1.0 else 0.08
        val noise = V3(0.4 * vib * sin(tNs / 1e9 * 2 * PI * 11), 0.3 * vib * sin(tNs / 1e9 * 2 * PI * 7), vib * sin(tNs / 1e9 * 2 * PI * 13))
        val a = rawOverride ?: (gravity + linear + noise)
        collect(detector.onAccel(tNs, a.x.toFloat(), a.y.toFloat(), a.z.toFloat()))
        if (gyroscope) collect(detector.onGyro(tNs, rate.x.toFloat(), rate.y.toFloat(), rate.z.toFloat()))
        if (barometer && tNs >= nextBaro) { collect(detector.onPressure(tNs, pressureHpa)); nextBaro += 40_000_000L }
        if (mic && tNs >= nextSound) {
            collect(detector.onSound(pendingSound?.copy(tNs = tNs) ?: SoundFrame(tNs, -40.0, -50.0, 0.2, 0.05)))
            pendingSound = null
            nextSound += 32_000_000L
        }
        if (gps && tNs >= nextGps) { collect(detector.onLocation(tNs, speedKmh, bearing)) }
        if (tNs >= nextGps) nextGps += 1_000_000_000L
        if (tNs >= nextTick) { collect(detector.onTick(tNs)); nextTick += 500_000_000L }
    }

    private fun collect(r: CandidateResult?) { if (r != null) results += r }

    fun hold(seconds: Double, linear: V3 = V3.ZERO) { repeat((seconds * hz).toInt()) { step(linear) } }

    /** Linear speed change; the car's acceleration shows up along +y. */
    fun ramp(seconds: Double, toKmh: Double) {
        val from = speedKmh
        val n = (seconds * hz).toInt()
        val accel = (toKmh - from) / 3.6 / seconds
        for (i in 1..n) { speedKmh = from + (toKmh - from) * i / n; step(V3(0.0, accel, 0.0)) }
    }

    /** Drive off from rest to [kmh] and cruise, so the heading axis is learnt. */
    fun driveTo(kmh: Double, cruise: Double = 12.0) { if (speedKmh == 0.0) hold(2.0); ramp(8.0, kmh); hold(cruise) }

    /** Half-sine pulse of [g] peak along [dir] (phone axes) lasting [ms]. */
    fun pulse(ms: Double, g: Double, dir: V3) {
        val n = (ms / 1000 * hz).toInt().coerceAtLeast(1)
        val u = dir.unit()
        for (i in 0 until n) step(u * (g * GRAV * sin(PI * (i + 0.5) / n)))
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
