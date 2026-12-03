package dev.sahilkashid.crashguard.trip

/** Activity Recognition's detected activity types that matter here. */
enum class Activity { IN_VEHICLE, ON_BICYCLE, ON_FOOT, WALKING, RUNNING, STILL, TILTING, UNKNOWN }

/** Everything that can start or end a trip. Times are wall-clock ms. */
sealed interface TripEvent {
    val atMs: Long

    data class AutoTrip(override val atMs: Long, val on: Boolean) : TripEvent
    data class ArEnter(override val atMs: Long) : TripEvent
    data class ArExit(override val atMs: Long) : TripEvent
    data class ArActivity(override val atMs: Long, val type: Activity, val confidence: Int) : TripEvent
    data class Speed(override val atMs: Long, val kmh: Double) : TripEvent
    data class CarBluetooth(override val atMs: Long, val connected: Boolean) : TripEvent
    data class CarMode(override val atMs: Long, val on: Boolean) : TripEvent
    data class ManualStart(override val atMs: Long) : TripEvent
    data class ManualStop(override val atMs: Long) : TripEvent
    /** Driving mode ended for any other reason (crash of the process, system stop). */
    data class ServiceStopped(override val atMs: Long) : TripEvent
    data class Tick(override val atMs: Long) : TripEvent
}

sealed interface TripAction {
    data class Start(val reason: String) : TripAction
    data class Stop(val reason: String) : TripAction
    /** Ask for a few minutes of low-power location to check the speed. */
    data class Probe(val on: Boolean) : TripAction
}

/** Every trip-detection threshold in one place. */
data class TripConfig(
    // Start.
    val startArConfidence: Int = 75,
    val pairArConfidence: Int = 50,
    val pairWindowMs: Long = 150_000,
    val probeArConfidence: Int = 30,
    val probeSpeedKmh: Double = 12.0,
    val probeMs: Long = 180_000,
    val startSpeedKmh: Double = 22.0,
    val bikeStartSpeedKmh: Double = 35.0,
    val startSpeedForMs: Long = 30_000,
    val startSpeedMaxGapMs: Long = 25_000,
    val bikeConfidence: Int = 60,
    val bikeLookbackMs: Long = 180_000,
    // Evidence of travel.
    val movingKmh: Double = 10.0,
    /** Crawling in a jam still counts as travel, unless Activity Recognition says we're on foot. */
    val crawlKmh: Double = 3.0,
    val walkRecentMs: Long = 120_000,
    val movingArConfidence: Int = 75,
    // Stop. A red light or a jam is shorter than [stationaryStopMs].
    val stationaryStopMs: Long = 240_000,
    val stationaryLinkedStopMs: Long = 600_000,
    val manualNoMoveStopMs: Long = 600_000,
    val exitConfirmMs: Long = 120_000,
    val walkConfidence: Int = 70,
    val walkStopMs: Long = 90_000,
    val unlinkStopMs: Long = 60_000,
    /** A manual stop never blocks auto-start for longer than this, whatever the evidence says. */
    val maxSnoozeMs: Long = 2 * 60 * 60_000L,
)

/** Persisted between broadcasts. -1 means "never". */
data class TripState(
    val autoTrip: Boolean = false,
    val driving: Boolean = false,
    val auto: Boolean = false,
    val startedAtMs: Long = -1,
    val movedSinceStart: Boolean = false,
    val lastMovingMs: Long = -1,
    val exitAtMs: Long = -1,
    val walkAtMs: Long = -1,
    val bikeAtMs: Long = -1,
    val vehicleHintAtMs: Long = -1,
    val carBt: Boolean = false,
    val carMode: Boolean = false,
    val unlinkAtMs: Long = -1,
    val snoozed: Boolean = false,
    /** When the manual stop that snoozed auto-start happened, or -1. */
    val snoozeAtMs: Long = -1,
    val runStartMs: Long = -1,
    val runLastMs: Long = -1,
    val probeUntilMs: Long = -1,
) {
    val carLinked: Boolean get() = carBt || carMode
}

data class TripDecision(val state: TripState, val actions: List<TripAction>)

/**
 * Trip start/stop policy. Pure: state in, state and actions out.
 *
 * With auto trip detection on, it owns Driving mode: it starts it from the fastest strong signal
 * (car Bluetooth, car mode, Activity Recognition, sustained vehicle speed) and stops it when the
 * trip is over, however Driving mode was started. It never stops while [busy] (a candidate, alert or
 * call chain). A manual stop snoozes auto-start until the current trip has ended.
 * With it off, Driving mode is purely manual.
 */
