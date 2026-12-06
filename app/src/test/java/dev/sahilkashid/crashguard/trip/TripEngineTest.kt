package dev.sahilkashid.crashguard.trip

import dev.sahilkashid.crashguard.trip.TripEvent.ArActivity
import dev.sahilkashid.crashguard.trip.TripEvent.ArEnter
import dev.sahilkashid.crashguard.trip.TripEvent.ArExit
import dev.sahilkashid.crashguard.trip.TripEvent.AutoTrip
import dev.sahilkashid.crashguard.trip.TripEvent.CarBluetooth
import dev.sahilkashid.crashguard.trip.TripEvent.CarMode
import dev.sahilkashid.crashguard.trip.TripEvent.ManualStart
import dev.sahilkashid.crashguard.trip.TripEvent.ManualStop
import dev.sahilkashid.crashguard.driving.CarLink
import dev.sahilkashid.crashguard.trip.TripEvent.Speed
import dev.sahilkashid.crashguard.trip.TripEvent.Steps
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

    /** Already driving (auto), as if a trip started at [atS]. */
    fun begin(atS: Long = 0) {
        state = state.copy(driving = true, auto = true, startedAtMs = atS * S, movedSinceStart = true, lastMovingMs = atS * S)
        now = atS * S
    }

    // A walk or drive as idle GPS fixes, through the same speed checks the coordinator runs.
    private var history = listOf<Fix>()
    var northM = 0.0
    private var rnd = java.util.Random(7)

    fun fix(atS: Long, accuracyM: Float = 6f, speedKmh: Double? = null, jitterM: Double = 0.0, speedAccKmh: Double? = 1.5) {
        val n = northM + (if (jitterM > 0) rnd.nextGaussian() * jitterM else 0.0)
        val e = if (jitterM > 0) rnd.nextGaussian() * jitterM else 0.0
        val f = Fix(atS * S, 18.52 + n / 111_195.0, 73.85 + e / 105_000.0, accuracyM, speedKmh, speedAccKmh)
        val i = SpeedEstimator.ingest(history, f) ?: return
        history = i.kept
        val kmh = i.kmh ?: i.window?.medianKmh ?: return
        send(Speed(atS * S, kmh, accuracyM, speedAccKmh, i.window))
    }

    /**
     * Travel at [kmh] for [forS] seconds with a fix every [everyS] s. [spike] returns a bogus reported
     * speed for some fixes (GPS jitter); [jitterM] scatters the positions.
     */
    fun move(
        fromS: Long, forS: Long, kmh: Double, everyS: Long = 5, accuracyM: Float = 6f,
        jitterM: Double = 0.0, spike: (Long) -> Double? = { null },
    ) {
        var t = fromS
        while (t <= fromS + forS) {
            fix(t, accuracyM, spike(t) ?: kmh, jitterM)
            northM += kmh / 3.6 * everyS
            t += everyS
        }
    }

    /** Activity Recognition updates every 30 s. */
    fun ar(fromS: Long, forS: Long, type: Activity, confidence: Int, everyS: Long = 30) {
        var t = fromS
        while (t <= fromS + forS) { send(ArActivity(t * S, type, confidence)); t += everyS }
    }

    /** Step detector batches every 15 s while walking. */
    fun steps(fromS: Long, forS: Long, perBatch: Int = 25) {
        var t = fromS
        while (t <= fromS + forS) { send(Steps(t * S, perBatch)); t += 15 }
    }

    fun startedAtS() = actions.firstOrNull { it.second is TripAction.Start }?.first?.div(S)
    fun stoppedAtS() = actions.firstOrNull { it.second is TripAction.Stop }?.first?.div(S)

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
    fun activityRecognitionAloneNeverStarts() {
        val t = Trip()
        t.send(ArEnter(40 * S))
        t.ar(60, 300, Activity.IN_VEHICLE, 95)
        assertTrue("AR without GPS speed: ${t.starts}", t.starts.isEmpty())
    }

    @Test
    fun confidentActivityRecognitionPlusCitySpeedStarts() {
        val t = Trip()
        t.send(ArActivity(30 * S, Activity.IN_VEHICLE, 90))
        t.move(32, 60, 18.0) // slow city traffic: below the 22 km/h speed-only bar
        val at = t.startedAtS()
        assertNotNull(at)
        assertTrue("started at $at s", at!! <= 32 + 30)
        assertTrue(t.starts.single().reason, t.starts.single().reason.startsWith("AR in a vehicle"))
    }

    @Test
    fun mediumActivityRecognitionMustLastAMinute() {
        val t = Trip()
        t.send(ArActivity(30 * S, Activity.IN_VEHICLE, 60))
        t.send(ArActivity(60 * S, Activity.IN_VEHICLE, 60))
        t.move(61, 25, 18.0)
        assertFalse("two readings 30 s apart are not sustained", t.driving)
        t.send(ArActivity(90 * S, Activity.IN_VEHICLE, 65))
        t.move(91, 20, 18.0)
        assertTrue("IN_VEHICLE across 60 s plus speed", t.driving)
    }

    @Test
    fun oneMediumUpdateOnlyProbesLocation() {
        val t = Trip()
        val a = t.send(ArActivity(30 * S, Activity.IN_VEHICLE, 55))
        assertEquals(listOf<TripAction>(TripAction.Probe(true)), a)
        assertFalse(t.driving)
        t.send(ArActivity(400 * S, Activity.IN_VEHICLE, 55))
        assertFalse(t.driving)
    }

    @Test
    fun speedChecksCoolDownBetweenWeakHints() {
        val t = Trip()
        t.send(ArActivity(0, Activity.IN_VEHICLE, 40))
        t.send(ArActivity(200 * S, Activity.IN_VEHICLE, 40)) // probe over, cooling down
        assertEquals(1, t.actions.count { it.second == TripAction.Probe(true) })
        t.send(ArActivity(500 * S, Activity.IN_VEHICLE, 40))
        assertEquals(2, t.actions.count { it.second == TripAction.Probe(true) })
    }

    @Test
    fun sustainedVehicleSpeedStartsWithinAMinuteOfTheProbe() {
        val t = Trip()
        t.send(ArActivity(30 * S, Activity.IN_VEHICLE, 40)) // probe
        t.move(35, 60, 32.0)
        val startAt = t.startedAtS()!!
        assertTrue("started at ${startAt}s", startAt - 30 <= 60)
        assertTrue(t.actions.any { it.second == TripAction.Probe(false) })
    }

    @Test
    fun walkingAndJoggingSpeedsNeverStart() {
        val t = Trip()
        t.move(0, 600, 6.0)
        t.move(601, 600, 12.0)
        assertTrue(t.starts.isEmpty())
    }

    @Test
    fun aBriefBurstOfSpeedDoesNotStart() {
        val t = Trip()
        t.move(0, 15, 30.0) // 20 s at 30 km/h
        t.move(20, 60, 8.0)
        assertTrue("${t.starts} ${t.state}", t.starts.isEmpty())
    }

    @Test
    fun cyclingAt25IsIgnoredWhenActivityRecognitionSaysBicycle() {
        val t = Trip()
        t.send(ArActivity(0, Activity.ON_BICYCLE, 80))
        t.move(5, 170, 25.0)
        assertTrue(t.starts.isEmpty())
    }

    @Test
    fun aFastDescentOnABikeStillNeedsCarSpeeds() {
        val t = Trip()
        t.send(ArActivity(0, Activity.ON_BICYCLE, 80))
        t.move(5, 60, 38.0)
        assertEquals("a bike at car speed for 30 s is treated as a vehicle", 1, t.starts.size)
    }

    @Test
    fun busesAndTrainsAreAllowed() {
        val t = Trip()
        t.move(0, 45, 45.0)
        assertTrue(t.driving)
    }

    @Test
    fun inaccurateFixesNeverStart() {
        val t = Trip()
        t.move(0, 300, 40.0, accuracyM = 35f) // Wi-Fi/cell fixes, however fast they look
        assertTrue(t.starts.isEmpty())
    }

    // ---- v0.1.0 field bug: Driving mode turned on while walking. None of these may start. ----

    @Test
    fun walkingWithGpsJitterSpikesTo30NeverStarts() {
        val spikes: (Long) -> Double? = { s -> if (s % 20 == 0L || s % 35 == 0L) 30.0 else null }
        // With the step detector and AR saying walking…
        val a = Trip()
        a.ar(0, 900, Activity.WALKING, 75)
        a.steps(0, 900)
        a.move(0, 900, 5.0, accuracyM = 12f, jitterM = 12.0, spike = spikes)
        assertTrue("with steps: ${a.starts}", a.starts.isEmpty())
        // …and with neither (no trip watcher, AR silent): the median and the distance still say walking.
        val b = Trip()
        b.move(0, 900, 5.0, accuracyM = 12f, jitterM = 15.0, spike = spikes)
        // Bursts: three bogus 30 km/h fixes in a row.
        b.move(901, 600, 5.0, accuracyM = 10f, jitterM = 15.0) { s -> if (s % 60 in 0L..10L) 30.0 else null }
        assertTrue("without steps: ${b.starts}", b.starts.isEmpty())
    }

    @Test
    fun walkingWithActivityRecognitionFlickeringInVehicleNeverStarts() {
        val t = Trip()
        var s = 0L
        val conf = listOf(60, 80, 70, 65, 75, 80)
        while (s < 900) {
            val c = conf[((s / 30) % conf.size).toInt()]
            t.send(ArActivity(s * S, if ((s / 30) % 3 == 2L) Activity.WALKING else Activity.IN_VEHICLE, c))
            s += 30
        }
        t.move(0, 900, 5.0, accuracyM = 10f, jitterM = 10.0)
        assertTrue("flicker: ${t.starts}", t.starts.isEmpty())
        // Even IN_VEHICLE 80% for minutes on end (strong AR) needs GPS to agree.
        val u = Trip()
        u.ar(0, 600, Activity.IN_VEHICLE, 80)
        u.move(0, 600, 5.0, accuracyM = 10f, jitterM = 10.0)
        assertTrue("sustained AR, walking GPS: ${u.starts}", u.starts.isEmpty())
    }

    @Test
    fun aJogNeverStarts() {
        val t = Trip()
        t.ar(0, 1_200, Activity.RUNNING, 70)
        t.steps(0, 1_200, perBatch = 40)
        t.move(0, 1_200, 11.0, accuracyM = 8f, jitterM = 8.0) { s -> if (s % 45 == 0L) 28.0 else null }
        assertTrue(t.starts.isEmpty())
    }

    @Test
    fun earbudsAndWatchesNeverCountAsTheCar() {
        val car = "AA:BB:CC:DD:EE:01"
        assertTrue(CarLink.isCar(car, "aa:bb:cc:dd:ee:01"))
        assertFalse("earbuds", CarLink.isCar(car, "11:22:33:44:55:66"))
        assertFalse("no car picked", CarLink.isCar("", "11:22:33:44:55:66"))
        assertFalse(CarLink.isCar(car, null))
    }

    @Test
    fun aRealCarStartStillStartsWithinAMinute() {
        val t = Trip()
        t.ar(0, 90, Activity.WALKING, 80) // walking to the car
        t.steps(0, 100)
        t.send(ArActivity(130 * S, Activity.IN_VEHICLE, 45)) // pulling away at 120 s: first AR hint, GPS check on
        t.move(132, 120, 40.0)
        val at = t.startedAtS()
        assertNotNull(at)
        assertTrue("started at $at s, drove off at 120 s", at!! - 120 <= 60)
    }

    @Test
    fun aBusStartsOnceItIsReallyMovingNotWhileWalkingToTheStop() {
        val t = Trip()
        t.ar(0, 300, Activity.WALKING, 80)
        t.steps(0, 300)
        t.move(0, 300, 5.0, accuracyM = 10f, jitterM = 8.0) { s -> if (s % 40 == 0L) 25.0 else null }
        t.ar(330, 150, Activity.STILL, 80) // waiting at the stop
        assertTrue("before the bus: ${t.starts}", t.starts.isEmpty())
        t.steps(480, 15)                    // boarding
        t.send(ArActivity(510 * S, Activity.IN_VEHICLE, 55))
        t.move(500, 240, 28.0, accuracyM = 8f)
        val at = t.startedAtS()
        assertNotNull("a bus at 28 km/h is a vehicle", at)
        assertTrue("started at $at s; steps until 495 s", at!! >= 495 + 60)
        assertTrue("started at $at s", at <= 500 + 120)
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
        t.begin()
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
        t.begin()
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
        t.begin()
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
        t.begin()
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
        t.begin()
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
        t.begin()
        t.send(ArExit(60 * S))
        t.speeds(65, 300, 45.0)
        assertTrue(t.driving)
    }

    @Test
    fun walkingAwayAtWalkingSpeedStillStops() {
        val t = Trip()
        t.begin()
        t.speeds(5, 120, 40.0)
        t.send(ArActivity(130 * S, Activity.WALKING, 85))
        t.speeds(135, 120, 5.0) // fixes at walking pace, after AR said walking
        assertFalse(t.driving)
    }

    @Test
    fun walkingAfterStoppingStops() {
        val t = Trip()
        t.begin()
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
        t.idle(330, 20)
        assertTrue(t.driving)
        t.idle(370, 30)
        assertFalse(t.driving)
        assertEquals("Car disconnected", t.stops.single().reason)
        assertTrue("stopped ${t.stoppedAtS()!! - 320} s after the disconnect", t.stoppedAtS()!! - 320 in 30..60)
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
        t.begin()
        t.speeds(5, 60, 40.0)
        t.send(ManualStop(70 * S))
        assertFalse(t.driving)
        t.send(ArActivity(100 * S, Activity.IN_VEHICLE, 90))
        t.speeds(110, 200, 45.0)
        assertFalse("snoozed for this trip", t.driving)
        t.speeds(320, 300, 0.0, everyS = 30) // parked
        assertFalse(t.state.snoozed)
        t.move(1_000, 40, 40.0) // next trip
        assertTrue(t.driving)
    }

    // ---- 0.3.0 field bug: a manual stop at home blocked every later auto-start. ----

    @Test
    fun manualStopWithoutATripDoesNotSnooze() {
        val t = Trip()
        t.send(ManualStart(10 * S)) // trying Driving mode at home
        t.send(ManualStop(40 * S))
        assertFalse(t.state.snoozed)
        t.move(3_600, 40, 40.0) // the real drive, an hour later
        assertTrue("auto-start works after a test at home", t.driving)
    }

    @Test
    fun aStuckSnoozeFromTheOldBuildIsCleared() {
        // What 0.3.0 saved after a manual stop with no travel: snoozed, never moved, and no stop time.
        val t = Trip()
        t.state = t.state.copy(snoozed = true, snoozeAtMs = -1, lastMovingMs = -1)
        t.move(100, 40, 40.0)
        assertTrue(t.driving)
    }

    @Test
    fun snoozeHoldsWhileMovingAndEndsAfterParking() {
        val t = Trip()
        t.begin()
        t.speeds(5, 60, 40.0)
        t.send(ManualStop(70 * S))
        assertTrue(t.state.snoozed)
        t.speeds(75, 600, 50.0) // keeps driving: stays snoozed
        assertTrue(t.state.snoozed)
        assertFalse(t.driving)
        t.idle(700, 300) // parked 5 min
        assertFalse(t.state.snoozed)
        t.move(1_100, 40, 40.0)
        assertTrue(t.driving)
    }

    @Test
    fun snoozeNeverOutlastsTwoHours() {
        val t = Trip()
        t.begin()
        t.speeds(5, 60, 40.0)
        t.send(ManualStop(70 * S))
        t.speeds(75, 2 * 3_600, 60.0, everyS = 30) // a long motorway drive after stopping it
        t.move(75 + 2 * 3_600 + 30, 40, 60.0)
        assertTrue("auto-start comes back after 2 h", t.driving)
    }

    @Test
    fun turningTheSettingOffCancelsTheProbe() {
        val t = Trip()
        t.send(ArActivity(30 * S, Activity.IN_VEHICLE, 40))
        val a = t.send(AutoTrip(40 * S, false))
        assertEquals(listOf<TripAction>(TripAction.Probe(false)), a)
    }

    // ---- v0.1.0 field bug: Driving mode stayed on long after getting home. ----

    /** A drive that ends parked at home at 300 s. Indoor GPS then wanders (±30 m, 3–8 km/h). */
    private fun Trip.driveHome(): Long {
        begin()
        speeds(5, 290, 40.0)
        send(Speed(300 * S, 0.0, 5f, 0.5))
        return 300
    }

    private fun Trip.indoorGps(fromS: Long, forS: Long) {
        var t = fromS
        while (t <= fromS + forS) { send(Speed(t * S, 3.0 + (t % 6), 30f, 6.0)); t += 10 }
    }

    @Test
    fun arrivingHomeAndWalkingInStopsWithinNinetySeconds() {
        val t = Trip()
        val parked = t.driveHome()
        t.steps(320, 120)
        t.indoorGps(320, 120)
        assertFalse(t.driving)
        assertTrue("stopped ${t.stoppedAtS()!! - parked} s after parking", t.stoppedAtS()!! - parked in 60..90)
        assertEquals("Walking (steps after the stop)", t.stops.single().reason)
        // Without a step detector, AR's walking does it.
        val u = Trip()
        u.driveHome()
        u.ar(330, 120, Activity.WALKING, 75)
        u.indoorGps(320, 120)
        assertTrue("stopped ${u.stoppedAtS()!! - parked} s after parking", u.stoppedAtS()!! - parked <= 120)
    }

    @Test
    fun onTheSofaWithThePhoneStillStopsAfterTwoMinutes() {
        val t = Trip()
        val parked = t.driveHome()
        t.ar(330, 300, Activity.STILL, 90) // GPS paused: nothing else arrives
        assertFalse(t.driving)
        assertTrue("stopped ${t.stoppedAtS()!! - parked} s after parking", t.stoppedAtS()!! - parked in 120..150)
        assertEquals("Still for 2 min", t.stops.single().reason)
        // Indoor GPS wander is not crawling.
        val u = Trip()
        u.driveHome()
        u.ar(330, 300, Activity.STILL, 90)
        u.indoorGps(305, 300)
        assertTrue("stopped ${u.stoppedAtS()!! - parked} s after parking", u.stoppedAtS()!! - parked in 120..150)
        // A manual start at home that never moved no longer runs 10 min.
        val m = Trip()
        m.send(ManualStart(0))
        m.ar(30, 300, Activity.STILL, 90)
        assertTrue("manual, never moved: stopped at ${m.stoppedAtS()} s", m.stoppedAtS()!! <= 150)
    }

    @Test
    fun indoorGpsWanderWithoutActivityRecognitionStillEndsTheTrip() {
        val t = Trip()
        val parked = t.driveHome()
        t.indoorGps(305, 400)
        assertTrue("stopped at ${t.stoppedAtS()}", t.stoppedAtS()!! - parked in 230..260)
    }

    @Test
    fun aLongRedLightDoesNotStop() {
        val t = Trip()
        t.begin()
        t.speeds(5, 290, 40.0)
        // 3.5 min at a light: GPS says 0, AR flips between still and in-vehicle, nobody walks.
        var s = 300L
        while (s <= 510) {
            t.send(Speed(s * S, 0.0, 5f, 0.3))
            if (s % 30 == 0L) {
                t.send(ArActivity(s * S, Activity.STILL, 60))
                t.send(ArActivity(s * S, Activity.IN_VEHICLE, if (s % 60 == 0L) 45 else 30))
            }
            s += 5
        }
        t.speeds(515, 120, 35.0)
        assertTrue(t.stops.toString(), t.stops.isEmpty())
    }

    @Test
    fun aTrafficJamWithTheCarConnectedDoesNotStop() {
        val t = Trip()
        t.send(CarBluetooth(0, true))
        t.speeds(5, 290, 40.0)
        // 12 min of stop-and-go: crawls at 4 km/h between minutes at 0, AR mostly still.
        var s = 300L
        while (s <= 300 + 12 * 60) {
            val crawl = (s / 60) % 2 == 0L
            t.send(Speed(s * S, if (crawl) 4.0 else 0.0, 5f, 0.5))
            if (s % 30 == 0L) t.send(ArActivity(s * S, Activity.STILL, 70))
            s += 5
        }
        assertTrue(t.stops.toString(), t.stops.isEmpty())
        t.send(CarBluetooth(s * S, false)) // parked, engine off
        t.idle(s + 10, 60, everyS = 10)
        assertTrue("stopped ${t.stoppedAtS()!! - s} s after the disconnect", t.stoppedAtS()!! - s in 30..60)
    }

    @Test
    fun crawlingInAJamWithoutTheCarLinkStillCounts() {
        val t = Trip()
        t.begin()
        t.speeds(5, 290, 40.0)
        var s = 300L
        while (s <= 300 + 10 * 60) { t.send(Speed(s * S, 4.0, 5f, 0.5)); s += 5 }
        assertTrue(t.driving)
    }

    @Test
    fun endReasonIsNullWithoutEvidence() {
        assertNull(TripEngine.endReason(TripState(), 10 * MIN))
        assertNotNull(TripEngine.endReason(TripState(driving = true, startedAtMs = 0, movedSinceStart = true), 5 * MIN))
    }

    @Test
    fun runningForABusAfterGettingOutLetsTheTripEnd() {
        val t = Trip()
        t.begin(0)
        t.speeds(0, 300, 40.0)
        t.speeds(305, 20, 0.0)
        // Out of the car and running: GPS shows 14–18 km/h, the step detector counts steps.
        var s = 330L
        while (s <= 600) {
            if ((s - 330) % 15 == 0L) t.send(TripEvent.Steps(s * S, 40))
            t.send(TripEvent.Speed(s * S, if (s % 10 == 0L) 18.0 else 14.0))
            if (s % 30 == 0L) t.send(TripEvent.Tick(s * S))
            s += 5
        }
        val stop = t.stoppedAtS()
        assertTrue("running isn't the trip still moving: stopped at $stop", stop != null && stop <= 480)
    }

    @Test
    fun aSlowBusRideWithoutStepsStillCountsAsMoving() {
        val t = Trip()
        t.begin(0)
        t.speeds(0, 600, 15.0)
        t.idle(0, 600)
        assertTrue(t.driving)
    }
}

