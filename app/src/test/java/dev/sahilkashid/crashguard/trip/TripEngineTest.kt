package dev.sahilkashid.crashguard.trip

import dev.sahilkashid.crashguard.trip.TripEvent.ArActivity
import dev.sahilkashid.crashguard.trip.TripEvent.ArEnter
import dev.sahilkashid.crashguard.trip.TripEvent.ArExit
import dev.sahilkashid.crashguard.trip.TripEvent.AutoTrip
import dev.sahilkashid.crashguard.trip.TripEvent.CarBluetooth
import dev.sahilkashid.crashguard.trip.TripEvent.CarMode
import dev.sahilkashid.crashguard.trip.TripEvent.ManualStart
import dev.sahilkashid.crashguard.trip.TripEvent.ManualStop
import dev.sahilkashid.crashguard.trip.TripEvent.Speed
import dev.sahilkashid.crashguard.trip.TripEvent.Tick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val S = 1_000L
private const val MIN = 60_000L

/** Drives the engine like the receivers and the service do, and remembers what it asked for. */
private class Trip(autoTrip: Boolean = true) {
    var state = TripState()
    var now = 0L
    var busy = false
    val actions = mutableListOf<Pair<Long, TripAction>>()

    init { send(AutoTrip(0, autoTrip)) }

    fun send(e: TripEvent): List<TripAction> {
        now = e.atMs
        val d = TripEngine.reduce(state, e, busy)
        state = d.state
        actions += d.actions.map { now to it }
        return d.actions
    }

    val driving get() = state.driving
    val starts get() = actions.map { it.second }.filterIsInstance<TripAction.Start>()
    val stops get() = actions.map { it.second }.filterIsInstance<TripAction.Stop>()

    /** Speed fixes every [everyS] seconds from [fromS] for [forS] seconds. */
    fun speeds(fromS: Long, forS: Long, kmh: Double, everyS: Long = 5) {
        var t = fromS
        while (t <= fromS + forS) { send(Speed(t * S, kmh)); t += everyS }
    }

    /** Ticks every 30 s (Activity Recognition updates) for [forS]. */
    fun idle(fromS: Long, forS: Long, everyS: Long = 30) {
        var t = fromS
        while (t <= fromS + forS) { send(Tick(t * S)); t += everyS }
    }
}

class TripEngineTest {
    // ---- Setting off: Driving mode is manual. ----

    @Test
    fun offManualStartStaysOnUntilStopped() {
        val t = Trip(autoTrip = false)
        t.send(ManualStart(1 * S))
        t.speeds(10, 120, 40.0)
        t.speeds(200, 3_600, 0.0, everyS = 60)
        assertTrue(t.driving)
        assertTrue(t.stops.isEmpty())
        t.send(ManualStop(4_000 * S))
        assertFalse(t.driving)
        assertFalse("no snooze when the setting is off", t.state.snoozed)
    }

    @Test
    fun offNothingStartsAutomatically() {
        val t = Trip(autoTrip = false)
        t.send(ArEnter(1 * S))
        t.send(CarBluetooth(2 * S, true))
        t.send(ArActivity(3 * S, Activity.IN_VEHICLE, 100))
        t.speeds(10, 120, 60.0)
        assertTrue(t.starts.isEmpty())
        assertFalse(t.driving)
    }

    // ---- Starting. ----

    @Test
    fun carBluetoothStartsAtOnce() {
        val t = Trip()
        val a = t.send(CarBluetooth(5 * S, true))
        assertEquals(TripAction.Start("Car Bluetooth connected"), a.single())
        assertTrue(t.driving)
        assertTrue(t.state.auto)
    }

    @Test
    fun carModeStarts() {
        val t = Trip()
        t.send(CarMode(5 * S, true))
        assertTrue(t.driving)
    }

    @Test
    fun activityTransitionStarts() {
        val t = Trip()
        t.send(ArEnter(40 * S))
        assertTrue(t.driving)
    }

    @Test
    fun confidentActivityUpdateStartsWithinTheFirstUpdate() {
        val t = Trip()
        t.send(ArActivity(30 * S, Activity.IN_VEHICLE, 80))
        assertTrue(t.driving)
        assertEquals(30 * S, t.actions.first { it.second is TripAction.Start }.first)
    }

    @Test
    fun twoMediumUpdatesInARowStart() {
        val t = Trip()
        t.send(ArActivity(30 * S, Activity.IN_VEHICLE, 55))
        assertFalse(t.driving)
        t.send(ArActivity(60 * S, Activity.IN_VEHICLE, 60))
        assertTrue(t.driving)
    }

