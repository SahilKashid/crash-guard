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
        .put("probeAtMs", s.probeAtMs).put("stepsAtMs", s.stepsAtMs).put("footAtMs", s.footAtMs).put("stillAtMs", s.stillAtMs).put("vehicleSeenAtMs", s.vehicleSeenAtMs)
        .put("arStrongAtMs", s.arStrongAtMs).put("arRunStartMs", s.arRunStartMs).put("arRunLastMs", s.arRunLastMs)
        .put("windowAtMs", s.windowAtMs).put("windowKmh", s.windowKmh).put("windowM", s.windowM).put("windowSpanMs", s.windowSpanMs)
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
                probeAtMs = j.optLong("probeAtMs", d.probeAtMs), stepsAtMs = j.optLong("stepsAtMs", d.stepsAtMs), footAtMs = j.optLong("footAtMs", d.footAtMs), stillAtMs = j.optLong("stillAtMs", d.stillAtMs),
                vehicleSeenAtMs = j.optLong("vehicleSeenAtMs", d.vehicleSeenAtMs),
                arStrongAtMs = j.optLong("arStrongAtMs", d.arStrongAtMs),
                arRunStartMs = j.optLong("arRunStartMs", d.arRunStartMs), arRunLastMs = j.optLong("arRunLastMs", d.arRunLastMs),
                windowAtMs = j.optLong("windowAtMs", d.windowAtMs), windowKmh = j.optDouble("windowKmh", d.windowKmh),
                windowM = j.optDouble("windowM", d.windowM), windowSpanMs = j.optLong("windowSpanMs", d.windowSpanMs),
            )
        } catch (_: Exception) {
            TripState()
        }
    }
}

/** A location fix reduced to what speed estimation needs. */
data class Fix(
    val atMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float?,
    val speedKmh: Double?,
    val speedAccKmh: Double? = null,
)

/** One fix folded into the history: what to keep, the fix's speed, and the verified window if any. */
data class Ingest(val kept: List<Fix>, val kmh: Double?, val window: SpeedWindow?, val windowWhy: String?)

/**
 * Speed from low-power fixes. Uses the fix's own speed when it has one; otherwise distance over time
 * against an older fix, only when the distance clearly beats both accuracy circles.
 */
object SpeedEstimator {
    const val MIN_SPAN_MS = 15_000L
    const val MAX_SPAN_MS = 120_000L
    /** Only fixes this accurate count towards a start. */
    const val WINDOW_MAX_ACCURACY_M = 20f
    /** A fix's own speed is trusted for the window when its speed accuracy is this good (or unknown). */
    const val WINDOW_MAX_SPEED_ACC_KMH = 7.2
    /** The median is over this trailing span, so it says what the last half-minute looked like. */
    const val WINDOW_MS = 35_000L
    const val WINDOW_MIN_SPAN_MS = 20_000L
    const val WINDOW_MIN_FIXES = 3
    private const val KEEP = 24

    /** Adds [fix] to [history] (oldest first) and evaluates it, as the trip coordinator does for every idle fix. */
    fun ingest(history: List<Fix>, fix: Fix): Ingest? {
        if (history.lastOrNull()?.atMs?.let { it >= fix.atMs } == true) return null
        val kept = (history + fix).filter { fix.atMs - it.atMs <= MAX_SPAN_MS }.takeLast(KEEP)
        val (w, why) = window(kept)
        return Ingest(kept, estimate(history, fix), w, why)
    }

    /**
     * Verified travel over the last [WINDOW_MS] from accurate fixes: each fix's speed (its own, if its
     * speed accuracy is good, else from the distance to the previous accurate fix), the median of those,
     * and the straight-line distance from first to last. Null, with the reason, when it can't be trusted.
     */
    fun window(fixes: List<Fix>): Pair<SpeedWindow?, String?> {
        val now = fixes.lastOrNull()?.atMs ?: return null to "no fixes"
        val good = fixes.filter {
            now - it.atMs <= WINDOW_MS && it.accuracyM != null && it.accuracyM <= WINDOW_MAX_ACCURACY_M
        }
        if (good.size < WINDOW_MIN_FIXES) return null to "${good.size} accurate fixes (±${WINDOW_MAX_ACCURACY_M.toInt()} m) in the last minute"
        val span = good.last().atMs - good.first().atMs
        if (span < WINDOW_MIN_SPAN_MS) return null to "accurate fixes span only ${span / 1000} s"
        val speeds = good.mapIndexed { i, f ->
            val own = f.speedKmh?.takeIf { f.speedAccKmh == null || f.speedAccKmh <= WINDOW_MAX_SPEED_ACC_KMH }
            own ?: if (i > 0) {
                val p = good[i - 1]
                val dt = (f.atMs - p.atMs) / 1000.0
                if (dt > 0) distanceM(p.lat, p.lon, f.lat, f.lon) / dt * 3.6 else null
            } else null
        }.filterNotNull().sorted()
        if (speeds.isEmpty()) return null to "no usable speeds"
        val median = if (speeds.size % 2 == 1) speeds[speeds.size / 2] else (speeds[speeds.size / 2 - 1] + speeds[speeds.size / 2]) / 2
        val d = distanceM(good.first().lat, good.first().lon, good.last().lat, good.last().lon)
        return SpeedWindow(median, d, span, good.size) to null
    }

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
        "${it.atMs},${it.lat},${it.lon},${it.accuracyM ?: ""},${it.speedKmh ?: ""},${it.speedAccKmh ?: ""}"
    }

    fun decode(raw: String?): List<Fix> = raw.orEmpty().split(";").mapNotNull { r ->
        val p = r.split(",")
        if (p.size != 5 && p.size != 6) return@mapNotNull null
        try {
            Fix(p[0].toLong(), p[1].toDouble(), p[2].toDouble(), p[3].toFloatOrNull(), p[4].toDoubleOrNull(), p.getOrNull(5)?.toDoubleOrNull())
        } catch (_: Exception) {
            null
        }
    }
}