class TripCodecTest {
    @Test
    fun roundTrips() {
        val s = TripState(autoTrip = true, driving = true, auto = true, startedAtMs = 5, movedSinceStart = true, lastMovingMs = 9,
            exitAtMs = 11, walkAtMs = 12, bikeAtMs = 13, vehicleHintAtMs = 14, carBt = true, carMode = false, unlinkAtMs = 15,
            snoozed = true, snoozeAtMs = 19, runStartMs = 16, runLastMs = 17, probeUntilMs = 18, probeAtMs = 20,
            stepsAtMs = 21, footAtMs = 22, stillAtMs = 23, vehicleSeenAtMs = 24, arStrongAtMs = 25, arRunStartMs = 26,
            arRunLastMs = 27, windowAtMs = 28, windowKmh = 29.5, windowM = 30.5, windowSpanMs = 31)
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
    fun oneSpikeCannotMoveTheMedian() {
        val fixes = (0..8).map { i -> Fix(i * 5_000L, 18.52 + i * 7.0 / 111_195.0, 73.85, 8f, if (i == 4) 35.0 else 5.0, 1.0) }
        val w = SpeedEstimator.window(fixes).first!!
        assertEquals(5.0, w.medianKmh, 0.01)
        assertTrue(w.distanceM < 60)
    }

    @Test
    fun inaccurateFixesAreLeftOut() {
        val fixes = (0..8).map { i -> Fix(i * 5_000L, 18.52 + i * 60.0 / 111_195.0, 73.85, 40f, 43.0, 1.0) }
        assertNull(SpeedEstimator.window(fixes).first)
    }

    @Test
    fun historyRoundTrips() {
        val h = listOf(Fix(1, 1.5, 2.5, 10f, null), Fix(2, 3.0, 4.0, null, 12.0))
        assertEquals(h, SpeedEstimator.decode(SpeedEstimator.encode(h)))
    }
}