object TripEngine {
    fun reduce(s0: TripState, e: TripEvent, busy: Boolean, c: TripConfig = TripConfig()): TripDecision {
        val at = e.atMs
        var s = observe(s0, e, c)
        val actions = mutableListOf<TripAction>()

        if (e is TripEvent.AutoTrip && !e.on && s0.probeUntilMs >= 0) {
            actions += TripAction.Probe(false)
            s = s.copy(probeUntilMs = -1)
        }
        if (!s.autoTrip) return TripDecision(s, actions)

        if (s.driving) {
            if (!busy) endReason(s, at, c)?.let { reason ->
                s = s.copy(driving = false, auto = false, runStartMs = -1, runLastMs = -1)
                actions += TripAction.Stop(reason)
            }
        } else {
            if (s.snoozed && snoozeOver(s, at, c)) s = s.copy(snoozed = false, snoozeAtMs = -1)
            val start = if (s.snoozed) null else startReason(s, s0, e, c)
            if (start != null) {
                s = s.copy(
                    driving = true, auto = true, startedAtMs = at, movedSinceStart = true, lastMovingMs = at,
                    exitAtMs = -1, walkAtMs = -1, unlinkAtMs = -1, runStartMs = -1, runLastMs = -1,
                )
                actions += TripAction.Start(start)
            } else if (!s.snoozed && wantsProbe(e, c) && (s.probeUntilMs < 0 || at > s.probeUntilMs)) {
                s = s.copy(probeUntilMs = at + c.probeMs)
                actions += TripAction.Probe(true)
            }
        }
        if (s.probeUntilMs >= 0 && (s.driving || at > s.probeUntilMs || s.snoozed)) {
            s = s.copy(probeUntilMs = -1)
            actions += TripAction.Probe(false)
        }
        return TripDecision(s, actions)
    }

    /** Folds the event into the evidence. */
    private fun observe(s: TripState, e: TripEvent, c: TripConfig): TripState = when (e) {
        is TripEvent.AutoTrip -> if (e.on) s.copy(autoTrip = true) else s.copy(autoTrip = false, snoozed = false, snoozeAtMs = -1)
        is TripEvent.ArEnter -> s.copy(exitAtMs = -1, lastMovingMs = e.atMs).moved()
        is TripEvent.ArExit -> s.copy(exitAtMs = e.atMs)
        is TripEvent.ArActivity -> when (e.type) {
            Activity.IN_VEHICLE -> {
                var n = s
                if (e.confidence >= c.movingArConfidence) n = n.copy(lastMovingMs = e.atMs).moved()
                if (e.confidence >= c.pairArConfidence) n = n.copy(vehicleHintAtMs = e.atMs)
                n
            }
            Activity.ON_BICYCLE -> if (e.confidence >= c.bikeConfidence) s.copy(bikeAtMs = e.atMs) else s
            Activity.WALKING, Activity.ON_FOOT, Activity.RUNNING ->
                if (e.confidence >= c.walkConfidence) s.copy(walkAtMs = e.atMs) else s
            else -> s
        }
        is TripEvent.Speed -> {
            var n = s
            val onFoot = s.walkAtMs >= 0 && e.atMs - s.walkAtMs <= c.walkRecentMs
            if (e.kmh >= c.movingKmh || (e.kmh >= c.crawlKmh && !onFoot)) n = n.copy(lastMovingMs = e.atMs)
            if (e.kmh >= c.movingKmh) n = n.moved()
            val bike = s.bikeAtMs >= 0 && e.atMs - s.bikeAtMs <= c.bikeLookbackMs
            val threshold = if (bike) c.bikeStartSpeedKmh else c.startSpeedKmh
            n = if (e.kmh >= threshold) {
                val fresh = n.runStartMs < 0 || e.atMs - n.runLastMs > c.startSpeedMaxGapMs
                n.copy(runStartMs = if (fresh) e.atMs else n.runStartMs, runLastMs = e.atMs)
            } else {
                n.copy(runStartMs = -1, runLastMs = -1)
            }
            n
        }
        is TripEvent.CarBluetooth -> linkChange(s.copy(carBt = e.connected), s, e.atMs)
        is TripEvent.CarMode -> linkChange(s.copy(carMode = e.on), s, e.atMs)
        is TripEvent.ManualStart -> s.copy(
            driving = true, auto = false, startedAtMs = e.atMs, movedSinceStart = false, snoozed = false, snoozeAtMs = -1,
            exitAtMs = -1, walkAtMs = -1, unlinkAtMs = -1,
        )
        // Snooze only when a trip is under way. Stopping a test run at home must not block the next drive.
        is TripEvent.ManualStop -> if (s.autoTrip && inTrip(s, e.atMs, c)) {
            s.copy(driving = false, auto = false, snoozed = true, snoozeAtMs = e.atMs)
        } else {
            s.copy(driving = false, auto = false, snoozed = false, snoozeAtMs = -1)
        }
        is TripEvent.ServiceStopped -> s.copy(driving = false, auto = false)
        is TripEvent.Tick -> s
    }

