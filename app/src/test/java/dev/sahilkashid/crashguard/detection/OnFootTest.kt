package dev.sahilkashid.crashguard.detection

import dev.sahilkashid.crashguard.driving.VehicleContext
import dev.sahilkashid.crashguard.trip.Activity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class OnFootTest {
    private fun ring(seconds: Double, hz: Int = 200, sample: (Double) -> Double): Vec3Ring {
        val r = Vec3Ring(hz * 12)
        val n = (seconds * hz).toInt()
        for (i in 0 until n) {
            val t = i.toDouble() / hz
            r.add(1_000_000_000L + (t * 1e9).toLong(), 0f, 0f, (GRAV * sample(t)).toFloat())
        }
        return r
    }

    private fun footfalls(cadence: Double, peakG: Double) = { t: Double ->
        val ph = t % (1 / cadence)
        1.0 + if (ph < 0.1) peakG * sin(PI * ph / 0.1) else -0.1
    }

    private fun cadence(r: Vec3Ring) = FeatureExtractor.gaitCadence(r, 1_000_000_000L, 1_000_000_000L + 6_000_000_000L)

    @Test
    fun runningAndWalkingRhythmsAreRecognised() {
        assertEquals(2.8, cadence(ring(6.0, sample = footfalls(2.8, 2.0)))!!, 0.2)
        assertEquals(1.9, cadence(ring(6.0, sample = footfalls(1.9, 0.6)))!!, 0.2)
    }

    @Test
    fun aCarRideIsNotAGait() {
        assertNull("smooth driving", cadence(ring(6.0) { t -> 1.0 + 0.05 * sin(2 * PI * 11 * t) }))
        assertNull("one pothole", cadence(ring(6.0) { t -> 1.0 + if (t in 3.0..3.05) 2.0 else 0.0 }))
        // Irregular bumps aren't a rhythm.
        val bumps = listOf(0.4, 0.7, 1.9, 2.1, 3.6, 4.9, 5.0, 5.8)
        assertNull("rough road", cadence(ring(6.0) { t -> 1.0 + if (bumps.any { t in it..(it + 0.04) }) 0.8 else 0.0 }))
    }

    @Test
    fun beingOnFootEndsAStaleInVehicle() {
        VehicleContext.activity(Activity.IN_VEHICLE, 90, 1_000)
        assertTrue(VehicleContext.inVehicle.value)
        VehicleContext.activity(Activity.STILL, 90, 2_000)
        assertTrue("still at a light keeps it", VehicleContext.inVehicle.value)
        VehicleContext.activity(Activity.RUNNING, 70, 3_000)
        assertFalse(VehicleContext.inVehicle.value)
        assertEquals(3_000L, VehicleContext.onFootAtMs.value)
    }

    @Test
    fun theDecisionNeedsVehicleSpeedForRotation() {
        val f = CrashFeatures(
            trigger = "rotation", peakG = 6.5, deltaVKmh = 14.0, jerkGps = 420.0, durationMs = 260.0, horizontalFrac = 0.4,
            lateral = null, direction = "unknown", rotationDeg = 494.0, orientationDeg = 131.0, freeFallMs = 0.0, pressureHpa = null,
            loudnessDbfs = null, soundShape = null, speedAtImpactKmh = 2.6, speedAfterKmh = 4.0, movingAfterKmh = 4.0, speedDropFrac = null,
            headingChangeDeg = null, stillAfterS = 5.0, secondaryImpacts = 2, inVehicle = true, gatePassed = true,
            accelHz = 400.0, gyroAvailable = true, tiltNowDeg = 131.0,
        )
        val slow = CrashDecision.decide(f.copy(vehicleSpeedKmh = 3.0), DetectionConfig(sensitivity = Sensitivity.LOW))
        assertFalse(slow.confirmedRollover)
        assertFalse(slow.fire)
        val fast = CrashDecision.decide(f.copy(vehicleSpeedKmh = 50.0, speedAtImpactKmh = 50.0, speedAfterKmh = 0.0, movingAfterKmh = 0.0, speedDropFrac = 1.0), DetectionConfig(sensitivity = Sensitivity.LOW))
        assertTrue(fast.confirmedRollover)
        assertTrue("the same roll at 50 km/h is a crash", fast.fire)
        assertNotNull(CrashDecision.decide(f.copy(onFoot = "gait 2.8 steps/s"), DetectionConfig()).verdict)
        assertFalse(CrashDecision.decide(f.copy(vehicleSpeedKmh = 50.0, onFoot = "gait 2.8 steps/s"), DetectionConfig()).fire)
    }
}
