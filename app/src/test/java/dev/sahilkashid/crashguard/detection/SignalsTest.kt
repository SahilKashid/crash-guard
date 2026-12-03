package dev.sahilkashid.crashguard.detection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SignalsTest {
    private fun tone(hz: Double, amp: Double = 20_000.0) =
        ShortArray(SoundAnalyzer.FRAME) { (amp * sin(2 * PI * hz * it / 16_000)).toInt().toShort() }

    @Test
    fun highToneLandsInTheHighBand() {
        val f = SoundAnalyzer.analyze(0, tone(5_000.0), SoundAnalyzer.FRAME, 16_000)
        assertTrue(f.highRatio > 0.9)
        assertTrue(f.lowRatio < 0.05)
    }

    @Test
    fun lowToneLandsInTheLowBand() {
        val f = SoundAnalyzer.analyze(0, tone(120.0), SoundAnalyzer.FRAME, 16_000)
        assertTrue(f.lowRatio > 0.8)
    }

    @Test
    fun loudnessInDbfs() {
        assertEquals(0.0, SoundAnalyzer.dbfs(32768.0), 1e-9)
        assertEquals(-6.02, SoundAnalyzer.dbfs(16384.0), 0.01)
        assertEquals(-120.0, SoundAnalyzer.dbfs(0.0), 0.0)
        val f = SoundAnalyzer.analyze(0, tone(1_000.0, 32_000.0), SoundAnalyzer.FRAME, 16_000)
        assertTrue(f.peakDbfs > -0.5)
    }

    @Test
    fun crashShapeNeedsAnOnset() {
        val loud = SoundFrame(0, -1.0, -6.0, 0.5, 0.4)
        assertTrue(SoundAnalyzer.crashShape(loud, -50.0) > SoundAnalyzer.crashShape(loud, -10.0))
    }

    @Test
    fun fftOfAnImpulseIsFlat() {
        val re = DoubleArray(8).also { it[0] = 1.0 }
        val im = DoubleArray(8)
        SoundAnalyzer.fft(re, im)
        re.forEach { assertEquals(1.0, it, 1e-12) }
        im.forEach { assertEquals(0.0, it, 1e-12) }
    }

    @Test
    fun ringBufferKeepsTheNewestInOrder() {
        val r = Vec3Ring(4)
        for (i in 1..6) r.add(i.toLong(), i.toFloat(), 0f, 0f)
        assertEquals(4, r.size)
        assertEquals(3L, r.time(0))
        assertEquals(6f, r.x(3))
        val seen = mutableListOf<Long>()
        r.forRange(4, 5) { seen += r.time(it) }
        assertEquals(listOf(4L, 5L), seen)
        val s = ScalarRing(2)
        s.add(1, 1.0); s.add(2, 2.0); s.add(3, 3.0)
        assertEquals(listOf(2.0, 3.0), s.valuesIn(0, 10))
    }

    private val g = V3(0.0, 0.0, GRAV)

    @Test
    fun headingAxisLearnsAndLabelsImpacts() {
        val h = HeadingAxis()
        assertNull(h.axis())
        repeat(4) { h.observe(g, V3(0.0, 2.0, 0.0), 2.0) }   // speeding up: forward is +y
        repeat(2) { h.observe(g, V3(0.0, -3.0, 0.0), -3.0) } // braking agrees
        assertEquals(1.0, h.axis()!!.y, 0.01)
        assertEquals("front", h.direction(V3(0.0, -5.0, 0.0), g))
        assertEquals("rear", h.direction(V3(0.0, 5.0, 0.0), g))
        assertEquals("side", h.direction(V3(5.0, 0.3, 0.0), g))
        assertTrue(h.lateralness(V3(5.0, 0.0, 0.0), g)!! > 0.99)
        assertTrue(h.lateralness(V3(0.0, 5.0, 0.0), g)!! < 0.01)
    }

    @Test
    fun headingAxisIgnoresGentleChangesAndResetsOnRemount() {
        val h = HeadingAxis()
        repeat(5) { h.observe(g, V3(0.0, 0.5, 0.0), 0.5) }
        assertNull(h.axis())
        repeat(4) { h.observe(g, V3(0.0, 2.0, 0.0), 2.0) }
        assertTrue(h.axis() != null)
        h.observe(V3(GRAV, 0.0, 0.0), V3.ZERO, 0.0) // phone moved to another mount
        assertNull(h.axis())
    }
}
