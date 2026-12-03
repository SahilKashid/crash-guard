package dev.sahilkashid.crashguard.power

import kotlin.math.abs

/** What a sensor offers for batching. From Sensor.getFifo*EventCount, getMinDelay and isWakeUpSensor. */
data class SensorCaps(val fifoReserved: Int, val fifoMax: Int, val minDelayUs: Int, val wakeUp: Boolean)

/** A registration: sampling period and max report latency (0 = deliver at once, no batching). */
data class SensorRate(val hz: Int, val latencyMs: Int) {
    val periodUs: Int get() = 1_000_000 / hz
    val latencyUs: Int get() = latencyMs * 1_000
    val batched: Boolean get() = latencyMs > 0
}

/** Every battery knob in one place. */
object PowerConfig {
    /** Watch rates. 200 Hz still resolves a 30 ms crash pulse with 6+ samples; tests run the scenarios at these rates. */
    const val ACCEL_WATCH_HZ = 200
    const val ACCEL_MIN_HZ = 100
    const val GYRO_WATCH_HZ = 100
    const val GYRO_MIN_HZ = 50
    const val BARO_WATCH_HZ = 25
    const val BARO_MIN_HZ = 10

    /** The CPU sleeps this long between sensor batches. */
    const val TARGET_LATENCY_MS = 2_000
    const val MIN_LATENCY_MS = 500
    /** Use at most this share of a FIFO, so a late wake-up doesn't overflow it. */
    const val FIFO_SHARE = 0.8

    /** Stay at full rate this long after a candidate is decided. */
    const val BURST_HOLD_MS = 5_000L
    /** Short wake lock while a candidate is open, renewed while it stays open. */
    const val CANDIDATE_WAKE_MS = 30_000L

    /** Location pauses after the phone has been still (AR STILL, ~0 km/h, no IMU motion) this long. */
    const val LOCATION_PAUSE_AFTER_STILL_MS = 120_000L
    const val IMU_MOVING_STD_G = 0.05
    const val SPEED_CHANGE_KMH = 4.0
    const val STOPPED_KMH = 3.0
}

enum class PowerMode(val label: String, val holdsCpu: Boolean) {
    HUB("Sensor hub batching · CPU sleeps between batches", false),
    BATCHED_AWAKE("Batched · CPU kept awake (no wake-up accelerometer)", true),
    STREAMING("Streaming · CPU kept awake (no sensor FIFO)", true),
}

object SensorPlanner {
    /**
     * Picks the fastest rate between [minHz] and [desiredHz] whose batch of [PowerConfig.TARGET_LATENCY_MS]
     * fits the FIFO. If none fits, keeps the lowest allowed rate with the longest batch that fits,
     * or streams unbatched when there is no FIFO. Never goes below [minHz]: an under-sampled crash
     * pulse would weaken detection, so batches get shorter instead.
     */
    fun watch(caps: SensorCaps, desiredHz: Int, minHz: Int, sharedFifoSensors: Int = 3): SensorRate {
        val maxHz = if (caps.minDelayUs > 0) 1_000_000 / caps.minDelayUs else desiredHz
        val top = minOf(desiredHz, maxHz).coerceAtLeast(1)
        val floor = minOf(minHz, top)
        val fifo = if (caps.fifoReserved > 0) caps.fifoReserved else caps.fifoMax / sharedFifoSensors.coerceAtLeast(1)
        if (fifo <= 0) return SensorRate(top, 0)
        fun fitMs(hz: Int) = (fifo * PowerConfig.FIFO_SHARE / hz * 1000).toInt()
        var hz = top
        while (true) {
            if (fitMs(hz) >= PowerConfig.TARGET_LATENCY_MS) return SensorRate(hz, PowerConfig.TARGET_LATENCY_MS)
            if (hz / 2 < floor) break
            hz /= 2
        }
        val fit = fitMs(hz)
        return if (fit >= PowerConfig.MIN_LATENCY_MS) SensorRate(hz, fit) else SensorRate(hz, 0)
    }

    fun mode(accel: SensorRate, accelWakeUp: Boolean): PowerMode = when {
        accel.batched && accelWakeUp -> PowerMode.HUB
        accel.batched -> PowerMode.BATCHED_AWAKE
        else -> PowerMode.STREAMING
    }
}

/** Watch ↔ burst. Burst = fastest rate, no batching, short wake lock; held a little after the candidate. */
class BurstController(private val holdMs: Long = PowerConfig.BURST_HOLD_MS) {
    enum class Change { ENTER, EXIT }

    var burst = false
        private set
    private var calmSinceMs = -1L

    fun update(nowMs: Long, busy: Boolean): Change? {
        if (busy) {
            calmSinceMs = -1L
            if (!burst) { burst = true; return Change.ENTER }
            return null
        }
        if (!burst) return null
        if (calmSinceMs < 0) calmSinceMs = nowMs
        if (nowMs - calmSinceMs >= holdMs) {
            burst = false
            calmSinceMs = -1L
            return Change.EXIT
        }
        return null
    }
}

enum class LocationTier(val intervalMs: Long, val label: String) {
    BURST(1_000, "every 1 s · after a jolt"),
    CHANGING(2_000, "every 2 s · speed changing"),
    CRUISE(5_000, "every 5 s · cruising"),
    STOPPED(2_000, "every 2 s · stopped, ready to move off"),
    PAUSED(0, "paused · phone still"),
}

object LocationPlan {
    /**
     * [recentKmh] is newest last. [stillForMs] is how long Activity Recognition has said STILL while the
     * speed stayed near zero; [imuMoving] is true when the accelerometer shows motion.
     */
    fun tier(recentKmh: List<Double>, burst: Boolean, stillForMs: Long = 0, imuMoving: Boolean = false): LocationTier {
        if (burst) return LocationTier.BURST
        val last = recentKmh.lastOrNull()
        if (!imuMoving && stillForMs >= PowerConfig.LOCATION_PAUSE_AFTER_STILL_MS && (last == null || last <= PowerConfig.STOPPED_KMH)) {
            return LocationTier.PAUSED
        }
        if (recentKmh.size < 2) return LocationTier.CHANGING
        val prev = recentKmh[recentKmh.size - 2]
        return when {
            abs(last!! - prev) >= PowerConfig.SPEED_CHANGE_KMH -> LocationTier.CHANGING
            last <= PowerConfig.STOPPED_KMH -> LocationTier.STOPPED
            else -> LocationTier.CRUISE
        }
    }
}

/** What Settings shows. */
data class PowerStatus(
    val mode: PowerMode? = null,
    val accelHz: Int = 0,
    val gyroHz: Int = 0,
    val baroHz: Int = 0,
    val batchMs: Int = 0,
    val burst: Boolean = false,
    val location: LocationTier? = null,
    val mic: Boolean = false,
) {
    fun lines(): List<String> {
        val m = mode ?: return listOf("Driving mode off")
        val sensors = buildString {
            append("Accel $accelHz Hz")
            if (gyroHz > 0) append(" · gyro $gyroHz Hz")
            if (baroHz > 0) append(" · baro $baroHz Hz")
            append(if (batchMs > 0) " · ${"%.1f".format(java.util.Locale.US, batchMs / 1000.0)} s batches" else " · unbatched")
        }
        return listOfNotNull(
            if (burst) "Burst · full rate while a jolt is checked" else m.label,
            sensors,
            location?.let { "Location ${it.label}" },
            if (mic) "Mic on · uses more battery" else "Mic off",
        )
    }
}
