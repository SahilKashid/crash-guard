package dev.sahilkashid.crashguard.detection

import dev.sahilkashid.crashguard.detection.Sim.Companion.BACKWARD
import dev.sahilkashid.crashguard.detection.Sim.Companion.FORWARD
import dev.sahilkashid.crashguard.detection.Sim.Companion.SIDE
import dev.sahilkashid.crashguard.detection.Sim.Companion.UP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end scenarios on synthetic traces. Subclasses rerun every scenario under the
 * battery plan's sampling, batching and GPS schedule ([WatchRateScenarioTest]).
 */
open class ScenarioTest {
    protected open val profile: SimProfile = SimProfile.FULL
    /** An 8 ms drop onto a hard floor can fall between 100 Hz samples and never open a candidate (still no alarm). */
    protected open val resolvesShortDrops = true

    private fun sim(s: Sensitivity = Sensitivity.NORMAL, mic: Boolean = false, baro: Boolean = true, gyro: Boolean = true) =
        Sim(CrashDetector(DetectionConfig(sensitivity = s)), mic = mic, barometer = baro, gyroscope = gyro, profile = profile)

    private fun Sim.why() = last?.let { "p=${it.score.probability} ${it.verdict} ${it.score.contributions} ${it.features}" } ?: "no candidate"

    /** Frontal crash: the car stops dead; the phone feels a backward pulse. */
    private fun Sim.frontalCrash(kmh: Double, g: Double, ms: Double) {
        driveTo(kmh)
        pulse(ms, g, BACKWARD)
        speedKmh = kmh * 0.3; hold(1.0)
        stopped(12.0)
    }

    @Test
    fun frontalCrashAt50FiresWithSoundAndPressure() {
        val s = sim(mic = true)
        s.driveTo(50.0)
        s.bang()
        s.pulse(100.0, 7.0, BACKWARD)
        s.pressureHpa += 1.5
        s.speedKmh = 15.0; s.hold(1.0)
        s.pressureHpa -= 1.5
        s.stopped(12.0)
        assertEquals(s.why(), 1, s.fired.size)
        val f = s.fired.single().features
        assertEquals("front", f.direction)
        assertTrue(s.why(), f.deltaVKmh > 10)
        assertNotNull(f.pressureHpa)
        assertTrue(s.fired.single().score.probability > 0.95)
    }

    @Test
    fun frontalCrashFiresWithoutMic() {
        val s = sim()
        s.frontalCrash(40.0, 5.0, 90.0)
        assertEquals(s.why(), 1, s.fired.size)
    }

    @Test
    fun frontalCrashFiresWithAccelerometerOnly() {
        val s = sim(baro = false, gyro = false)
        s.frontalCrash(50.0, 6.0, 100.0)
        assertEquals(s.why(), 1, s.fired.size)
        assertEquals(null, s.fired.single().features.pressureHpa)
        assertFalse(s.fired.single().features.gyroAvailable)
    }

    @Test
    fun rearImpactIsLabelled() {
        val s = sim()
        s.driveTo(40.0)
        s.pulse(100.0, 6.0, FORWARD)
        s.speedKmh = 10.0; s.hold(1.0)
        s.stopped(12.0)
        assertEquals(s.why(), "rear", s.last!!.features.direction)
    }

    @Test
    fun rolloverFires() {
        val s = sim()
        s.driveTo(60.0)
        s.pulse(60.0, 3.0, SIDE)
        s.rotate(1.8, 200.0, FORWARD) // roll about the long axis
        s.pulse(50.0, 4.0, UP)
        s.speedKmh = 5.0; s.hold(1.0)
        s.stopped(12.0)
        assertEquals(s.why(), 1, s.fired.size)
        assertTrue(s.why(), s.fired.single().features.rotationDeg > 270)
    }

    @Test
    fun sideImpactWhileStoppedAtALightFires() {
        val s = sim()
        s.detector.onVehicle(true)
        s.driveTo(40.0)
        s.ramp(5.0, 0.0)
        s.stopped(5.0)
        s.pulse(100.0, 8.0, SIDE)
        s.stopped(12.0)
        assertEquals(s.why(), 1, s.fired.size)
        val f = s.fired.single().features
        assertEquals("side", f.direction)
        assertTrue(f.lateral!! > 0.9)
    }