    @Test
    fun oneMediumUpdateOnlyProbesLocation() {
        val t = Trip()
        val a = t.send(ArActivity(30 * S, Activity.IN_VEHICLE, 55))
        assertEquals(listOf<TripAction>(TripAction.Probe(true)), a)
        assertFalse(t.driving)
        // Too far apart to pair.
        t.send(ArActivity(400 * S, Activity.IN_VEHICLE, 55))
        assertFalse(t.driving)
    }

    @Test
    fun sustainedVehicleSpeedStartsWithinAMinuteOfTheProbe() {
        val t = Trip()
        t.send(ArActivity(30 * S, Activity.IN_VEHICLE, 40)) // probe
        t.speeds(35, 60, 32.0, everyS = 10)
        val startAt = t.actions.first { it.second is TripAction.Start }.first
        assertTrue("started at ${startAt / S}s", startAt - 30 * S <= 60 * S)
        assertTrue(t.actions.any { it.second == TripAction.Probe(false) })
    }

    @Test
    fun walkingAndJoggingSpeedsNeverStart() {
        val t = Trip()
        t.speeds(0, 600, 6.0)
        t.speeds(601, 600, 12.0)
        assertTrue(t.starts.isEmpty())
    }

    @Test
    fun aBriefBurstOfSpeedDoesNotStart() {
        val t = Trip()
        t.speeds(0, 20, 30.0)
        t.speeds(25, 60, 8.0)
        assertTrue(t.starts.isEmpty())
    }

    @Test
    fun cyclingAt25IsIgnoredWhenActivityRecognitionSaysBicycle() {
        val t = Trip()
        t.send(ArActivity(0, Activity.ON_BICYCLE, 80))
        t.speeds(5, 170, 25.0)
        assertTrue(t.starts.isEmpty())
    }

    @Test
    fun aFastDescentOnABikeStillNeedsCarSpeeds() {
        val t = Trip()
        t.send(ArActivity(0, Activity.ON_BICYCLE, 80))
        t.speeds(5, 60, 38.0)
        assertEquals("a bike at car speed for 30 s is treated as a vehicle", 1, t.starts.size)
    }

    @Test
    fun busesAndTrainsAreAllowed() {
        val t = Trip()
        t.speeds(0, 45, 45.0, everyS = 10)
        assertTrue(t.driving)
    }

    @Test
    fun gapsBetweenFixesRestartTheSpeedRun() {
        val t = Trip()
        t.send(Speed(0, 30.0))
        t.send(Speed(40 * S, 30.0)) // 40 s gap: not one sustained run
        assertFalse(t.driving)
    }

    // ---- Stopping: the priority rule. ----

    @Test
    fun redLightsAndTrafficDoNotStop() {
        val t = Trip()
        t.send(ArEnter(0))
        t.speeds(5, 300, 40.0)
        t.speeds(310, 170, 0.0) // ~3 min at a light
        t.speeds(485, 120, 6.0) // crawling in a jam
        t.speeds(610, 300, 35.0)
        assertTrue(t.driving)
        assertTrue(t.stops.isEmpty())
    }

    @Test
    fun stationaryForFourMinutesStops() {
        val t = Trip()
        t.send(ArEnter(0))
        t.speeds(5, 300, 40.0)
        t.speeds(310, 400, 0.0)
        assertFalse(t.driving)
        val stopAt = t.actions.first { it.second is TripAction.Stop }.first
        assertTrue("stopped at ${stopAt / S}s", stopAt in (305 * S + 4 * MIN)..(305 * S + 4 * MIN + 10 * S))
    }

    @Test
    fun aManualStartIsStoppedWhenTheTripEnds() {
        val t = Trip()
        t.send(ManualStart(0))
        t.speeds(5, 300, 40.0)
        t.speeds(310, 400, 0.0)
        assertFalse(t.driving)
        assertTrue(t.stops.single().reason.startsWith("Stopped"))
    }

    @Test
    fun aManualStartBeforeLeavingGetsTenMinutes() {
        val t = Trip()
        t.send(ManualStart(0))
        t.idle(30, 8 * 60)
        assertTrue("not stopped while warming up", t.driving)
        t.idle(9 * 60, 120)
        assertFalse(t.driving)
    }

