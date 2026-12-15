package dev.sahilkashid.crashguard.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorPlannerTest {
    @Test
    fun bigFifoGetsFullWatchRateAndFourSecondBatches() {
        val r = SensorPlanner.watch(SensorCaps(fifoReserved = 3_000, fifoMax = 6_000, minDelayUs = 2_000, wakeUp = true), 200, 100)
        assertEquals(SensorRate(200, 4_000), r)
        assertEquals(5_000, r.periodUs)
    }

    @Test
    fun smallFifoHalvesTheRateBeforeShorteningBatches() {
        // 300 events × 0.8 = 240: 200 Hz fits 1.2 s, 100 Hz fits 2.4 s.
        assertEquals(SensorRate(100, 2_400), SensorPlanner.watch(SensorCaps(300, 300, 2_000, true), 200, 100))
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
        assertEquals(SensorRate(200, 4_000), SensorPlanner.watch(SensorCaps(0, 3_000, 2_000, true), 200, 100))
        assertEquals(SensorRate(100, 2_400), SensorPlanner.watch(SensorCaps(0, 900, 2_000, true), 200, 100))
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
        assertEquals(LocationTier.LOW_POWER, LocationPlan.tier(listOf(0.0, 0.0), burst = false))
    }

    @Test
    fun pausesOnlyWhenStillForAMinuteWithNoMotion() {
        assertEquals(LocationTier.PAUSED, LocationPlan.tier(listOf(0.0, 0.0), false, stillForMs = 60_000))
        assertEquals(LocationTier.LOW_POWER, LocationPlan.tier(listOf(0.0, 0.0), false, stillForMs = 30_000))
        assertEquals(LocationTier.LOW_POWER, LocationPlan.tier(listOf(0.0, 0.0), false, stillForMs = 300_000, imuMoving = true))
        // No fix at all (parked indoors, GPS lost) counts as stopped.
        assertEquals(LocationTier.PAUSED, LocationPlan.tier(emptyList(), false, stillForMs = 90_000))
        assertEquals(LocationTier.CHANGING, LocationPlan.tier(emptyList(), false, stillForMs = 10_000))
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

    // ---- Mode switching: vehicle ↔ idle ----

    @Test
    fun idleOnlyAfterHalfAMinuteStillAndNeverDuringACandidate() {
        assertTrue(!IdlePlan.idle(stillForMs = 10_000, imuMoving = false, busy = false))
        assertTrue(IdlePlan.idle(stillForMs = 30_000, imuMoving = false, busy = false))
        assertTrue(!IdlePlan.idle(stillForMs = 300_000, imuMoving = true, busy = false))
        assertTrue(!IdlePlan.idle(stillForMs = 300_000, imuMoving = false, busy = true))
    }

    @Test
    fun idleBatchingIsLongerButFitsTheFifo() {
        val big = SensorCaps(fifoReserved = 3_000, fifoMax = 3_000, minDelayUs = 2_500, wakeUp = true)
        val watch = SensorPlanner.watch(big, 200, 100)
        assertEquals(4_000, watch.latencyMs)
        assertEquals(8_000, IdlePlan.latencyMs(big, watch))
        val small = SensorCaps(fifoReserved = 300, fifoMax = 300, minDelayUs = 2_500, wakeUp = true)
        val w2 = SensorPlanner.watch(small, 200, 100)
        val idle = IdlePlan.latencyMs(small, w2)
        assertTrue("$idle", idle >= w2.latencyMs && idle <= 8_000)
        assertTrue(idle * w2.hz / 1000 <= 300 * 0.8 + 1)
        val none = SensorCaps(fifoReserved = 0, fifoMax = 0, minDelayUs = 2_500, wakeUp = false)
        val w3 = SensorPlanner.watch(none, 200, 100)
        assertEquals(w3.latencyMs, IdlePlan.latencyMs(none, w3))
    }

    @Test
    fun stagesFollowTheLocationTier() {
        assertEquals(DriveStage.IDLE, LocationPlan.stage(LocationTier.PAUSED))
        assertEquals(DriveStage.VEHICLE, LocationPlan.stage(LocationTier.CRUISE))
        assertEquals(DriveStage.VEHICLE, LocationPlan.stage(LocationTier.LOW_POWER))
        assertTrue(!LocationTier.LOW_POWER.highAccuracy && LocationTier.CRUISE.highAccuracy)
    }

    @Test
    fun aParkThenDriveAgainSwitchesModes() {
        // Driving, stop, sit still: vehicle → low power → paused (idle). Motion resumes: back to vehicle.
        assertEquals(LocationTier.CRUISE, LocationPlan.tier(listOf(40.0, 41.0), false, 0))
        assertEquals(LocationTier.LOW_POWER, LocationPlan.tier(listOf(0.0, 0.0), false, 5_000))
        val parked = LocationPlan.tier(listOf(0.0, 0.0), false, 61_000)
        assertEquals(DriveStage.IDLE, LocationPlan.stage(parked))
        val movingOff = LocationPlan.tier(listOf(0.0, 0.0), false, 0, imuMoving = true)
        assertEquals(LocationTier.LOW_POWER, movingOff)
        assertEquals(LocationTier.CHANGING, LocationPlan.tier(listOf(0.0, 12.0), false, 0, imuMoving = true))
    }

    // ---- Driving-mode power (versionCode 11) ----

    @Test
    fun drivingUsesSlowerGyroAndBarometerButTheSameAccelerometer() {
        assertEquals(200, PowerConfig.ACCEL_WATCH_HZ)
        assertEquals(50, PowerConfig.GYRO_WATCH_HZ)
        assertEquals(10, PowerConfig.BARO_WATCH_HZ)
        assertEquals(4_000, PowerConfig.TARGET_LATENCY_MS)
    }

    @Test
    fun pluggedInKeepsTheQuickerSettings() {
        val big = SensorCaps(fifoReserved = 3_000, fifoMax = 6_000, minDelayUs = 2_000, wakeUp = true)
        assertEquals(SensorRate(200, 2_000), SensorPlanner.watch(big, 200, 100, targetLatencyMs = PowerConfig.CHARGING_LATENCY_MS))
        assertEquals(100, PowerConfig.CHARGING_GYRO_HZ)
        assertEquals(25, PowerConfig.CHARGING_BARO_HZ)
    }

    @Test
    fun gpsStaysFreshEnoughForTheSpeedRules() {
        // Speed at impact accepts a fix up to 6 s old, and two vehicle-speed fixes may be 15 s apart.
        val cfg = dev.sahilkashid.crashguard.detection.DetectionConfig()
        for (tier in listOf(LocationTier.BURST, LocationTier.CHANGING, LocationTier.CRUISE, LocationTier.LOW_POWER)) {
            assertTrue("$tier ${tier.intervalMs}", tier.intervalMs <= cfg.speedAtImpactMaxAgeMs)
        }
        assertEquals(5_000, LocationTier.CRUISE.intervalMs)
        assertEquals(LocationTier.BURST, LocationPlan.tier(listOf(50.0, 20.0), burst = true))
        assertEquals(LocationTier.CHANGING, LocationPlan.tier(listOf(50.0, 30.0), burst = false))
        assertEquals(LocationTier.CRUISE, LocationPlan.tier(listOf(50.0, 51.0), burst = false))
    }
}
