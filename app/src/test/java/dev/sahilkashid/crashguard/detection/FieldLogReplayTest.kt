package dev.sahilkashid.crashguard.detection

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every candidate in Sahil's 0.1.1 event log (7–9 Dec, versionCode 7–8; 123 events), replayed through the
 * current decision with the gate and vehicle speed each one recorded. He has never had a real crash,
 * so none of them may fire, on any sensitivity. Two of them fired in the field.
 */
class FieldLogReplayTest {
    private fun JSONObject.d(k: String): Double? = if (isNull(k) || !has(k)) null else getDouble(k)

    private class Logged(val label: String, val sensitivity: Sensitivity, val fired: Boolean, val probability: Double, val features: CrashFeatures)

    private val log: List<Logged> by lazy {
        val text = javaClass.getResourceAsStream("/field-0.1.1-events.json")!!.bufferedReader().readText()
        val a = JSONArray(text)
        List(a.length()) { i ->
            val o = a.getJSONObject(i)
            val j = o.getJSONObject("features")
            Logged(
                o.getString("label"), Sensitivity.valueOf(o.getString("sensitivity")), o.getBoolean("fired"), o.getDouble("probability"),
                CrashFeatures(
                    trigger = j.getString("trigger"), peakG = j.getDouble("peakG"), deltaVKmh = j.getDouble("deltaVKmh"),
                    jerkGps = j.getDouble("jerkGps"), durationMs = j.getDouble("durationMs"), horizontalFrac = j.getDouble("horizontalFrac"),
                    lateral = j.d("lateral"), direction = j.getString("direction"), rotationDeg = j.getDouble("rotationDeg"),
                    orientationDeg = j.getDouble("orientationDeg"), freeFallMs = j.getDouble("freeFallMs"), pressureHpa = j.d("pressureHpa"),
                    loudnessDbfs = j.d("loudnessDbfs"), soundShape = j.d("soundShape"), speedAtImpactKmh = j.d("speedAtImpactKmh"),
                    speedAfterKmh = j.d("speedAfterKmh"), movingAfterKmh = j.d("movingAfterKmh"), speedDropFrac = j.d("speedDropFrac"),
                    headingChangeDeg = j.d("headingChangeDeg"), stillAfterS = j.getDouble("stillAfterS"),
                    secondaryImpacts = j.getInt("secondaryImpacts"), inVehicle = j.getBoolean("inVehicle"), gatePassed = j.getBoolean("gatePassed"),
                    accelHz = j.getDouble("accelHz"), gyroAvailable = j.getBoolean("gyroAvailable"),
                    yawDeg = j.d("yawDeg") ?: 0.0, turn = j.d("turn") ?: 0.0, tiltNowDeg = j.d("tiltNowDeg"),
                    genuineImpact = j.optBoolean("genuineImpact"), corroboration = j.optInt("corroboration"),
                    vehicleSpeedKmh = j.d("vehicleSpeedKmh"), onFoot = if (j.isNull("onFoot")) null else j.getString("onFoot"),
                ),
            )
        }
    }

    private fun decide(e: Logged, s: Sensitivity) = CrashDecision.decide(e.features, DetectionConfig(sensitivity = s))

    @Test
    fun theLogIsWhatWeThinkItIs() {
        assertEquals(123, log.size)
        assertEquals(listOf("7 Dec 17:59:53 IST", "9 Dec 11:55:00 IST"), log.filter { it.fired }.map { it.label })
    }

    @Test
    fun noLoggedCandidateFiresOnAnyLevel() {
        for (e in log) for (s in Sensitivity.entries) {
            val d = decide(e, s)
            assertFalse("${e.label} on ${s.label}: ${d.verdict} p=${d.score.probability}", d.fire)
        }
    }

    @Test
    fun theNineDecemberAlarm() {
        // 11:55:00 IST: a 5.5 g, 1,770 g/s knock at 1.5 km/h while the car crawled (10 km/h at best in the 10 s before),
        // six seconds after another candidate in which the phone had already flipped 364° with three knocks.
        val e = log.single { it.label == "9 Dec 11:55:00 IST" }
        val f = e.features
        assertEquals(Sensitivity.LOW, e.sensitivity)
        assertTrue("the gate was open and it was a genuine impact with corroboration, so 0.1.1 fired", f.gatePassed && f.genuineImpact && f.corroboration >= 2 && e.probability >= 0.85)
        assertTrue("crawling pace", (f.vehicleSpeedKmh ?: 99.0) < 25.0)
        assertTrue("without the handled-phone rule it fires, as it did in the field",
            CrashDecision.decide(f, DetectionConfig(sensitivity = Sensitivity.LOW, tumbleRotationDeg = 1e9)).fire)
        val d = decide(e, Sensitivity.LOW)
        assertFalse(d.fire)
        assertTrue(d.tumble)
        assertEquals("phone handled, no vehicle speed", d.verdict)
        for (s in Sensitivity.entries) assertFalse(s.label, decide(e, s).fire)
        // The same hit at speed is still a crash: the phone turning over at 50 km/h is a rollover or a spin-out.
        val atSpeed = f.copy(vehicleSpeedKmh = 50.0, speedAtImpactKmh = 50.0, speedAfterKmh = 0.0, movingAfterKmh = 0.0, speedDropFrac = 1.0)
        assertTrue(CrashDecision.decide(atSpeed, DetectionConfig(sensitivity = Sensitivity.LOW)).fire)
    }

    @Test
    fun theNeighbouringHandlingCandidatesAlsoStayQuiet() {
        for (label in listOf("9 Dec 11:54:54 IST", "9 Dec 11:56:54 IST")) {
            val e = log.single { it.label == label }
            for (s in Sensitivity.entries) assertFalse("$label ${s.label}", decide(e, s).fire)
        }
    }
}
