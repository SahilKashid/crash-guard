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
}