    @Test
    fun neverStopsDuringACandidateAlertOrCallChain() {
        val t = Trip()
        t.send(ArEnter(0))
        t.speeds(5, 60, 50.0)
        t.busy = true
        t.speeds(70, 20 * 60, 0.0, everyS = 30)
        assertTrue(t.driving)
        t.busy = false
        t.send(Tick(t.now + 1))
        assertFalse(t.driving)
    }

    @Test
    fun exitThenWalkingStopsAtOnce() {
        val t = Trip()
        t.send(ArEnter(0))
        t.speeds(5, 300, 40.0)
        t.send(Speed(310 * S, 0.0))
        t.send(ArExit(330 * S))
        assertTrue(t.driving)
        t.send(ArActivity(360 * S, Activity.WALKING, 85))
        assertFalse(t.driving)
        assertEquals("Left the vehicle", t.stops.single().reason)
    }

    @Test
    fun exitAloneIsConfirmedAfterTwoMinutes() {
        val t = Trip()
        t.send(ArEnter(0))
        t.speeds(5, 300, 40.0)
        t.send(ArExit(320 * S))
        t.idle(330, 80)
        assertTrue(t.driving)
        t.idle(440, 30)
        assertFalse(t.driving)
    }

    @Test
    fun exitWhileStillMovingIsIgnored() {
        val t = Trip()
        t.send(ArEnter(0))
        t.send(ArExit(60 * S))
        t.speeds(65, 300, 45.0)
        assertTrue(t.driving)
    }

    @Test
    fun walkingAwayAtWalkingSpeedStillStops() {
        val t = Trip()
        t.send(ArEnter(0))
        t.speeds(5, 120, 40.0)
        t.send(ArActivity(130 * S, Activity.WALKING, 85))
        t.speeds(135, 120, 5.0) // fixes at walking pace, after AR said walking
        assertFalse(t.driving)
    }

    @Test
    fun walkingAfterStoppingStops() {
        val t = Trip()
        t.send(ArEnter(0))
        t.speeds(5, 120, 40.0)
        t.send(ArActivity(150 * S, Activity.WALKING, 80))
        t.idle(160, 90)
        assertFalse(t.driving)
        assertEquals("Walking", t.stops.single().reason)
    }

    @Test
    fun carBluetoothDisconnectStopsAfterAMinuteStill() {
        val t = Trip()
        t.send(CarBluetooth(0, true))
        t.speeds(5, 300, 40.0)
        t.send(Speed(310 * S, 0.0))
        t.send(CarBluetooth(320 * S, false))
        t.idle(330, 40)
        assertTrue(t.driving)
        t.idle(390, 30)
        assertFalse(t.driving)
        assertEquals("Car disconnected", t.stops.single().reason)
    }

    @Test
    fun aBluetoothDropoutWhileDrivingIsIgnored() {
        val t = Trip()
        t.send(CarBluetooth(0, true))
        t.send(CarBluetooth(60 * S, false))
        t.speeds(61, 300, 50.0)
        t.send(CarBluetooth(400 * S, true))
        assertTrue(t.driving)
    }

    @Test
    fun whileTheCarIsConnectedALongStopIsTolerated() {
        val t = Trip()
        t.send(CarBluetooth(0, true))
        t.speeds(5, 120, 40.0)
        t.send(ArExit(200 * S)) // ignored while the car link is up
        t.speeds(130, 8 * 60, 0.0, everyS = 30)
        assertTrue(t.driving)
        t.idle(11 * 60, 120)
        assertFalse(t.driving)
    }

    // ---- Manual stop snoozes auto-start for the rest of the trip. ----

    @Test
    fun manualStopIsRespectedUntilTheTripEnds() {
        val t = Trip()
        t.send(ArEnter(0))
        t.speeds(5, 60, 40.0)
        t.send(ManualStop(70 * S))
        assertFalse(t.driving)
        t.send(ArActivity(100 * S, Activity.IN_VEHICLE, 90))
        t.speeds(110, 200, 45.0)
        assertFalse("snoozed for this trip", t.driving)
        t.speeds(320, 300, 0.0, everyS = 30) // parked
        assertFalse(t.state.snoozed)
        t.send(ArEnter(1_000 * S)) // next trip
        assertTrue(t.driving)
    }

    // ---- 0.3.0 field bug: a manual stop at home blocked every later auto-start. ----

    @Test
    fun manualStopWithoutATripDoesNotSnooze() {
        val t = Trip()
        t.send(ManualStart(10 * S)) // trying Driving mode at home
        t.send(ManualStop(40 * S))
        assertFalse(t.state.snoozed)
        t.send(ArActivity(3_600 * S, Activity.IN_VEHICLE, 80)) // the real drive, an hour later
        assertTrue("auto-start works after a test at home", t.driving)
    }

