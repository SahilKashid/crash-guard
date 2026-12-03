package dev.sahilkashid.crashguard.trip

import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Stores [TripState] as one JSON string. Unknown or missing fields fall back to defaults. */
object TripCodec {
    fun encode(s: TripState): String = JSONObject()
        .put("autoTrip", s.autoTrip).put("driving", s.driving).put("auto", s.auto)
        .put("startedAtMs", s.startedAtMs).put("movedSinceStart", s.movedSinceStart)
        .put("lastMovingMs", s.lastMovingMs).put("exitAtMs", s.exitAtMs).put("walkAtMs", s.walkAtMs)
        .put("bikeAtMs", s.bikeAtMs).put("vehicleHintAtMs", s.vehicleHintAtMs)
        .put("carBt", s.carBt).put("carMode", s.carMode).put("unlinkAtMs", s.unlinkAtMs)
        .put("snoozed", s.snoozed).put("snoozeAtMs", s.snoozeAtMs).put("runStartMs", s.runStartMs).put("runLastMs", s.runLastMs)
        .put("probeUntilMs", s.probeUntilMs)
        .toString()

    fun decode(raw: String?): TripState {
        if (raw.isNullOrBlank()) return TripState()
        return try {
            val j = JSONObject(raw)
            val d = TripState()
            TripState(
                autoTrip = j.optBoolean("autoTrip", d.autoTrip), driving = j.optBoolean("driving", d.driving),
                auto = j.optBoolean("auto", d.auto), startedAtMs = j.optLong("startedAtMs", d.startedAtMs),
                movedSinceStart = j.optBoolean("movedSinceStart", d.movedSinceStart),
                lastMovingMs = j.optLong("lastMovingMs", d.lastMovingMs), exitAtMs = j.optLong("exitAtMs", d.exitAtMs),
                walkAtMs = j.optLong("walkAtMs", d.walkAtMs), bikeAtMs = j.optLong("bikeAtMs", d.bikeAtMs),
                vehicleHintAtMs = j.optLong("vehicleHintAtMs", d.vehicleHintAtMs),
                carBt = j.optBoolean("carBt", d.carBt), carMode = j.optBoolean("carMode", d.carMode),
                unlinkAtMs = j.optLong("unlinkAtMs", d.unlinkAtMs), snoozed = j.optBoolean("snoozed", d.snoozed),
                snoozeAtMs = j.optLong("snoozeAtMs", d.snoozeAtMs),
                runStartMs = j.optLong("runStartMs", d.runStartMs), runLastMs = j.optLong("runLastMs", d.runLastMs),
                probeUntilMs = j.optLong("probeUntilMs", d.probeUntilMs),
            )
        } catch (_: Exception) {
            TripState()
        }
    }
}

/** A location fix reduced to what speed estimation needs. */
data class Fix(val atMs: Long, val lat: Double, val lon: Double, val accuracyM: Float?, val speedKmh: Double?)

/**
 * Speed from low-power fixes. Uses the fix's own speed when it has one; otherwise distance over time
 * against an older fix, only when the distance clearly beats both accuracy circles.
 */
object SpeedEstimator {
    const val MIN_SPAN_MS = 15_000L
    const val MAX_SPAN_MS = 120_000L

    fun estimate(history: List<Fix>, now: Fix): Double? {
        now.speedKmh?.let { return it }
        val accNow = now.accuracyM ?: return null
        val ref = history.lastOrNull { now.atMs - it.atMs in MIN_SPAN_MS..MAX_SPAN_MS && it.accuracyM != null } ?: return null
        val d = distanceM(ref.lat, ref.lon, now.lat, now.lon)
        if (d <= accNow + ref.accuracyM!!) return null
        return d / ((now.atMs - ref.atMs) / 1000.0) * 3.6
    }

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    fun encode(history: List<Fix>): String = history.joinToString(";") {
        "${it.atMs},${it.lat},${it.lon},${it.accuracyM ?: ""},${it.speedKmh ?: ""}"
    }

    fun decode(raw: String?): List<Fix> = raw.orEmpty().split(";").mapNotNull { r ->
        val p = r.split(",")
        if (p.size != 5) return@mapNotNull null
        try {
            Fix(p[0].toLong(), p[1].toDouble(), p[2].toDouble(), p[3].toFloatOrNull(), p[4].toDoubleOrNull())
        } catch (_: Exception) {
            null
        }
    }
}
