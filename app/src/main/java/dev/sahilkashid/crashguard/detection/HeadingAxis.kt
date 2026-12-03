package dev.sahilkashid.crashguard.detection

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

/** Small 3-vector helpers. */
data class V3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Double) = V3(x * s, y * s, z * s)
    infix fun dot(o: V3) = x * o.x + y * o.y + z * o.z
    val norm: Double get() = sqrt(this dot this)
    fun unit(): V3 = if (norm == 0.0) this else this * (1.0 / norm)

    /** Component perpendicular to the unit vector [n]. */
    fun rejectFrom(n: V3): V3 = this - n * (this dot n)

    fun angleDeg(o: V3): Double {
        val d = norm * o.norm
        if (d == 0.0) return 0.0
        return Math.toDegrees(acos(((this dot o) / d).coerceIn(-1.0, 1.0)))
    }

    companion object { val ZERO = V3(0.0, 0.0, 0.0) }
}

/**
 * Learns which way the car's nose points in phone coordinates, so an impact can be
 * called frontal, rear or side. While the car speeds up or brakes (from GPS), the
 * horizontal acceleration the phone feels lies along the car's long axis.
 * Resets when the phone is re-mounted (gravity direction moves).
 */
class HeadingAxis(
    private val minAccelMs2: Double = 1.2,
    private val alpha: Double = 0.3,
    private val remountDeg: Double = 20.0,
    private val minUpdates: Int = 3,
) {
    private var forward = V3.ZERO
    private var gravity: V3? = null
    var updates = 0
        private set

    /**
     * [longitudinalMs2] is the GPS speed change rate (m/s², + when speeding up).
     * [horizontalAccel] is the mean linear acceleration over the same interval, m/s².
     */
    fun observe(gravityNow: V3, horizontalAccel: V3, longitudinalMs2: Double) {
        val g = gravity
        if (g == null || g.angleDeg(gravityNow) > remountDeg) {
            forward = V3.ZERO; updates = 0; gravity = gravityNow
        }
        if (abs(longitudinalMs2) < minAccelMs2) return
        val h = horizontalAccel.rejectFrom(gravityNow.unit())
        if (h.norm < 0.5) return
        val sample = h.unit() * (if (longitudinalMs2 > 0) 1.0 else -1.0)
        forward = if (updates == 0) sample else (forward * (1 - alpha) + sample * alpha)
        updates++
    }

    /** Unit forward axis, or null until it is confident. */
    fun axis(): V3? = if (updates >= minUpdates && forward.norm >= 0.6) forward.unit() else null

    /** |sin| of the angle between the impact's horizontal direction and the long axis, or null. */
    fun lateralness(impact: V3, gravityNow: V3): Double? {
        val f = axis() ?: return null
        val h = impact.rejectFrom(gravityNow.unit())
        if (h.norm == 0.0) return null
        val c = abs((h.unit() dot f))
        return sqrt((1 - c * c).coerceAtLeast(0.0))
    }

    /** Which side of the car the impact came from, in words. */
    fun direction(impact: V3, gravityNow: V3): String {
        val f = axis() ?: return "unknown"
        val h = impact.rejectFrom(gravityNow.unit())
        if (h.norm == 0.0) return "vertical"
        val c = h.unit() dot f
        return when {
            abs(c) < 0.5 -> "side"
            // The phone feels the car being pushed: a frontal hit decelerates (points backward).
            c < 0 -> "front"
            else -> "rear"
        }
    }
}