    @Test
    fun severeLowSpeedImpactFires() {
        val s = sim()
        s.frontalCrash(18.0, 8.0, 100.0)
        assertEquals(s.why(), 1, s.fired.size)
    }

    @Test
    fun mildLowSpeedBumpIsIgnored() {
        val s = sim(Sensitivity.HIGH)
        s.frontalCrash(15.0, 3.0, 40.0)
        assertTrue(s.why(), s.fired.isEmpty())
    }

    @Test
    fun phoneDroppedWhileParkedIsLoggedButIgnored() {
        val s = sim()
        s.stopped(5.0)
        s.freeFall(400.0)
        s.pulse(8.0, 9.0, UP)
        s.stopped(6.0)
        assertTrue(s.fired.isEmpty())
        if (!resolvesShortDrops && s.last == null) return
        assertEquals(s.why(), "not in a vehicle", s.last!!.verdict)
        assertTrue(s.last!!.features.freeFallMs > 300)
    }

    @Test
    fun phoneDroppedInAParkedCarIsVetoedByFreeFall() {
        val s = sim(Sensitivity.HIGH)
        s.detector.onVehicle(true)
        s.stopped(5.0)
        s.freeFall(350.0)
        s.pulse(10.0, 9.0, SIDE)
        s.stopped(12.0)
        assertTrue(s.why(), s.fired.isEmpty())
        assertTrue(s.last!!.score.contributions.getValue("freeFall") < -4)
    }

    @Test
    fun phoneDroppedWhileDrivingIsIgnored() {
        val s = sim(Sensitivity.HIGH)
        s.driveTo(50.0)
        s.freeFall(300.0)
        s.pulse(8.0, 8.0, UP)
        s.hold(10.0)
        assertTrue(s.why(), s.fired.isEmpty())
        if (!resolvesShortDrops && s.last == null) return
        assertEquals("kept driving", s.last!!.verdict)
    }

    @Test
    fun phoneTossedOnTheSeatIsIgnored() {
        val s = sim(Sensitivity.HIGH)
        s.driveTo(40.0)
        s.pulse(150.0, 2.0, SIDE)
        s.freeFall(250.0)
        s.pulse(120.0, 3.0, UP)
        s.hold(10.0)
        assertTrue(s.why(), s.fired.isEmpty())
    }

    @Test
    fun potholeIsIgnored() {
        val s = sim(Sensitivity.HIGH)
        s.driveTo(40.0)
        s.pulse(15.0, 3.5, UP)
        s.hold(10.0)
        assertTrue(s.why(), s.fired.isEmpty())
    }

    @Test
    fun speedBumpThenStoppingAtASignalIsIgnored() {
        val s = sim(Sensitivity.HIGH)
        s.driveTo(20.0)
        s.pulse(20.0, 3.0, UP)
        s.ramp(4.0, 0.0)
        s.stopped(12.0)
        assertTrue(s.why(), s.fired.isEmpty())
    }

    @Test
    fun hardBrakingDoesNotEvenOpenACandidate() {
        val s = sim(Sensitivity.HIGH)
        s.driveTo(60.0)
        s.ramp(3.0, 0.0) // ~0.57 g
        s.stopped(10.0)
        assertTrue(s.results.isEmpty())
    }

    @Test
    fun impactThenDrivingOnIsIgnored() {
        val s = sim()
        s.driveTo(40.0)
        s.pulse(80.0, 5.0, BACKWARD)
        s.speedKmh = 10.0; s.hold(1.0)
        s.ramp(3.0, 35.0)
        s.hold(10.0)
        assertTrue(s.why(), s.fired.isEmpty())
    }

    @Test
    fun crashInATunnelFiresWithoutGpsAfterTheImpact() {
        val s = sim(mic = true)
        s.driveTo(60.0)
        s.gps = false
        s.bang()
        s.pulse(100.0, 7.0, BACKWARD)
        s.pressureHpa += 2.0
        s.speedKmh = 0.0
        s.hold(1.0)
        s.pressureHpa -= 2.0
        s.stopped(16.0)
        assertEquals(s.why(), 1, s.fired.size)
        assertEquals(null, s.fired.single().features.speedAfterKmh)
    }

