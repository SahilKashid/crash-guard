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
    /**
     * A location fix's speed. [accuracyM] and [speedAccKmh] say how much to trust it (null = unknown).
     * [window] is the verified recent travel from accurate fixes, when there is one (idle fixes only).
     */
    data class Speed(
        override val atMs: Long,
        val kmh: Double,
        val accuracyM: Float? = null,
        val speedAccKmh: Double? = null,
        val window: SpeedWindow? = null,
    ) : TripEvent
    /** The step detector counted [count] steps, the last at [atMs]. */
    data class Steps(override val atMs: Long, val count: Int) : TripEvent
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
    // Start. Activity Recognition alone never starts a trip: it must be strong AND agree with GPS speed.
    val startArConfidence: Int = 85,
    val pairArConfidence: Int = 50,
    /** Or IN_VEHICLE in consecutive updates spanning this long. */
    val arSustainMs: Long = 60_000,
    /** Max gap between two updates of one sustained run. */
    val arRunGapMs: Long = 75_000,
    /** How long a strong AR reading waits for the speed to agree. */
    val arFreshMs: Long = 120_000,
    /** Speed that, with strong AR, confirms a vehicle. */
    val arSpeedKmh: Double = 15.0,
    val arSpeedDistanceM: Double = 120.0,
    val arSpeedSpanMs: Long = 20_000,
    val pairWindowMs: Long = 150_000,
    val probeArConfidence: Int = 30,
    val probeSpeedKmh: Double = 12.0,
    val probeMs: Long = 180_000,
    val probeCooldownMs: Long = 300_000,
    val startSpeedKmh: Double = 22.0,
    val bikeStartSpeedKmh: Double = 35.0,
    val startSpeedForMs: Long = 30_000,
    val startSpeedMaxGapMs: Long = 25_000,
    /** The speed window must also cover this much ground. */
    val startDistanceM: Double = 200.0,
    /** Straight-line distance at least this share of median speed × time (allows for bends). */
    val distanceConsistency: Double = 0.6,
    /** A speed window older than this no longer counts. */
    val windowFreshMs: Long = 45_000,
    /** Walking, on foot or running seen this recently (any confidence at or above [footConfidence]), or steps… */
    val footRecentMs: Long = 120_000,
    val footConfidence: Int = 50,
    val stepsRecentMs: Long = 60_000,
    /** …and only a sustained speed this fast can start a trip. */
    val footVetoKmh: Double = 30.0,
    /** A step batch smaller than this is a shuffle, not walking. */
    val minSteps: Int = 6,
    val bikeConfidence: Int = 60,
    val bikeLookbackMs: Long = 180_000,
    // Evidence of travel. Fixes worse than these say nothing (indoor GPS wanders at 3–10 km/h).
    val crawlMaxAccuracyM: Float = 20f,
    val movingMaxAccuracyM: Float = 50f,
    val crawlMaxSpeedAccKmh: Double = 4.0,
    val movingKmh: Double = 10.0,
    /** While on foot (AR or steps), only this speed counts as travel: running for a bus reaches 15–20 km/h. */
    val onFootMovingKmh: Double = 25.0,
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
    /** Steps after the vehicle stopped: you got out. */
    val stepsStopMs: Long = 60_000,
    /** AR says still (or walking) since the stop, and nothing hints at a vehicle: you're home. */
    val stillConfidence: Int = 60,
    val stillStopMs: Long = 120_000,
    /** An IN_VEHICLE reading this strong after the stop (engine idling at a light) blocks the still rule. */
    val vehicleSeenConfidence: Int = 25,
    val unlinkStopMs: Long = 45_000,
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
    /** When the last speed check started. */
    val probeAtMs: Long = -1,
    val stepsAtMs: Long = -1,
    /** Last walking/on foot/running reading at [TripConfig.footConfidence] or more (start veto). */
    val footAtMs: Long = -1,
    val stillAtMs: Long = -1,
    /** Last IN_VEHICLE reading at [TripConfig.vehicleSeenConfidence] or more. */
    val vehicleSeenAtMs: Long = -1,
    /** Last IN_VEHICLE reading at [TripConfig.startArConfidence] or more. */
    val arStrongAtMs: Long = -1,
    /** Consecutive IN_VEHICLE updates (≥ [TripConfig.pairArConfidence]): first and last. */
    val arRunStartMs: Long = -1,
    val arRunLastMs: Long = -1,
    /** The latest verified [SpeedWindow], flattened. */
    val windowAtMs: Long = -1,
    val windowKmh: Double = 0.0,
    val windowM: Double = 0.0,
    val windowSpanMs: Long = 0,
) {
    val carLinked: Boolean get() = carBt || carMode
}