    @Test
    fun aStuckSnoozeFromTheOldBuildIsCleared() {
        // What 0.3.0 saved after a manual stop with no travel: snoozed, never moved, and no stop time.
        val t = Trip()
        t.state = t.state.copy(snoozed = true, snoozeAtMs = -1, lastMovingMs = -1)
        t.send(ArActivity(100 * S, Activity.IN_VEHICLE, 80))
        assertTrue(t.driving)
    }

    @Test
    fun snoozeHoldsWhileMovingAndEndsAfterParking() {
        val t = Trip()
        t.send(ArEnter(0))
        t.speeds(5, 60, 40.0)
        t.send(ManualStop(70 * S))
        assertTrue(t.state.snoozed)
        t.speeds(75, 600, 50.0) // keeps driving: stays snoozed
        assertTrue(t.state.snoozed)
        assertFalse(t.driving)
        t.idle(700, 300) // parked 5 min
        assertFalse(t.state.snoozed)
        t.send(ArActivity(1_100 * S, Activity.IN_VEHICLE, 80))
        assertTrue(t.driving)
    }

    @Test
    fun snoozeNeverOutlastsTwoHours() {
        val t = Trip()
        t.send(ArEnter(0))
        t.speeds(5, 60, 40.0)
        t.send(ManualStop(70 * S))
        t.speeds(75, 2 * 3_600, 60.0, everyS = 30) // a long motorway drive after stopping it
        t.send(ArActivity((75 + 2 * 3_600 + 30) * S, Activity.IN_VEHICLE, 90))
        assertTrue("auto-start comes back after 2 h", t.driving)
    }

    @Test
    fun turningTheSettingOffCancelsTheProbe() {
        val t = Trip()
        t.send(ArActivity(30 * S, Activity.IN_VEHICLE, 40))
        val a = t.send(AutoTrip(40 * S, false))
        assertEquals(listOf<TripAction>(TripAction.Probe(false)), a)
    }

    @Test
    fun endReasonIsNullWithoutEvidence() {
        assertNull(TripEngine.endReason(TripState(), 10 * MIN))
        assertNotNull(TripEngine.endReason(TripState(driving = true, startedAtMs = 0, movedSinceStart = true), 5 * MIN))
    }
}

class TripCodecTest {
    @Test
    fun roundTrips() {
        val s = TripState(autoTrip = true, driving = true, auto = true, startedAtMs = 5, movedSinceStart = true, lastMovingMs = 9,
            exitAtMs = 11, walkAtMs = 12, bikeAtMs = 13, vehicleHintAtMs = 14, carBt = true, carMode = false, unlinkAtMs = 15,
            snoozed = true, snoozeAtMs = 19, runStartMs = 16, runLastMs = 17, probeUntilMs = 18)
        assertEquals(s, TripCodec.decode(TripCodec.encode(s)))
    }

    @Test
    fun garbageGivesDefaults() {
        assertEquals(TripState(), TripCodec.decode("{oops"))
        assertEquals(TripState(), TripCodec.decode(null))
    }
}

class SpeedEstimatorTest {
    @Test
    fun usesTheFixSpeedWhenThere() {
        assertEquals(42.0, SpeedEstimator.estimate(emptyList(), Fix(0, 0.0, 0.0, 30f, 42.0))!!, 0.0)
    }

    @Test
    fun derivesSpeedFromDistanceWhenClearlyBeyondAccuracy() {
        val a = Fix(0, 18.5200, 73.8560, 50f, null)
        val b = Fix(30_000, 18.5227, 73.8560, 50f, null) // ~300 m north in 30 s ≈ 36 km/h
        assertEquals(36.0, SpeedEstimator.estimate(listOf(a), b)!!, 2.0)
    }

    @Test
    fun noisyWifiFixesGiveNoSpeed() {
        val a = Fix(0, 18.5200, 73.8560, 150f, null)
        val b = Fix(20_000, 18.5212, 73.8560, 150f, null) // 130 m, inside the accuracy circles
        assertNull(SpeedEstimator.estimate(listOf(a), b))
    }

    @Test
    fun historyRoundTrips() {
        val h = listOf(Fix(1, 1.5, 2.5, 10f, null), Fix(2, 3.0, 4.0, null, 12.0))
        assertEquals(h, SpeedEstimator.decode(SpeedEstimator.encode(h)))
    }
}