    @Test
    fun phoneThrownFromTheMountStillFires() {
        val s = sim()
        s.driveTo(50.0)
        s.pulse(80.0, 4.5, BACKWARD) // the car hits
        s.freeFall(200.0)            // phone flies off the mount
        s.pulse(10.0, 9.0, FORWARD)  // and hits the dashboard
        s.speedKmh = 10.0; s.hold(1.0)
        s.stopped(12.0)
        assertEquals(s.why(), 1, s.fired.size)
        assertTrue(s.fired.single().features.freeFallMs < 60)
    }

    @Test
    fun sensitivityMovesTheBar() {
        fun run(level: Sensitivity) = sim(level).apply { frontalCrash(25.0, 4.5, 80.0) }
        val low = run(Sensitivity.LOW)
        val high = run(Sensitivity.HIGH)
        val p = high.last!!.score.probability
        assertTrue(high.why(), p in Sensitivity.HIGH.fireProbability..Sensitivity.LOW.fireProbability)
        assertTrue(low.fired.isEmpty())
        assertEquals(1, high.fired.size)
    }

    @Test
    fun firesOnceThenRearmsAfterReset() {
        val s = sim()
        s.frontalCrash(50.0, 6.0, 100.0)
        assertEquals(1, s.fired.size)
        s.pulse(100.0, 8.0, BACKWARD)
        s.stopped(12.0)
        assertEquals("ignored until reset", 1, s.fired.size)
        s.detector.reset()
        s.frontalCrash(50.0, 6.0, 100.0)
        assertEquals(2, s.fired.size)
    }

    @Test
    fun notInAVehicleNeverFires() {
        val s = sim(Sensitivity.HIGH)
        s.stopped(5.0)
        s.pulse(100.0, 7.0, BACKWARD)
        s.stopped(12.0)
        assertTrue(s.fired.isEmpty())
        assertFalse(s.last!!.features.gatePassed)
    }

    @Test
    fun drivingMoreThanAMinuteAgoNoLongerOpensTheGate() {
        val s = sim(Sensitivity.HIGH)
        s.driveTo(50.0)
        s.ramp(5.0, 0.0)
        s.stopped(65.0)
        s.pulse(100.0, 7.0, BACKWARD)
        s.stopped(12.0)
        assertTrue(s.fired.isEmpty())
        assertEquals("not in a vehicle", s.last!!.verdict)
    }

    @Test
    fun slowingGraduallyLongAfterAnImpactIsIgnored() {
        val s = sim()
        s.driveTo(50.0)
        s.pulse(60.0, 4.0, BACKWARD)
        s.hold(6.0)          // keeps going
        s.ramp(8.0, 0.0)     // then parks normally
        s.stopped(12.0)
        assertTrue(s.why(), s.fired.isEmpty())
    }
    // ---- Turning: none of these may ever fire, at any sensitivity. ----

    private fun forEachLevel(name: String, run: Sim.() -> Unit) {
        for (level in Sensitivity.entries) {
            val s = sim(level)
            s.run()
            assertTrue("$name on ${level.label}: ${s.why()}", s.fired.isEmpty())
        }
    }

    /** Slow down, swing 180° in [seconds] at [kmh], drive away. */
    private fun Sim.uTurn(kmh: Double, seconds: Double, left: Boolean = true) {
        driveTo(45.0)
        ramp(4.0, kmh)
        turn(seconds, (if (left) 180.0 else -180.0) / seconds)
        ramp(5.0, 40.0)
        hold(15.0)
    }

    @Test
    fun slowUTurnNeverFires() {
        forEachLevel("U-turn 15 km/h 3 s") { uTurn(15.0, 3.0) }
        forEachLevel("U-turn 20 km/h 4 s") { uTurn(20.0, 4.0, left = false) }
        forEachLevel("U-turn 25 km/h 5 s") { uTurn(25.0, 5.0) }
    }

    /**
     * The reported bug: slow down, swing round 180° in 3 s, pause to check traffic, drive off, while the
     * phone tips and swivels in its holder and knocks the wall. v0.1.0 fired this even on Low (p≈0.85–0.87)
     * because the yaw counted as rollover rotation and the pause as "stopped after".
     */
    @Test
    fun quickUTurnWithAPauseNeverFires() {
        for (kmh in listOf(15.0, 20.0)) for (spin in listOf(0.0, 90.0)) for (knock in listOf(2.6, 3.2)) {
            forEachLevel("quick U-turn $kmh km/h, swivel $spin°/s, knock $knock g") {
                driveTo(40.0)
                ramp(3.0, kmh)
                turn(1.0, 60.0, tilt = FORWARD * 0.8, spin = spin)
                pulse(40.0, knock, SIDE)
                turn(2.0, 60.0, tilt = FORWARD * -0.2)
                ramp(2.0, 0.0); stopped(4.0)
                ramp(5.0, 35.0); hold(15.0)
            }
        }
    }