/** [note]: why a possible start was held back, for the trip log. */
data class TripDecision(val state: TripState, val actions: List<TripAction>, val note: String? = null)

/**
 * Travel over the last ~30 s from accurate fixes only: the median speed (one spike can't move it)
 * and the straight-line distance covered (GPS wandering round a spot covers none).
 */
data class SpeedWindow(val medianKmh: Double, val distanceM: Double, val spanMs: Long, val fixes: Int)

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
        var note: String? = null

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
            val (start, why) = if (s.snoozed) null to null else startReason(s, e, c)
            note = why
            if (start != null) {
                s = s.copy(
                    driving = true, auto = true, startedAtMs = at, movedSinceStart = true, lastMovingMs = at,
                    exitAtMs = -1, walkAtMs = -1, unlinkAtMs = -1, runStartMs = -1, runLastMs = -1,
                    stepsAtMs = -1, stillAtMs = -1,
                )
                actions += TripAction.Start(start)
            } else if (!s.snoozed && wantsProbe(e, c) && (s.probeUntilMs < 0 || at > s.probeUntilMs) && probeAllowed(s, e, c)) {
                s = s.copy(probeUntilMs = at + c.probeMs, probeAtMs = at)
                actions += TripAction.Probe(true)
            }
        }
        if (s.probeUntilMs >= 0 && (s.driving || at > s.probeUntilMs || s.snoozed)) {
            s = s.copy(probeUntilMs = -1)
            actions += TripAction.Probe(false)
        }
        return TripDecision(s, actions, note)
    }

    /** Folds the event into the evidence. */
    private fun observe(s: TripState, e: TripEvent, c: TripConfig): TripState = when (e) {
        is TripEvent.AutoTrip -> if (e.on) s.copy(autoTrip = true) else s.copy(autoTrip = false, snoozed = false, snoozeAtMs = -1)
        // A transition into a vehicle is one more vehicle reading (Play services' own threshold), not a start.
        is TripEvent.ArEnter -> arVehicle(s.copy(exitAtMs = -1, lastMovingMs = e.atMs).moved(), e.atMs, c.movingArConfidence, c)
        is TripEvent.ArExit -> s.copy(exitAtMs = e.atMs, arRunStartMs = -1, arRunLastMs = -1)
        is TripEvent.ArActivity -> when (e.type) {
            Activity.IN_VEHICLE -> {
                var n = s
                if (e.confidence >= c.movingArConfidence) n = n.copy(lastMovingMs = e.atMs).moved()
                if (e.confidence >= c.pairArConfidence) n = n.copy(vehicleHintAtMs = e.atMs)
                arVehicle(n, e.atMs, e.confidence, c)
            }
            Activity.ON_BICYCLE -> brokenRun(if (e.confidence >= c.bikeConfidence) s.copy(bikeAtMs = e.atMs) else s)
            Activity.WALKING, Activity.ON_FOOT, Activity.RUNNING ->
                brokenRun(
                    s.copy(
                        footAtMs = if (e.confidence >= c.footConfidence) e.atMs else s.footAtMs,
                        walkAtMs = if (e.confidence >= c.walkConfidence) e.atMs else s.walkAtMs,
                    ),
                )
            Activity.STILL -> brokenRun(if (e.confidence >= c.stillConfidence) s.copy(stillAtMs = e.atMs) else s)
            else -> s
        }
        is TripEvent.Speed -> {
            var n = s
            // Crawling counts as travel, unless you're on foot: AR says walking, or steps.
            val onFoot = (s.walkAtMs >= 0 && e.atMs - s.walkAtMs <= c.walkRecentMs) ||
                (s.stepsAtMs >= 0 && e.atMs - s.stepsAtMs <= c.stepsRecentMs)
            val goodForCrawl = (e.accuracyM == null || e.accuracyM <= c.crawlMaxAccuracyM) &&
                (e.speedAccKmh == null || e.speedAccKmh <= c.crawlMaxSpeedAccKmh)
            val goodForMoving = (e.accuracyM == null || e.accuracyM <= c.movingMaxAccuracyM) &&
                (e.speedAccKmh == null || e.speedAccKmh <= e.kmh / 2)
            val moving = e.kmh >= c.movingKmh && goodForMoving && (!onFoot || e.kmh >= c.onFootMovingKmh)
            if (moving || (e.kmh >= c.crawlKmh && goodForCrawl && !onFoot)) n = n.copy(lastMovingMs = e.atMs)
            if (moving) n = n.moved()
            e.window?.let { w -> n = n.copy(windowAtMs = e.atMs, windowKmh = w.medianKmh, windowM = w.distanceM, windowSpanMs = w.spanMs) }
            n
        }
        is TripEvent.Steps -> if (e.count >= c.minSteps) s.copy(stepsAtMs = maxOf(s.stepsAtMs, e.atMs)) else s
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

    private fun arVehicle(s: TripState, at: Long, confidence: Int, c: TripConfig): TripState {
        var n = s
        if (confidence >= c.vehicleSeenConfidence) n = n.copy(vehicleSeenAtMs = at)
        if (confidence >= c.startArConfidence) n = n.copy(arStrongAtMs = at)
        if (confidence >= c.pairArConfidence) {
            val fresh = n.arRunStartMs < 0 || at - n.arRunLastMs > c.arRunGapMs
            n = n.copy(arRunStartMs = if (fresh) at else n.arRunStartMs, arRunLastMs = at)
        }
        return n
    }

    /** Any other activity on top ends a sustained IN_VEHICLE run. */
    private fun brokenRun(s: TripState) = s.copy(arRunStartMs = -1, arRunLastMs = -1)

    /** On foot lately: Activity Recognition said walking/on foot/running, or the step detector counted steps. */
    private fun footRecent(s: TripState, at: Long, c: TripConfig, arMs: Long = c.footRecentMs) =
        (maxOf(s.walkAtMs, s.footAtMs) >= 0 && at - maxOf(s.walkAtMs, s.footAtMs) <= arMs) || (s.stepsAtMs >= 0 && at - s.stepsAtMs <= c.stepsRecentMs)

    /** Activity Recognition is sure enough: one ≥85% reading, or IN_VEHICLE across updates spanning a minute. */
    private fun arStrong(s: TripState, at: Long, c: TripConfig): String? = when {
        s.arStrongAtMs >= 0 && at - s.arStrongAtMs <= c.arFreshMs -> "AR in a vehicle"
        s.arRunStartMs >= 0 && s.arRunLastMs - s.arRunStartMs >= c.arSustainMs && at - s.arRunLastMs <= c.arFreshMs ->
            "AR in a vehicle for ${(s.arRunLastMs - s.arRunStartMs) / 1000} s"
        else -> null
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

    /**
     * Whether to start, and if not, why a likely start was held back (for the log).
     * Car Bluetooth (only the car you picked) and car mode start at once. Otherwise GPS must show
     * travel: a median of 22 km/h over 30 s covering 200 m, or a strong AR reading plus 15 km/h.
     * Walking, on foot, running or steps in the last minute or two raise that to 30 km/h sustained.
     */
    private fun startReason(s: TripState, e: TripEvent, c: TripConfig): Pair<String?, String?> {
        when (e) {
            is TripEvent.CarBluetooth -> return (if (e.connected) "Car Bluetooth connected" else null) to null
            is TripEvent.CarMode -> return (if (e.on) "Car mode on" else null) to null
            is TripEvent.ArEnter, is TripEvent.ArActivity, is TripEvent.Speed -> Unit
            else -> return null to null
        }
        val at = e.atMs
        val ar = arStrong(s, at, c)
        val fresh = s.windowAtMs >= 0 && at - s.windowAtMs <= c.windowFreshMs
        val onFoot = footRecent(s, at, c)
        val bike = s.bikeAtMs >= 0 && at - s.bikeAtMs <= c.bikeLookbackMs
        var need = if (bike) c.bikeStartSpeedKmh else c.startSpeedKmh
        if (onFoot) need = maxOf(need, c.footVetoKmh)
        val kmh = s.windowKmh
        val travel = "%.0f km/h median over %d s, %.0f m".format(java.util.Locale.US, kmh, s.windowSpanMs / 1000, s.windowM)
        // The ground covered must match the speed (GPS wander reports speed but goes nowhere).
        val consistent = s.windowM >= c.distanceConsistency * kmh / 3.6 * (s.windowSpanMs / 1000.0)
        if (fresh && consistent && kmh >= need && s.windowSpanMs >= c.startSpeedForMs && s.windowM >= c.startDistanceM) {
            return "Moving at $travel" to null
        }
        val arNeed = if (onFoot) need else maxOf(c.arSpeedKmh, if (bike) need else 0.0)
        if (ar != null && fresh && consistent && kmh >= arNeed && s.windowSpanMs >= c.arSpeedSpanMs && s.windowM >= c.arSpeedDistanceM) {
            return "$ar, moving at $travel" to null
        }
        // Held back: say why when something looked like a trip.
        val looked = ar != null || (fresh && kmh >= c.probeSpeedKmh) ||
            (e is TripEvent.Speed && e.kmh >= c.startSpeedKmh) ||
            (e is TripEvent.ArActivity && e.type == Activity.IN_VEHICLE && e.confidence >= c.pairArConfidence) || e is TripEvent.ArEnter
        if (!looked) return null to null
        val foot = when {
            s.stepsAtMs >= 0 && at - s.stepsAtMs <= c.stepsRecentMs -> "steps in the last minute"
            onFoot -> "AR said on foot lately"
            else -> null
        }
        val why = when {
            foot != null && fresh && kmh >= c.startSpeedKmh -> "$foot · $travel, need ${c.footVetoKmh.toInt()} km/h"
            !fresh && ar != null -> "$ar, waiting for GPS to confirm the speed"
            !fresh -> if (e is TripEvent.Speed && e.kmh >= c.startSpeedKmh) {
                "${"%.0f".format(java.util.Locale.US, e.kmh)} km/h not confirmed by accurate fixes"
            } else {
                "AR not sure enough (need ${c.startArConfidence}% or a minute), and no confirmed speed"
            }
            foot != null -> "$foot · $travel"
            else -> "$travel, need ${need.toInt()} km/h for ${c.startSpeedForMs / 1000} s and ${c.startDistanceM.toInt()} m"
        }
        return null to why
    }

    /** GPS checks cost battery: after one, wait [TripConfig.probeCooldownMs] unless the hint is strong. */
    private fun probeAllowed(s: TripState, e: TripEvent, c: TripConfig): Boolean {
        if (s.probeAtMs < 0 || e.atMs - s.probeAtMs >= c.probeMs + c.probeCooldownMs || e.atMs < s.probeAtMs) return true
        return when (e) {
            is TripEvent.ArEnter -> true
            is TripEvent.ArActivity -> e.confidence >= c.movingArConfidence && !footRecent(s, e.atMs, c)
            is TripEvent.Speed -> e.kmh >= c.startSpeedKmh && (e.accuracyM ?: 0f) <= c.crawlMaxAccuracyM
            else -> false
        }
    }

    private fun wantsProbe(e: TripEvent, c: TripConfig): Boolean = when (e) {
        is TripEvent.ArEnter -> true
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
            if (s.stepsAtMs > ref && idle >= c.stepsStopMs) return "Walking (steps after the stop)"
            if (s.walkAtMs > ref && idle >= c.walkStopMs) return "Walking"
            if (s.unlinkAtMs >= 0 && at - maxOf(s.unlinkAtMs, ref) >= c.unlinkStopMs) return "Car disconnected"
            // At home: AR says still since the stop, nothing has hinted at a vehicle since, no movement for 2 min.
            if (s.stillAtMs > ref && s.vehicleSeenAtMs <= ref && idle >= c.stillStopMs) return "Still for ${c.stillStopMs / 60_000} min"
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
