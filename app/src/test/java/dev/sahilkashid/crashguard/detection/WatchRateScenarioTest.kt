package dev.sahilkashid.crashguard.detection

/** Every scenario again at the battery plan's watch rates: 200 Hz accel, 100 Hz gyro, 2 s batches, adaptive GPS. */
class WatchRateScenarioTest : ScenarioTest() {
    override val profile = SimProfile.WATCH
}

/** Every scenario again at the planner's floors (100 Hz accel, 50 Hz gyro), for phones with small FIFOs. */
class WatchFloorScenarioTest : ScenarioTest() {
    override val profile = SimProfile.WATCH_FLOOR
    override val resolvesShortDrops = false
}

/** Direct checks that the battery plan does not change what the detector measures. */
class WatchRateEquivalenceTest {
    private fun crash(profile: SimProfile): CandidateResult {
        val s = Sim(profile = profile)
        s.driveTo(40.0)
        s.pulse(90.0, 5.0, Sim.BACKWARD)
        s.speedKmh = 12.0; s.hold(1.0)
        s.stopped(12.0)
        return s.fired.single()
    }

    @org.junit.Test
    fun frontalCrashFeaturesMatchFullRate() {
        val full = crash(SimProfile.FULL)
        val watch = crash(SimProfile.WATCH)
        val f = full.features
        val w = watch.features
        org.junit.Assert.assertEquals(f.direction, w.direction)
        org.junit.Assert.assertEquals(f.peakG, w.peakG, 0.1 * f.peakG)
        org.junit.Assert.assertEquals(f.deltaVKmh, w.deltaVKmh, 0.1 * f.deltaVKmh)
        org.junit.Assert.assertEquals(f.durationMs, w.durationMs, 10.0)
        org.junit.Assert.assertEquals(f.speedAtImpactKmh!!, w.speedAtImpactKmh!!, 0.5)
        org.junit.Assert.assertEquals(full.score.probability, watch.score.probability, 0.05)
    }

    @org.junit.Test
    fun batchedDataDoesNotDecideBeforeTheAccelerometerCatchesUp() {
        // GPS and ticks run up to 2 s ahead of the batched IMU. The impact window must still be complete.
        val w = crash(SimProfile.WATCH).features
        org.junit.Assert.assertTrue("accelHz=${w.accelHz}", w.accelHz > 150)
        org.junit.Assert.assertTrue(w.stillAfterS >= 2.0)
    }
}
