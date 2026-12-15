package dev.sahilkashid.crashguard.tile

import dev.sahilkashid.crashguard.power.DriveStage

/** What the Quick Settings tile shows and what a tap does. Pure, so it can be tested. */
data class TileLook(val active: Boolean, val subtitle: String)

enum class TileTap {
    /** Driving mode is on: turn it off, like the in-app toggle. */
    STOP,
    /** Driving mode is off and precise location is granted: turn it on. */
    START,
    /** Precise location is missing: open the app, which asks for it (same check as the in-app toggle). */
    OPEN_APP,
}

object TileLogic {
    fun look(running: Boolean, stage: DriveStage?): TileLook = when {
        !running -> TileLook(false, "Off")
        stage == DriveStage.IDLE -> TileLook(true, "On · Idle")
        else -> TileLook(true, "On")
    }

    fun tap(running: Boolean, fineLocation: Boolean): TileTap = when {
        running -> TileTap.STOP
        fineLocation -> TileTap.START
        else -> TileTap.OPEN_APP
    }

    /** What the tile should show right after a tap, before the service has caught up. Null: nothing changes. */
    fun afterTap(tap: TileTap): TileLook? = when (tap) {
        TileTap.START -> look(running = true, stage = null)
        TileTap.STOP -> look(running = false, stage = null)
        TileTap.OPEN_APP -> null
    }
}
