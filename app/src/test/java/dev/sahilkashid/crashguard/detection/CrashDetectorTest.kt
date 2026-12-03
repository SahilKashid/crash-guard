package dev.sahilkashid.crashguard.detection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashDetectorTest {
    /** Feeds 1 Hz speeds from [startS], one per entry. Returns the first event, if any. */
    private fun CrashDetector.speeds(startS: Int, vararg kmh: Double): CrashEvent? {
        var event: CrashEvent? = null
        kmh.forEachIndexed { i, v ->
            val t = (startS + i) * 1000L
            onSpeed(t, v)?.let { event = event ?: it }
            onTick(t)?.let { event = event ?: it }
        }
        return event
    }

    private fun CrashDetector.ticks(fromS: Int, toS: Int): CrashEvent? {
        var event: CrashEvent? = null
        for (s in fromS..toS) onTick(s * 1000L)?.let { event = event ?: it }
        return event
    }

    @Test
    fun crashAtSpeedThenStillTriggersOnce() {
        val d = CrashDetector()
        assertNull(d.speeds(0, 50.0, 52.0, 51.0, 50.0, 50.0))
        assertNull(d.onAcceleration(4_500, 6.2))
        val event = d.speeds(5, 18.0, 3.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        assertNotNull(event)
        assertEquals(6.2, event!!.peakG, 0.001)
        assertEquals(52.0, event.speedBeforeKmh, 0.001)
        assertEquals(4_500, event.impactAtMs)
        assertTrue(d.phase is DetectorPhase.Fired)
        // No repeat until reset.
        assertNull(d.speeds(14, 0.0, 0.0))
        assertNull(d.onAcceleration(16_000, 9.0))
    }

    @Test
    fun peakTracksTheStrongestSampleOfTheImpact() {
        val d = CrashDetector()
        d.speeds(0, 60.0, 60.0)
        d.onAcceleration(1_500, 4.5)
        d.onAcceleration(1_520, 11.0)
        d.onAcceleration(1_540, 7.0)
        val e = d.speeds(2, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        assertEquals(11.0, e!!.peakG, 0.001)
    }

    @Test
    fun phoneDroppedWhileParkedIsIgnored() {
        val d = CrashDetector()
        d.speeds(0, 0.0, 0.0, 0.0)
        d.onAcceleration(2_500, 9.0)
        assertTrue(d.phase is DetectorPhase.Idle)
        assertNull(d.speeds(3, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
    }

    @Test
    fun phoneDroppedWhileDrivingIsIgnored() {
        val d = CrashDetector()
        d.speeds(0, 45.0, 46.0, 47.0)
        d.onAcceleration(2_500, 8.0)
        assertTrue(d.phase is DetectorPhase.Impact)
        assertNull(d.speeds(3, 46.0, 45.0, 44.0, 46.0, 47.0, 48.0, 47.0, 46.0, 45.0, 45.0, 44.0))
        assertTrue(d.phase is DetectorPhase.Idle)
    }

    @Test
    fun hardBrakingWithoutImpactIsIgnored() {
        val d = CrashDetector()
        d.onAcceleration(500, 1.2) // braking is ~1 g
        assertNull(d.speeds(0, 60.0, 40.0, 15.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
    }

    @Test
    fun impactThenDrivingOnCancelsBeforeConfirm() {
        val d = CrashDetector()
        d.speeds(0, 40.0, 40.0)
        d.onAcceleration(1_500, 5.0)
        assertNull(d.speeds(2, 2.0, 0.0, 0.0))
        assertTrue(d.phase is DetectorPhase.Stopped)
        assertNull(d.speeds(5, 12.0, 25.0, 30.0, 30.0, 30.0, 30.0, 30.0))
        assertTrue(d.phase is DetectorPhase.Idle)
    }

    @Test
    fun tooSlowBeforeImpactIsIgnored() {
        val d = CrashDetector()
        d.speeds(0, 15.0, 18.0, 20.0)
        d.onAcceleration(2_500, 7.0)
        assertNull(d.speeds(3, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
    }

    @Test
    fun speedFromBeyondTheLookbackDoesNotCount() {
        val d = CrashDetector()
        d.speeds(0, 60.0)
        d.speeds(1, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0) // parked 12 s
        d.onAcceleration(13_500, 8.0)
        assertTrue(d.phase is DetectorPhase.Idle)
    }

    @Test
    fun stopAfterTheDropWindowIsIgnored() {
        val d = CrashDetector()
        d.speeds(0, 50.0)
        d.onAcceleration(500, 6.0)
        // Slows gradually, reaching 0 only after 8 s.
        assertNull(d.speeds(1, 45.0, 40.0, 35.0, 30.0, 25.0, 20.0, 15.0, 10.0, 6.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
    }

    @Test
    fun belowImpactBarWithoutSoundIsIgnored() {
        val d = CrashDetector()
        d.speeds(0, 50.0, 50.0)
        d.onAcceleration(1_500, 3.5)
        assertNull(d.speeds(2, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
    }

    @Test
    fun loudBangBeforeLowersTheImpactBar() {
        val d = CrashDetector()
        d.speeds(0, 50.0, 50.0)
        d.onSound(1_400, -1.0)
        d.onAcceleration(1_500, 3.5)
        val e = d.speeds(2, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        assertNotNull(e)
        assertTrue(e!!.loudSound)
    }

    @Test
    fun loudBangJustAfterTheJoltAlsoCounts() {
        val d = CrashDetector()
        d.speeds(0, 50.0, 50.0)
        d.onAcceleration(1_500, 3.5)
        assertTrue(d.phase is DetectorPhase.Idle)
        d.onSound(1_900, -0.5)
        assertTrue(d.phase is DetectorPhase.Impact)
        assertNotNull(d.speeds(2, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
    }

    @Test
    fun quietSoundOrDistantBangDoesNotHelp() {
        val d = CrashDetector()
        d.speeds(0, 50.0, 50.0)
        d.onSound(1_400, -20.0)
        d.onAcceleration(1_500, 3.5)
        d.onSound(5_000, -0.5) // too late to pair
        assertNull(d.speeds(2, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
    }

    @Test
    fun confirmsOnTicksWhenGpsGoesQuietAfterTheStop() {
        val d = CrashDetector()
        d.speeds(0, 70.0, 70.0)
        d.onAcceleration(1_500, 9.0)
        d.speeds(2, 0.0) // last fix, then the phone loses sky view
        assertNull(d.ticks(3, 7))
        assertNotNull(d.ticks(8, 8))
    }

    @Test
    fun resetRearmsAfterAnAlert() {
        val d = CrashDetector()
        d.speeds(0, 50.0, 50.0)
        d.onAcceleration(1_500, 6.0)
        assertNotNull(d.speeds(2, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
        d.reset()
        assertTrue(d.phase is DetectorPhase.Idle)
        d.speeds(20, 50.0, 50.0)
        d.onAcceleration(21_500, 6.0)
        assertNotNull(d.speeds(22, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
    }

    @Test
    fun userThresholdIsHonoured() {
        val d = CrashDetector(DetectorConfig(impactG = 6.0))
        d.speeds(0, 50.0, 50.0)
        d.onAcceleration(1_500, 5.0)
        assertTrue(d.phase is DetectorPhase.Idle)
        d.updateConfig(DetectorConfig(impactG = 3.0))
        d.onAcceleration(1_600, 5.0)
        assertTrue(d.phase is DetectorPhase.Impact)
    }
}