    /** Recent travel evidence: we're in a trip that a manual stop can snooze. */
    fun inTrip(s: TripState, at: Long, c: TripConfig = TripConfig()): Boolean =
        s.carLinked || (s.lastMovingMs >= 0 && at - s.lastMovingMs < c.stationaryStopMs)

    /**
     * The snoozed trip is over: the usual end rules, timed from the later of the last movement and the
     * stop. A snooze saved by an earlier debug build without a time, or older than [TripConfig.maxSnoozeMs], is over.
     */
    fun snoozeOver(s: TripState, at: Long, c: TripConfig = TripConfig()): Boolean {
        if (s.snoozeAtMs < 0 || at - s.snoozeAtMs >= c.maxSnoozeMs) return true
        return endReason(s.copy(driving = false, lastMovingMs = maxOf(s.lastMovingMs, s.snoozeAtMs)), at, c) != null
    }

    private fun TripState.moved() = if (driving) copy(movedSinceStart = true) else this

    private fun linkChange(n: TripState, old: TripState, at: Long): TripState = when {
        n.carLinked -> n.copy(unlinkAtMs = -1, lastMovingMs = maxOf(n.lastMovingMs, at))
        old.carLinked -> n.copy(unlinkAtMs = at)
        else -> n
    }

    private fun startReason(s: TripState, before: TripState, e: TripEvent, c: TripConfig): String? = when (e) {
        is TripEvent.CarBluetooth -> if (e.connected) "Car Bluetooth connected" else null
        is TripEvent.CarMode -> if (e.on) "Car mode on" else null
        is TripEvent.ArEnter -> "In a vehicle"
        is TripEvent.ArActivity -> when {
            e.type != Activity.IN_VEHICLE -> null
            e.confidence >= c.startArConfidence -> "In a vehicle (${e.confidence}%)"
            e.confidence >= c.pairArConfidence && before.vehicleHintAtMs >= 0 && e.atMs - before.vehicleHintAtMs <= c.pairWindowMs ->
                "In a vehicle (twice, ${e.confidence}%)"
            else -> null
        }
        is TripEvent.Speed ->
            if (s.runStartMs >= 0 && s.runLastMs - s.runStartMs >= c.startSpeedForMs) "Moving at ${e.kmh.toInt()} km/h" else null
        else -> null
    }

    private fun wantsProbe(e: TripEvent, c: TripConfig): Boolean = when (e) {
        is TripEvent.ArActivity -> e.type == Activity.IN_VEHICLE && e.confidence >= c.probeArConfidence
        is TripEvent.Speed -> e.kmh >= c.probeSpeedKmh
        else -> false
    }

    /** Why the trip is over, or null if it may still be going. */
    fun endReason(s: TripState, at: Long, c: TripConfig = TripConfig()): String? {
        val ref = maxOf(s.lastMovingMs, if (s.driving) s.startedAtMs else -1)
        if (ref < 0) return null
        val idle = at - ref
        if (!s.carLinked) {
            // A confirmed exit: Activity Recognition saw us leave the vehicle and then walk, or stay put.
            if (s.exitAtMs >= ref) {
                if (s.walkAtMs >= s.exitAtMs) return "Left the vehicle"
                if (at - s.exitAtMs >= c.exitConfirmMs) return "Left the vehicle"
            }
            if (s.walkAtMs > ref && idle >= c.walkStopMs) return "Walking"
            if (s.unlinkAtMs >= 0 && at - maxOf(s.unlinkAtMs, ref) >= c.unlinkStopMs) return "Car disconnected"
        }
        val grace = when {
            s.carLinked -> c.stationaryLinkedStopMs
            s.driving && !s.movedSinceStart -> c.manualNoMoveStopMs
            else -> c.stationaryStopMs
        }
        if (idle >= grace) return "Stopped for ${grace / 60_000} min"
        return null
    }
}
