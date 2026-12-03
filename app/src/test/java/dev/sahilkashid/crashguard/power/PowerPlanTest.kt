package dev.sahilkashid.crashguard.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorPlannerTest {
    @Test
    fun bigFifoGetsFullWatchRateAndTwoSecondBatches() {
        val r = SensorPlanner.watch(SensorCaps(fifoReserved = 3_000, fifoMax = 6_000, minDelayUs = 2_000, wakeUp = true), 200, 100)
        assertEquals(SensorRate(200, 2_000), r)
        assertEquals(5_000, r.periodUs)
    }

    @Test
    fun smallFifoHalvesTheRateBeforeShorteningBatches() {
        // 300 events × 0.8 = 240: 200 Hz fits 1.2 s, 100 Hz fits 2.4 s.
        assertEquals(SensorRate(100, 2_000), SensorPlanner.watch(SensorCaps(300, 300, 2_000, true), 200, 100))
    }

    @Test
    fun neverDropsBelowTheFloorShortensBatchesInstead() {
        // 150 × 0.8 = 120 events: at the 100 Hz floor that is 1.2 s.
        assertEquals(SensorRate(100, 1_200), SensorPlanner.watch(SensorCaps(150, 150, 2_000, true), 200, 100))
    }

    @Test
    fun tinyOrNoFifoStreams() {
        assertEquals(SensorRate(100, 0), SensorPlanner.watch(SensorCaps(40, 40, 2_000, true), 200, 100))
        assertEquals(SensorRate(200, 0), SensorPlanner.watch(SensorCaps(0, 0, 2_000, false), 200, 100))
    }

    @Test
    fun sharedFifoIsSplitBetweenSensors() {
        // No reserved share: 3 sensors split 3,000 events.
        assertEquals(SensorRate(200, 2_000), SensorPlanner.watch(SensorCaps(0, 3_000, 2_000, true), 200, 100))
        assertEquals(SensorRate(100, 2_000), SensorPlanner.watch(SensorCaps(0, 900, 2_000, true), 200, 100))
    }

    @Test
    fun respectsTheSensorsMaximumRate() {
        assertEquals(50, SensorPlanner.watch(SensorCaps(1_000, 1_000, 20_000, true), 100, 50).hz)
    }

    @Test
    fun modeNeedsAWakeUpAccelerometerToLetTheCpuSleep() {
        assertEquals(PowerMode.HUB, SensorPlanner.mode(SensorRate(200, 2_000), accelWakeUp = true))
        assertEquals(PowerMode.BATCHED_AWAKE, SensorPlanner.mode(SensorRate(200, 2_000), accelWakeUp = false))
        assertEquals(PowerMode.STREAMING, SensorPlanner.mode(SensorRate(200, 0), accelWakeUp = true))
        assertFalse(PowerMode.HUB.holdsCpu)
        assertTrue(PowerMode.BATCHED_AWAKE.holdsCpu)
    }
}

class BurstControllerTest {
    @Test
    fun entersOnACandidateAndHoldsFiveSecondsAfter() {
        val b = BurstController()
        assertNull(b.update(0, busy = false))
        assertEquals(BurstController.Change.ENTER, b.update(1_000, busy = true))
        assertNull(b.update(2_000, busy = true))
        assertNull(b.update(10_000, busy = false))
        assertNull(b.update(14_000, busy = false))
        assertEquals(BurstController.Change.EXIT, b.update(15_000, busy = false))
        assertFalse(b.burst)
    }

    @Test
    fun aNewCandidateDuringTheHoldKeepsTheBurst() {
        val b = BurstController()
        b.update(0, true)
        b.update(1_000, false)
        assertNull(b.update(3_000, true))
        assertNull(b.update(7_000, false))
        assertTrue(b.burst)
    }
}

class LocationPlanTest {
    @Test
    fun tiers() {
        assertEquals(LocationTier.BURST, LocationPlan.tier(listOf(50.0, 50.0), burst = true))
        assertEquals(LocationTier.CRUISE, LocationPlan.tier(listOf(80.0, 81.0), burst = false))
        assertEquals(LocationTier.CHANGING, LocationPlan.tier(listOf(40.0, 30.0), burst = false))
        assertEquals(LocationTier.CHANGING, LocationPlan.tier(listOf(30.0), burst = false))
        assertEquals(LocationTier.STOPPED, LocationPlan.tier(listOf(0.0, 0.0), burst = false))
    }

    @Test
    fun pausesOnlyWhenStillForTwoMinutesWithNoMotion() {
        assertEquals(LocationTier.PAUSED, LocationPlan.tier(listOf(0.0, 0.0), false, stillForMs = 120_000))
        assertEquals(LocationTier.STOPPED, LocationPlan.tier(listOf(0.0, 0.0), false, stillForMs = 60_000))
        assertEquals(LocationTier.STOPPED, LocationPlan.tier(listOf(0.0, 0.0), false, stillForMs = 300_000, imuMoving = true))
        assertEquals(LocationTier.CRUISE, LocationPlan.tier(listOf(40.0, 40.0), false, stillForMs = 300_000))
        assertEquals(LocationTier.BURST, LocationPlan.tier(listOf(0.0, 0.0), true, stillForMs = 300_000))
    }

    @Test
    fun statusLines() {
        assertEquals(listOf("Driving mode off"), PowerStatus().lines())
        val l = PowerStatus(PowerMode.HUB, 200, 100, 25, 2_000, false, LocationTier.CRUISE, false).lines()
        assertTrue(l.toString(), l[1] == "Accel 200 Hz · gyro 100 Hz · baro 25 Hz · 2.0 s batches")
        assertTrue(l.last() == "Mic off")
    }
}
