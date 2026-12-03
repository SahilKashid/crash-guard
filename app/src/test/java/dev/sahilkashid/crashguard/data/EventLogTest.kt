package dev.sahilkashid.crashguard.data

import dev.sahilkashid.crashguard.BuildConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EventLogTest {
    private fun record(i: Int, fired: Boolean = false) = EventRecord(
        atMs = 1_000L + i, fired = fired, verdict = if (fired) "fired" else "below threshold",
        probability = 0.42, z = -0.3, sensitivity = "NORMAL",
        features = linkedMapOf("peakG" to 6.5, "direction" to "front", "pressureHpa" to null, "secondaryImpacts" to 1),
        contributions = linkedMapOf("peak" to 1.45, "freeFall" to -5.0, "deltaV" to 2.1, "jerk" to 0.0),
    )

    @Test
    fun jsonRoundTrip() {
        val r = record(1, fired = true)
        val back = EventCodec.fromJson(EventCodec.toJson(r).toString())!!
        assertEquals(r.atMs, back.atMs)
        assertEquals(r.fired, back.fired)
        assertEquals(r.verdict, back.verdict)
        assertEquals(6.5, back.features["peakG"])
        assertEquals("front", back.features["direction"])
        assertTrue(back.features.containsKey("pressureHpa"))
        assertEquals(null, back.features["pressureHpa"])
        assertEquals(r.contributions, back.contributions)
    }

    @Test
    fun brokenLinesAreSkipped() {
        assertEquals(null, EventCodec.fromJson("{not json"))
    }

    @Test
    fun logIsCappedAndNewestFirst() {
        val f = File.createTempFile("events", ".jsonl").apply { delete() }
        val log = EventLog(f, cap = 3)
        for (i in 1..5) log.append(record(i))
        val read = log.read()
        assertEquals(listOf(1005L, 1004L, 1003L), read.map { it.atMs })
        val exported = JSONObject(log.exportJson())
        assertEquals("Crash Guard", exported.getString("app"))
        assertEquals(BuildConfig.VERSION_NAME, exported.getString("version"))
        assertEquals(3, exported.getJSONArray("events").length())
        log.clear()
        assertTrue(log.read().isEmpty())
    }

    @Test
    fun topReasonsRankByMagnitude() {
        assertEquals(listOf("freeFall", "deltaV", "peak"), record(0).topReasons().map { it.first })
    }
}
