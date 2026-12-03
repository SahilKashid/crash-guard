package dev.sahilkashid.crashguard.trip

/** Words for the trip detector log. Pure, so it is unit-tested. */
object TripNarration {
    fun event(e: TripEvent): String = when (e) {
        is TripEvent.AutoTrip -> "Auto trip detection ${if (e.on) "on" else "off"}"
        is TripEvent.ArEnter -> "AR: entered vehicle"
        is TripEvent.ArExit -> "AR: left vehicle"
        is TripEvent.ArActivity -> "AR: ${e.type.name.lowercase()} ${e.confidence}%"
        is TripEvent.Speed -> "Speed ${"%.0f".format(java.util.Locale.US, e.kmh)} km/h"
        is TripEvent.CarBluetooth -> "Car Bluetooth ${if (e.connected) "connected" else "disconnected"}"
        is TripEvent.CarMode -> "Car mode ${if (e.on) "on" else "off"}"
        is TripEvent.ManualStart -> "You started Driving mode"
        is TripEvent.ManualStop -> "You stopped Driving mode"
        is TripEvent.ServiceStopped -> "Driving mode ended"
        is TripEvent.Tick -> "Tick"
    }

    /** Whether this event could have started a trip, so the log should say why it didn't. */
    private fun couldStart(e: TripEvent) = when (e) {
        is TripEvent.ArEnter -> true
        is TripEvent.ArActivity -> e.type == Activity.IN_VEHICLE && e.confidence >= 50
        is TripEvent.Speed -> e.kmh >= 22
        is TripEvent.CarBluetooth -> e.connected
        is TripEvent.CarMode -> e.on
        else -> false
    }

    /** What the engine did with [e], or null when there's nothing worth a log line. */
    fun outcome(before: TripState, e: TripEvent, d: TripDecision): String? {
        d.actions.filterIsInstance<TripAction.Start>().firstOrNull()?.let { return "START · ${it.reason}" }
        d.actions.filterIsInstance<TripAction.Stop>().firstOrNull()?.let { return "STOP · ${it.reason}" }
        if (before.snoozed && !d.state.snoozed && d.state.autoTrip) return "Pause over · auto-start ready"
        if (d.actions.any { it == TripAction.Probe(true) }) return "Speed check on for 3 min"
        if (!couldStart(e)) return null
        return when {
            !d.state.autoTrip -> "No start · auto trip detection is off"
            d.state.snoozed -> "No start · paused, you stopped Driving mode on this trip"
            d.state.driving -> null
            e is TripEvent.Speed -> "No start yet · need ${22} km/h for 30 s"
            e is TripEvent.ArActivity -> "No start yet · need ${75}% or two readings"
            else -> null
        }
    }
}
