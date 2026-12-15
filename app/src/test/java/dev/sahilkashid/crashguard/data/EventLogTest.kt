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

class EventLogAppendTest {
    private fun record(i: Int) = EventRecord(
        atMs = 1_000L + i, fired = false, verdict = "below threshold", probability = 0.1, z = -2.0, sensitivity = "LOW",
        features = linkedMapOf("peakG" to 3.0), contributions = linkedMapOf("peak" to 0.1),
    )

    @Test
    fun appendsWithoutRewritingUntilTheSlackIsUsed() {
        val f = File.createTempFile("events", ".jsonl").apply { delete() }
        val log = EventLog(f, cap = 10)
        for (i in 1..10) log.append(record(i))
        val ino = java.nio.file.Files.getAttribute(f.toPath(), "unix:ino")
        for (i in 11..60) log.append(record(i))
        assertEquals("same file: appended, not replaced", ino, java.nio.file.Files.getAttribute(f.toPath(), "unix:ino"))
        assertEquals(10, log.read().size)
        assertEquals(1060L, log.read().first().atMs)
        log.append(record(61))
        assertEquals(10, log.read().size)
        assertEquals(1061L, log.read().first().atMs)
        assertEquals(1052L, log.read().last().atMs)
        // A fresh instance counts the file again.
        val again = EventLog(f, cap = 10)
        again.append(record(62))
        assertEquals(1062L, again.read().first().atMs)
        assertEquals(10, again.read().size)
    }
}
