package dev.sahilkashid.crashguard.alert

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A location fix reduced to what the message needs. */
data class Fix(val lat: Double, val lng: Double, val accuracyM: Float?, val ageMs: Long)

object EmergencyMessage {
    private val timeFormat = DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a z", Locale.US)

    fun mapsLink(fix: Fix): String =
        String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", fix.lat, fix.lng)

    fun build(fix: Fix?, nowEpochMs: Long, zone: ZoneId, dryRun: Boolean = false): String {
        val time = timeFormat.format(Instant.ofEpochMilli(nowEpochMs).atZone(zone))
        val prefix = if (dryRun) "[TEST, not real] " else ""
        val where = if (fix == null) {
            "Location unavailable."
        } else {
            val parts = buildList {
                fix.accuracyM?.let { add("±${it.toInt()} m") }
                if (fix.ageMs >= 60_000) add("${fix.ageMs / 60_000} min old")
            }
            val detail = if (parts.isEmpty()) "" else " (${parts.joinToString(", ")})"
            "Location$detail: ${mapsLink(fix)}"
        }
        return "${prefix}CRASH GUARD: possible car crash detected on my phone at $time. " +
            "I did not respond to the alert. $where Crash Guard is calling my contacts now, please pick up."
    }
}

object EmergencyNumbers {
    /** Common emergency numbers. Android will not let a normal app auto-dial these. */
    private val known = setOf("112", "100", "101", "102", "108", "911", "999", "000", "110", "119", "1091", "1098")

    fun isLikelyEmergency(number: String): Boolean {
        val digits = number.filter { it.isDigit() }
        return digits in known
    }
}
