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
    /** 50 Hz still resolves the roll/pitch of a rollover; the gyro is the hungriest of the three sensors. */
    const val GYRO_WATCH_HZ = 50
    const val GYRO_MIN_HZ = 50
    /** Pressure is only a corroborating spike over seconds. */
    const val BARO_WATCH_HZ = 10
    const val BARO_MIN_HZ = 10

    /** The CPU sleeps this long between sensor batches. */
    /** While driving the hub holds samples this long, halving CPU wake-ups; a jolt still flushes at once into the burst. */
    const val TARGET_LATENCY_MS = 4_000
    /** Plugged in, power doesn't matter: the earlier, quicker settings. */
    const val CHARGING_LATENCY_MS = 2_000
    const val CHARGING_GYRO_HZ = 100
    const val CHARGING_BARO_HZ = 25
    const val MIN_LATENCY_MS = 500
    /** Use at most this share of a FIFO, so a late wake-up doesn't overflow it. */
    const val FIFO_SHARE = 0.8

    /** Stay at full rate this long after a candidate is decided. */
    const val BURST_HOLD_MS = 5_000L
    /** Short wake lock while a candidate is open, renewed while it stays open. */
    const val CANDIDATE_WAKE_MS = 30_000L

    /**
     * Location pauses once the phone has been still this long (no IMU motion, and GPS near zero or
     * no fix at all) while Driving mode is on. It used to need Activity Recognition to say STILL too,
     * which never comes indoors, so a parked phone kept high-accuracy GPS running every 2 s.
     */
    const val LOCATION_PAUSE_AFTER_STILL_MS = 60_000L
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
    fun watch(caps: SensorCaps, desiredHz: Int, minHz: Int, sharedFifoSensors: Int = 3, targetLatencyMs: Int = PowerConfig.TARGET_LATENCY_MS): SensorRate {
        val maxHz = if (caps.minDelayUs > 0) 1_000_000 / caps.minDelayUs else desiredHz
        val top = minOf(desiredHz, maxHz).coerceAtLeast(1)
        val floor = minOf(minHz, top)
        val fifo = if (caps.fifoReserved > 0) caps.fifoReserved else caps.fifoMax / sharedFifoSensors.coerceAtLeast(1)
        if (fifo <= 0) return SensorRate(top, 0)
        fun fitMs(hz: Int) = (fifo * PowerConfig.FIFO_SHARE / hz * 1000).toInt()
        var hz = top
        while (true) {
            if (fitMs(hz) >= targetLatencyMs) return SensorRate(hz, targetLatencyMs)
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

enum class LocationTier(val intervalMs: Long, val label: String, val highAccuracy: Boolean = true) {
    BURST(1_000, "every 1 s · after a jolt"),
    CHANGING(2_000, "every 2 s · speed changing"),
    CRUISE(5_000, "every 5 s · cruising"),
    /** Stopped but the phone is being moved (in hand, walking): Wi-Fi/cell location is enough. */
    LOW_POWER(2_000, "every 2 s · low power, stopped", highAccuracy = false),
    /** Stopped and still: no location at all until the accelerometer feels motion. */
    PAUSED(0, "paused · phone still", highAccuracy = false),
}

/** Vehicle ↔ idle while Driving mode is on. */
enum class DriveStage(val label: String) {
    VEHICLE("Vehicle · full detection"),
    IDLE("Idle · phone still, sensors batched longer, location paused"),
}

object LocationPlan {
    /**
     * [recentKmh] is newest last. [stillForMs] is how long the accelerometer has shown no motion;
     * [imuMoving] is true when it shows motion.
     */
    fun tier(recentKmh: List<Double>, burst: Boolean, stillForMs: Long = 0, imuMoving: Boolean = false): LocationTier {
        if (burst) return LocationTier.BURST
        val last = recentKmh.lastOrNull()
        val nearZero = last == null || last <= PowerConfig.STOPPED_KMH
        if (!imuMoving && nearZero && stillForMs >= PowerConfig.LOCATION_PAUSE_AFTER_STILL_MS) return LocationTier.PAUSED
        if (recentKmh.size < 2) return LocationTier.CHANGING
        val prev = recentKmh[recentKmh.size - 2]
        return when {
            abs(last!! - prev) >= PowerConfig.SPEED_CHANGE_KMH -> LocationTier.CHANGING
            last <= PowerConfig.STOPPED_KMH -> LocationTier.LOW_POWER
            else -> LocationTier.CRUISE
        }
    }

    fun stage(tier: LocationTier): DriveStage = if (tier == LocationTier.PAUSED) DriveStage.IDLE else DriveStage.VEHICLE
}

/**
 * Idle sensor batching. While the phone is still, nothing needs a quick look at the sensors, so the
 * hub may hold samples up to [IDLE_LATENCY_MS]; the CPU wakes a quarter as often. Any motion, or a
 * candidate, goes back to the watch latency at once (the accelerometer's batch wakes the CPU).
 */
object IdlePlan {
    const val IDLE_LATENCY_MS = 8_000
    /** Motion must be absent this long before idle batching starts. */
    const val IDLE_AFTER_STILL_MS = 30_000L

    fun idle(stillForMs: Long, imuMoving: Boolean, busy: Boolean) = !busy && !imuMoving && stillForMs >= IDLE_AFTER_STILL_MS

    /** Latency for [rate] while idle: as long as the FIFO holds at this rate, capped at [IDLE_LATENCY_MS]. */
    fun latencyMs(caps: SensorCaps, rate: SensorRate, sharedFifoSensors: Int = 3): Int {
        val fifo = if (caps.fifoReserved > 0) caps.fifoReserved else caps.fifoMax / sharedFifoSensors.coerceAtLeast(1)
        if (fifo <= 0 || !rate.batched) return rate.latencyMs
        val fit = (fifo * PowerConfig.FIFO_SHARE / rate.hz * 1000).toInt()
        return maxOf(rate.latencyMs, minOf(IDLE_LATENCY_MS, fit))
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
    val stage: DriveStage? = null,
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
            stage?.label,
            if (burst) "Burst · full rate while a jolt is checked" else m.label,
            sensors,
            location?.let { "Location ${it.label}" },
            if (mic) "Mic on · uses more battery" else "Mic off",
        )
    }
}
