package dev.sahilkashid.crashguard.detection

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sahil's recorded false alarms, replayed through today's decision rules. */
class FieldReplayTest {
    private fun JSONObject.d(k: String): Double? = if (isNull(k)) null else getDouble(k)

    private fun features(e: FieldEvent): CrashFeatures {
        val j = JSONObject(e.json)
        return CrashFeatures(
            trigger = j.getString("trigger"), peakG = j.getDouble("peakG"), deltaVKmh = j.getDouble("deltaVKmh"),
            jerkGps = j.getDouble("jerkGps"), durationMs = j.getDouble("durationMs"), horizontalFrac = j.getDouble("horizontalFrac"),
            lateral = j.d("lateral"), direction = j.getString("direction"), rotationDeg = j.getDouble("rotationDeg"),
            orientationDeg = j.getDouble("orientationDeg"), freeFallMs = j.getDouble("freeFallMs"), pressureHpa = j.d("pressureHpa"),
            loudnessDbfs = j.d("loudnessDbfs"), soundShape = j.d("soundShape"), speedAtImpactKmh = j.d("speedAtImpactKmh"),
            speedAfterKmh = j.d("speedAfterKmh"), movingAfterKmh = j.d("movingAfterKmh"), speedDropFrac = j.d("speedDropFrac"),
            headingChangeDeg = j.d("headingChangeDeg"), stillAfterS = j.getDouble("stillAfterS"),
            secondaryImpacts = j.getInt("secondaryImpacts"), inVehicle = j.getBoolean("inVehicle"), gatePassed = j.getBoolean("gatePassed"),
            accelHz = j.getDouble("accelHz"), gyroAvailable = j.getBoolean("gyroAvailable"),
            yawDeg = j.d("yawDeg") ?: 0.0, turn = j.d("turn") ?: 0.0, tiltNowDeg = j.d("tiltNowDeg"),
        )
    }

    /** Today's context, reconstructed from the log: vehicle speed before the event and how long ago a vehicle moved. */
    private fun today(e: FieldEvent, gateOpen: Boolean? = null): CrashFeatures {
        val f = features(e)
        // 0.1.1 and later recorded their own gate and vehicle speed.
        if (e.build == "0.1.1") return f.copy(gatePassed = gateOpen ?: f.gatePassed, vehicleSpeedKmh = j(e).d("vehicleSpeedKmh"))
        val c = DetectionConfig()
        val since = e.sinceVehicleS
        val gate = gateOpen ?: (since >= 0 && (since <= c.gateVehicleLookbackMs / 1000.0 ||
            (f.inVehicle && since <= c.gateArVehicleLookbackMs / 1000.0)))
        return f.copy(gatePassed = gate, vehicleSpeedKmh = maxOf(e.vehicleKmh, f.speedAtImpactKmh ?: 0.0))
    }

    private fun j(e: FieldEvent) = JSONObject(e.json)

    private fun decide(f: CrashFeatures, s: Sensitivity) = CrashDecision.decide(f, DetectionConfig(sensitivity = s))

    private val busRun = FIELD_FALSE_ALARMS.single { it.label.startsWith("6 Dec 19:02:46") }
    private val morning = FIELD_FALSE_ALARMS.single { it.label.startsWith("6 Dec 10:52:51") }

    @Test
    fun theOldScoringReproducesWhatFired() {
        for (e in FIELD_EVENTS) {
            val p = CrashClassifier.score(features(e), DetectionConfig().weights).probability
            if (e.build != "0.1.1") assertEquals(e.label, e.recordedProbability, p, 0.01)
            if (e.fired) assertTrue(e.label, e.recordedProbability >= e.sensitivity.fireProbability)
        }
        assertEquals("both of today's alarms came from the test build", "26445fc", busRun.build)
        assertEquals("26445fc", morning.build)
    }

    @Test
    fun noRecordedFalseAlarmFiresAnyMore() {
        assertEquals(13, FIELD_FALSE_ALARMS.size)
        for (e in FIELD_EVENTS) for (s in Sensitivity.entries) {
            val d = decide(today(e), s)
            assertFalse("${e.label} on ${s.label}: ${d.verdict} p=${d.score.probability}", d.fire)
        }
    }

