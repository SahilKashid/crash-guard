package dev.sahilkashid.crashguard.detection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class FeatureExtractorTest {
    private val hz = 400
    private val dt = 1_000_000_000L / hz
    private val cfg = DetectionConfig()

    private fun ringWith(build: (add: (V3) -> Unit) -> Unit): Pair<Vec3Ring, Long> {
        val r = Vec3Ring(8192)
        var t = 0L
        var triggerAt = -1L
        build { v -> t += dt; r.add(t, v.x.toFloat(), v.y.toFloat(), v.z.toFloat()); if (triggerAt < 0 && (v - V3(0.0, 0.0, GRAV)).norm > 2.5 * GRAV) triggerAt = t }
        return r to triggerAt
    }

    private val still = V3(0.0, 0.0, GRAV)

    @Test
    fun deltaVOfAHalfSineMatchesTheIntegral() {
        val (ring, t0) = ringWith { add ->
            repeat(800) { add(still) }
            val n = 40 // 100 ms
            for (i in 0 until n) add(still + V3(0.0, -6 * GRAV * sin(PI * (i + 0.5) / n), 0.0))
            repeat(1600) { add(still) }
        }
        val f = FeatureExtractor.impact(t0, ring, Vec3Ring(4), ScalarRing(4), emptyList(), cfg)
        val expected = 6 * GRAV * 0.1 * 2 / PI * 3.6
        assertEquals(expected, f.deltaVKmh, expected * 0.1)
        assertEquals(6.0, f.peakG, 0.05)
        assertTrue(f.durationMs in 70.0..110.0)
        assertTrue(f.horizontalFrac > 0.99)
        assertEquals(0.0, f.freeFallMs, 0.0)
    }

    @Test
    fun measuresFreeFallBeforeTheImpact() {
        val (ring, t0) = ringWith { add ->
            repeat(800) { add(still) }
            repeat(120) { add(V3(0.1, 0.0, 0.1)) } // 300 ms
            repeat(4) { add(still + V3(0.0, 0.0, 9 * GRAV)) }
            repeat(1600) { add(still) }
        }
        val f = FeatureExtractor.impact(t0, ring, Vec3Ring(4), ScalarRing(4), emptyList(), cfg)
        assertEquals(300.0, f.freeFallMs, 10.0)
        assertTrue(f.horizontalFrac < 0.1) // vertical hit
    }

    @Test
    fun orientationChangeAfterTippingOver() {
        val (ring, t0) = ringWith { add ->
            repeat(800) { add(still) }
            repeat(20) { add(still + V3(5 * GRAV, 0.0, 0.0)) }
            repeat(1600) { add(V3(GRAV, 0.0, 0.0)) } // now lying on its side
        }
        val f = FeatureExtractor.impact(t0, ring, Vec3Ring(4), ScalarRing(4), emptyList(), cfg)
        assertEquals(90.0, f.orientationDeg, 2.0)
    }

    @Test
    fun rotationIntegratesTheGyro() {
        val gyro = Vec3Ring(8192)
        var t = 0L
        repeat(1600) { t += dt; gyro.add(t, if (t in 1_000_000_000L..2_000_000_000L) Math.toRadians(180.0).toFloat() else 0f, 0f, 0f) }
        val (ring, _) = ringWith { add -> repeat(1600) { add(still) } }
        val f = FeatureExtractor.impact(1_200_000_000L, ring, gyro, ScalarRing(4), emptyList(), cfg)
        assertEquals(180.0, f.rotationDeg, 5.0)
    }

    @Test
    fun pressureRiseOverTheBaselineMedian() {
        val p = ScalarRing(1024)
        var t = 0L
        repeat(250) { t += 40_000_000L; p.add(t, 1013.0 + if (t in 6_200_000_000L..6_800_000_000L) 1.2 else 0.0) }
        val (ring, _) = ringWith { add -> repeat(100) { add(still) } }
        val f = FeatureExtractor.impact(6_000_000_000L, ring, Vec3Ring(4), p, emptyList(), cfg)
        assertEquals(1.2, f.pressureHpa!!, 0.01)
        val none = FeatureExtractor.impact(6_000_000_000L, ring, Vec3Ring(4), ScalarRing(4), emptyList(), cfg)
        assertNull(none.pressureHpa)
    }

    @Test
    fun soundPicksTheLoudestFrameAndItsShape() {
        val t0 = 5_000_000_000L
        val frames = (0 until 200).map { i ->
            val t = 1_000_000_000L + i * 32_000_000L
            if (t in t0..(t0 + 40_000_000L)) SoundFrame(t, -1.0, -6.0, 0.55, 0.45) else SoundFrame(t, -40.0, -50.0, 0.2, 0.05)
        }
        val (ring, _) = ringWith { add -> repeat(100) { add(still) } }
        val f = FeatureExtractor.impact(t0, ring, Vec3Ring(4), ScalarRing(4), frames, cfg)
        assertEquals(-1.0, f.loudnessDbfs!!, 0.0)
        assertTrue(f.soundShape!! > 0.8)
    }

    @Test
    fun stillnessStd() {
        val (ring, _) = ringWith { add -> repeat(400) { i -> add(still + V3(0.0, 0.0, 0.2 * cos(i * 0.3))) } }
        assertTrue(FeatureExtractor.magnitudeStdG(ring, 0, Long.MAX_VALUE)!! < 0.03)
    }
}
