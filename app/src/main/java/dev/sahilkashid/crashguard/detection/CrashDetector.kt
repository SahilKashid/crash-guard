package dev.sahilkashid.crashguard.detection

import kotlin.math.max

data class DetectorConfig(
    val impactG: Double = CrashThresholds.IMPACT_G,
    val impactGWithSound: Double = CrashThresholds.IMPACT_G_WITH_SOUND,
    val loudSoundDbfs: Double = CrashThresholds.LOUD_SOUND_DBFS,
    val soundPairingWindowMs: Long = CrashThresholds.SOUND_PAIRING_WINDOW_MS,
    val preImpactMinSpeedKmh: Double = CrashThresholds.PRE_IMPACT_MIN_SPEED_KMH,
    val preImpactLookbackMs: Long = CrashThresholds.PRE_IMPACT_LOOKBACK_MS,
    val stoppedSpeedKmh: Double = CrashThresholds.STOPPED_SPEED_KMH,
    val speedDropWindowMs: Long = CrashThresholds.SPEED_DROP_WINDOW_MS,
    val stationaryConfirmMs: Long = CrashThresholds.STATIONARY_CONFIRM_MS,
)

/** What the detector saw when it decided a crash is likely. */
data class CrashEvent(
    val impactAtMs: Long,
    val peakG: Double,
    val speedBeforeKmh: Double,
    val loudSound: Boolean,
    val confirmedAtMs: Long,
)

sealed interface DetectorPhase {
    /** Watching. */
    data object Idle : DetectorPhase

    /** Big impact while moving; waiting for the speed to collapse. */
    data class Impact(
        val atMs: Long,
        val peakG: Double,
        val speedBeforeKmh: Double,
        val loudSound: Boolean,
    ) : DetectorPhase

    /** Impact then stop; waiting to see the phone stay stationary. */
    data class Stopped(val impact: Impact, val stoppedAtMs: Long) : DetectorPhase

    /** Fired. Ignores input until [CrashDetector.reset]. */
    data class Fired(val event: CrashEvent) : DetectorPhase
}

/**
 * Pure fusion state machine. Feed it sensor samples on one clock; it returns a
 * [CrashEvent] exactly once per suspected crash.
 *
 * A crash needs all of:
 *  1. an impact spike (>= impactG, or >= impactGWithSound next to a loud bang),
 *  2. speed >= preImpactMinSpeedKmh within the lookback before the impact,
 *  3. speed falling to <= stoppedSpeedKmh within speedDropWindowMs after it,
 *  4. no movement above stoppedSpeedKmh for stationaryConfirmMs after the stop.
 *
 * A dropped phone fails (2) when parked and (3) while driving; hard braking
 * fails (1); an impact followed by driving on fails (4).
 */
class CrashDetector(config: DetectorConfig = DetectorConfig()) {
    var config: DetectorConfig = config
        private set

    var phase: DetectorPhase = DetectorPhase.Idle
        private set

    private val speeds = ArrayDeque<Pair<Long, Double>>()
    private var lastLoudSoundAtMs: Long? = null
    private var lastNearImpact: Pair<Long, Double>? = null

    fun updateConfig(newConfig: DetectorConfig) {
        config = newConfig
    }

    fun reset() {
        phase = DetectorPhase.Idle
        lastLoudSoundAtMs = null
        lastNearImpact = null
    }

    fun onAcceleration(atMs: Long, linearG: Double): CrashEvent? {
        when (val current = phase) {
            is DetectorPhase.Fired -> return null
            is DetectorPhase.Impact -> {
                if (linearG > current.peakG) phase = current.copy(peakG = linearG)
                return null
            }
            is DetectorPhase.Stopped -> return null
            DetectorPhase.Idle -> Unit
        }
        if (linearG >= config.impactGWithSound) lastNearImpact = atMs to linearG
        val soundNearby = lastLoudSoundAtMs?.let { atMs - it in 0..config.soundPairingWindowMs } == true
        val bar = if (soundNearby) config.impactGWithSound else config.impactG
        if (linearG >= bar) startImpact(atMs, linearG, soundNearby)
        return null
    }

    fun onSound(atMs: Long, peakDbfs: Double): CrashEvent? {
        if (peakDbfs < config.loudSoundDbfs) return null
        lastLoudSoundAtMs = atMs
        when (val current = phase) {
            is DetectorPhase.Impact -> {
                if (atMs - current.atMs <= config.soundPairingWindowMs) {
                    phase = current.copy(loudSound = true)
                }
            }
            DetectorPhase.Idle -> {
                // The bang can reach the mic just after the jolt reaches the accelerometer.
                val near = lastNearImpact
                if (near != null && atMs - near.first in 0..config.soundPairingWindowMs) {
                    startImpact(near.first, near.second, loudSound = true)
                }
            }
            else -> Unit
        }
        return null
    }

    fun onSpeed(atMs: Long, speedKmh: Double): CrashEvent? {
        speeds.addLast(atMs to speedKmh)
        pruneSpeeds(atMs)
        return when (val current = phase) {
            DetectorPhase.Idle, is DetectorPhase.Fired -> null
            is DetectorPhase.Impact -> {
                if (atMs - current.atMs > config.speedDropWindowMs) {
                    phase = DetectorPhase.Idle // kept driving: a dropped phone or a pothole
                } else if (speedKmh <= config.stoppedSpeedKmh) {
                    phase = DetectorPhase.Stopped(current, atMs)
                    return confirmIfDue(atMs)
                }
                null
            }
            is DetectorPhase.Stopped -> {
                if (speedKmh > config.stoppedSpeedKmh) {
                    phase = DetectorPhase.Idle // moving again
                    null
                } else {
                    confirmIfDue(atMs)
                }
            }
        }
    }

    /** Call about once a second so timeouts and confirmation fire without new GPS fixes. */
    fun onTick(atMs: Long): CrashEvent? {
        return when (val current = phase) {
            is DetectorPhase.Impact -> {
                if (atMs - current.atMs > config.speedDropWindowMs) phase = DetectorPhase.Idle
                null
            }
            is DetectorPhase.Stopped -> confirmIfDue(atMs)
            else -> null
        }
    }

    private fun startImpact(atMs: Long, g: Double, loudSound: Boolean) {
        val before = maxSpeedBetween(atMs - config.preImpactLookbackMs, atMs) ?: return
        if (before < config.preImpactMinSpeedKmh) return
        phase = DetectorPhase.Impact(atMs, g, before, loudSound)
    }

    private fun confirmIfDue(atMs: Long): CrashEvent? {
        val stopped = phase as? DetectorPhase.Stopped ?: return null
        if (atMs - stopped.stoppedAtMs < config.stationaryConfirmMs) return null
        val impact = stopped.impact
        val event = CrashEvent(
            impactAtMs = impact.atMs,
            peakG = impact.peakG,
            speedBeforeKmh = impact.speedBeforeKmh,
            loudSound = impact.loudSound,
            confirmedAtMs = atMs,
        )
        phase = DetectorPhase.Fired(event)
        return event
    }

    private fun maxSpeedBetween(fromMs: Long, toMs: Long): Double? {
        var best: Double? = null
        for ((t, v) in speeds) {
            if (t in fromMs..toMs) best = max(best ?: v, v)
        }
        return best
    }

    private fun pruneSpeeds(nowMs: Long) {
        val keep = config.preImpactLookbackMs + config.speedDropWindowMs + config.stationaryConfirmMs
        while (speeds.isNotEmpty() && nowMs - speeds.first().first > keep) speeds.removeFirst()
    }
}
