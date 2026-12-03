package dev.sahilkashid.crashguard.detection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashThresholdsTest {
    @Test
    fun defaultsMatchTheSpec() {
        assertEquals(4.0, CrashThresholds.IMPACT_G, 0.0)
        assertEquals(25.0, CrashThresholds.PRE_IMPACT_MIN_SPEED_KMH, 0.0)
        assertEquals(30, CrashThresholds.COUNTDOWN_DEFAULT_S)
        assertEquals("112", CrashThresholds.DEFAULT_CALL_NUMBER)
        assertTrue(CrashThresholds.IMPACT_G_WITH_SOUND < CrashThresholds.IMPACT_G)
        assertTrue(CrashThresholds.STOPPED_SPEED_KMH < CrashThresholds.PRE_IMPACT_MIN_SPEED_KMH)
    }

    @Test
    fun clampsUserValues() {
        assertEquals(CrashThresholds.IMPACT_G_MIN, CrashThresholds.clampImpactG(0.5), 0.0)
        assertEquals(CrashThresholds.IMPACT_G_MAX, CrashThresholds.clampImpactG(50.0), 0.0)
        assertEquals(CrashThresholds.COUNTDOWN_MIN_S, CrashThresholds.clampCountdown(1))
        assertEquals(CrashThresholds.COUNTDOWN_MAX_S, CrashThresholds.clampCountdown(999))
        assertEquals(45, CrashThresholds.clampCountdown(45))
    }
}
