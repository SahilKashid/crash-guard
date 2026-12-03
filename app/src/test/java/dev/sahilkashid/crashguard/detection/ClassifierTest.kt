package dev.sahilkashid.crashguard.detection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassifierTest {
    private val base = CrashFeatures(
        trigger = "impact", peakG = 6.0, deltaVKmh = 15.0, jerkGps = 300.0, durationMs = 90.0, horizontalFrac = 0.9,
        lateral = null, direction = "unknown", rotationDeg = 0.0, orientationDeg = 0.0, freeFallMs = 0.0,
        pressureHpa = null, loudnessDbfs = null, soundShape = null, speedAtImpactKmh = 40.0, speedAfterKmh = 0.0,
        movingAfterKmh = 0.0, speedDropFrac = 1.0, headingChangeDeg = null, stillAfterS = 5.0, secondaryImpacts = 0,
        inVehicle = true, gatePassed = true, accelHz = 400.0, gyroAvailable = true,
    )
    private val w = Weights()
    private fun p(f: CrashFeatures) = CrashClassifier.score(f, w).probability

    @Test
    fun unknownSignalsAddNothing() {
        val s = CrashClassifier.score(base, w)
        assertFalse(s.contributions.containsKey("pressure"))
        assertFalse(s.contributions.containsKey("loudness"))
        assertEquals(w.bias + s.contributions.values.sum(), s.z, 1e-9)
    }

    @Test
    fun moreEvidenceRaisesTheScore() {
        assertTrue(p(base.copy(deltaVKmh = 25.0)) > p(base))
        assertTrue(p(base.copy(pressureHpa = 1.5)) > p(base))
        assertTrue(p(base.copy(rotationDeg = 300.0)) > p(base))
        assertTrue(p(base.copy(loudnessDbfs = -1.0, soundShape = 0.9)) > p(base))
        assertTrue(p(base.copy(lateral = 1.0)) > p(base))
    }

    @Test
    fun guardsPullItDown() {
        assertTrue(p(base.copy(freeFallMs = 300.0)) < 0.2)
        assertTrue(p(base.copy(movingAfterKmh = 40.0, speedDropFrac = 0.0, stillAfterS = 0.0)) < 0.05)
    }

    @Test
    fun probabilityIsASigmoidOfZ() {
        val s = CrashClassifier.score(base, w)
        assertEquals(1 / (1 + Math.exp(-s.z)), s.probability, 1e-12)
    }

    @Test
    fun rampsClamp() {
        val r = Ramp(2.0, 4.0)
        assertEquals(0.0, r.of(1.0), 0.0)
        assertEquals(0.5, r.of(3.0), 1e-9)
        assertEquals(1.0, r.of(9.0), 0.0)
    }

    @Test
    fun sensitivityLevelsAreOrderedAndParse() {
        assertTrue(Sensitivity.HIGH.fireProbability < Sensitivity.NORMAL.fireProbability)
        assertTrue(Sensitivity.NORMAL.fireProbability < Sensitivity.LOW.fireProbability)
        assertEquals(Sensitivity.HIGH, Sensitivity.parse("HIGH"))
        assertEquals(Sensitivity.NORMAL, Sensitivity.parse("nonsense"))
        assertEquals(Sensitivity.NORMAL, Sensitivity.parse(null))
    }

    @Test
    fun alertDefaultsClamp() {
        assertEquals(30, AlertDefaults.COUNTDOWN_DEFAULT_S)
        assertEquals("112", AlertDefaults.CALL_NUMBER)
        assertEquals(AlertDefaults.COUNTDOWN_MIN_S, AlertDefaults.clampCountdown(1))
        assertEquals(AlertDefaults.COUNTDOWN_MAX_S, AlertDefaults.clampCountdown(999))
        assertEquals(45, AlertDefaults.clampCountdown(45))
    }
}