    @Test
    fun uTurnWithThePhoneSlidingInTheCupholderNeverFires() {
        for (bump in listOf(1.5, 2.0)) forEachLevel("cupholder U-turn, $bump g bump") {
            driveTo(45.0)
            ramp(4.0, 20.0)
            turn(1.0, 45.0)
            // The phone tips 35° sideways while the car keeps turning, then knocks the cupholder wall.
            turn(0.5, 45.0, tilt = FORWARD * Math.toRadians(70.0))
            pulse(40.0, bump, SIDE)
            turn(1.0, 45.0)
            turn(0.5, 45.0, tilt = FORWARD * Math.toRadians(-40.0))
            pulse(30.0, bump * 0.8, BACKWARD)
            turn(1.0, 45.0)
            ramp(5.0, 40.0)
            hold(15.0)
        }
    }

    @Test
    fun uTurnThenStoppingAtTheKerbNeverFires() {
        forEachLevel("U-turn then park") {
            driveTo(45.0)
            ramp(4.0, 18.0)
            turn(1.5, 60.0, tilt = SIDE * Math.toRadians(30.0))
            pulse(40.0, 2.0, SIDE)
            turn(1.5, 60.0)
            ramp(3.0, 0.0)
            stopped(20.0)
        }
    }

    @Test
    fun threePointTurnNeverFires() {
        forEachLevel("three-point turn") {
            driveTo(30.0)
            ramp(4.0, 8.0)
            turn(3.0, 30.0)               // nose left across the road
            ramp(1.0, 0.0); pulse(40.0, 1.5, FORWARD); stopped(1.5)
            speedKmh = 5.0; bearing = (bearing + 180) % 360 // reversing: GPS bearing is the travel direction
            turn(3.0, -30.0)              // back and round
            ramp(1.0, 0.0); pulse(40.0, 1.5, BACKWARD); stopped(1.5)
            speedKmh = 6.0; bearing = (bearing + 180) % 360
            turn(3.0, 30.0)               // forward and out
            ramp(6.0, 35.0)
            hold(15.0)
        }
    }

    @Test
    fun roundaboutNeverFires() {
        forEachLevel("roundabout") {
            driveTo(50.0)
            ramp(4.0, 25.0)
            turn(1.5, -25.0)              // bear right onto the ring
            turn(9.0, 30.0)               // 270° round
            pulse(30.0, 1.8, SIDE)        // the phone shifts in its holder
            turn(1.5, -25.0)              // and off
            ramp(5.0, 50.0)
            hold(15.0)
        }
    }

    @Test
    fun sharpTurnThenStopNeverFires() {
        forEachLevel("sharp turn then stop") {
            driveTo(40.0)
            ramp(3.0, 20.0)
            turn(2.0, 45.0, tilt = FORWARD * Math.toRadians(20.0))
            pulse(40.0, 2.0, SIDE)
            ramp(3.0, 0.0)
            stopped(20.0)
        }
    }

    @Test
    fun aRealSideImpactDuringATurnStillFires() {
        val s = sim(Sensitivity.LOW)
        s.driveTo(40.0)
        s.ramp(3.0, 25.0)
        s.turn(1.5, 40.0)
        s.pulse(100.0, 8.0, SIDE)
        s.rotate(0.8, 120.0, UP)          // the car spins
        s.speedKmh = 5.0; s.hold(1.0)
        s.stopped(12.0)
        assertEquals(s.why(), 1, s.fired.size)
    }

    @Test
    fun yawIsNotRollover() {
        val s = sim(Sensitivity.HIGH)
        s.driveTo(45.0)
        s.ramp(4.0, 20.0)
        s.pulse(60.0, 2.6, SIDE)          // opens a candidate on the way in
        s.turn(4.0, 45.0)
        s.ramp(5.0, 40.0)
        s.hold(15.0)
        val f = s.results.first().features
        assertTrue(s.why(), f.rotationDeg < 30)
        assertTrue(s.why(), kotlin.math.abs(f.yawDeg) > 90)
        assertTrue(s.fired.isEmpty())
    }
}
