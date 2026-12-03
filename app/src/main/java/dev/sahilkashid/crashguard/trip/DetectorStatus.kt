package dev.sahilkashid.crashguard.trip

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Everything the Settings "Detector status" line looks at. */
data class DetectorInputs(
    val autoOn: Boolean,
    val playServices: Boolean,
    val activityPermission: Boolean,
    val fineLocation: Boolean,
    val backgroundLocation: Boolean,
    val notifications: Boolean,
    val batteryUnrestricted: Boolean,
    val carChosen: Boolean,
    val bluetoothPermission: Boolean,
    val registeredAtMs: Long,
    val registerOk: Boolean?,
    val registerError: String?,
    val lastEventAtMs: Long,
    val lastEventText: String?,
    val snoozed: Boolean,
    val driving: Boolean,
    val nowMs: Long,
)

/** Turns [DetectorInputs] into a few short lines. Pure, so it is unit-tested. */
object DetectorStatus {
    /** Missing things that stop auto trip detection from starting Driving mode, most important first. */
    fun missing(i: DetectorInputs): List<String> = buildList {
        if (!i.playServices) add("Google Play services")
        if (!i.activityPermission) add("Physical activity")
        if (!i.fineLocation) add("Precise location")
        if (!i.backgroundLocation) add("Location · all the time")
        if (!i.batteryUnrestricted) add("Unrestricted battery")
        if (!i.notifications) add("Notifications")
        if (i.carChosen && !i.bluetoothPermission) add("Nearby devices")
    }

    fun headline(i: DetectorInputs, zone: ZoneId = ZoneId.systemDefault()): String = when {
        !i.autoOn -> "Off · Driving mode is manual"
        i.registerOk == false -> "Not registered · ${i.registerError ?: "Play services refused"}"
        i.registeredAtMs < 0 -> "Not registered yet"
        i.driving -> "Driving mode on · registered ${time(i.registeredAtMs, i.nowMs, zone)}"
        i.snoozed -> "Paused until this trip ends"
        else -> "Watching · registered ${time(i.registeredAtMs, i.nowMs, zone)}"
    }

    fun lines(i: DetectorInputs, zone: ZoneId = ZoneId.systemDefault()): List<String> = buildList {
        add(headline(i, zone))
        if (!i.autoOn) return@buildList
        add(
            if (i.lastEventAtMs < 0) "No signal received yet"
            else "Last signal ${time(i.lastEventAtMs, i.nowMs, zone)} · ${i.lastEventText.orEmpty()}",
        )
        missing(i).takeIf { it.isNotEmpty() }?.let { add("Missing: ${it.joinToString(", ")}") }
    }

    /** "2:05 PM" today, "3 Dec, 2:05 PM" otherwise. */
    fun time(atMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val at = Instant.ofEpochMilli(atMs).atZone(zone)
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val pattern = if (at.toLocalDate() == now.toLocalDate()) "h:mm a" else "d MMM, h:mm a"
        return DateTimeFormatter.ofPattern(pattern, Locale.US).format(at)
    }
}