    @Test
    fun runningForTheBus() {
        // Gate: the last vehicle speed in the log was 277 s earlier, and Activity Recognition didn't say vehicle.
        assertEquals("not in a vehicle", decide(today(busRun), Sensitivity.LOW).verdict)
        // Even with the gate wrongly open: 12–15 km/h is running pace, so 670° of rotation that ends 12° from
        // where it started is a phone tumbling in a hand, and the running-to-standing "speed drop" counts for nothing.
        for (s in Sensitivity.entries) {
            val d = decide(today(busRun, gateOpen = true), s)
            assertFalse(s.label, d.fire)
            assertTrue(d.tumble)
            assertEquals("phone handled, no vehicle speed", d.verdict)
            assertFalse(d.vehicleMoving)
        }
        val open = decide(today(busRun, gateOpen = true).copy(vehicleSpeedKmh = 14.9), Sensitivity.LOW)
        assertFalse("speed drop and rotation no longer corroborate on foot", open.score.contributions.containsKey("speedDrop"))
        assertTrue(open.corroboration <= 3)
    }

    @Test
    fun theMorningAlarmAfterGettingOff() {
        // Gate: the last vehicle speed in the log was 257 s earlier; Activity Recognition's "in a vehicle" was stale.
        assertEquals("not in a vehicle", decide(today(morning), Sensitivity.LOW).verdict)
        // With the gate wrongly open: at 2.6 km/h a 131° flip is the phone going into a pocket, not a rollover.
        for (s in listOf(Sensitivity.LOW, Sensitivity.NORMAL)) {
            val d = decide(today(morning, gateOpen = true), s)
            assertFalse("${s.label}: ${d.verdict} p=${d.score.probability}", d.fire)
            assertFalse(d.confirmedRollover)
            assertEquals(0.0, d.score.contributions["rotation"] ?: 0.0, 0.0)
        }
    }

    private val parking = FIELD_FALSE_ALARMS.single { it.label.startsWith("7 Dec 17:59:53") }
    private val turnIn = FIELD_EVENTS.single { it.label.startsWith("7 Dec 17:47:29") }
    private val handled = FIELD_EVENTS.single { it.label.startsWith("7 Dec 18:00:47") }

    @Test
    fun pullingInAndTakingThePhoneOutOfItsMount() {
        // 55 km/h ten seconds earlier, 7 km/h at the trigger, 118° of yaw (turning in), then stopped: the gate was
        // open and the "vehicle speed" was the 10 s maximum, so a 159° roll with the tilt kept counted as a rollover.
        val f = today(parking)
        assertTrue("the old rules called it a rollover", CrashDecision.decide(f, DetectionConfig(rolloverNeedsSpeedAtTrigger = false, rolloverMinPeakG = 0.0)).confirmedRollover)
        for (s in Sensitivity.entries) {
            val d = decide(f, s)
            assertFalse("${s.label}: ${d.verdict}", d.fire)
            assertFalse(d.confirmedRollover)
            assertFalse(d.genuineImpact)
            assertEquals("no sharp impact", d.verdict)
        }
        // A real roll from the same trace at speed is still a rollover.
        assertTrue(decide(f.copy(speedAtImpactKmh = 55.0, peakG = 3.0), Sensitivity.LOW).confirmedRollover)
    }

    @Test
    fun slowingForATurnWithThePhoneMovingNeverFires() {
        for (s in Sensitivity.entries) assertFalse(s.label, decide(today(turnIn), s).fire)
    }

    @Test
    fun aPhoneKnockedAtTwentySevenKmhThenDrivingOnNeverFires() {
        // 18.8 g, 596° of spin, then 32 km/h onward: the phone, not the car. On High it scored 0.55 against a 0.5 bar.
        for (s in Sensitivity.entries) {
            val d = decide(today(handled), s)
            assertFalse("${s.label}: ${d.verdict} p=${d.score.probability}", d.fire)
        }
    }
}
