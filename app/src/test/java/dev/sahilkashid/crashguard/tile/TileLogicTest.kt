package dev.sahilkashid.crashguard.tile

import dev.sahilkashid.crashguard.power.DriveStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TileLogicTest {
    @Test
    fun offWhenDrivingModeIsNotRunning() {
        val l = TileLogic.look(running = false, stage = DriveStage.VEHICLE)
        assertFalse(l.active)
        assertEquals("Off", l.subtitle)
    }

    @Test
    fun onShowsVehicleOrIdle() {
        assertEquals(TileLook(true, "On"), TileLogic.look(true, DriveStage.VEHICLE))
        assertEquals(TileLook(true, "On · Idle"), TileLogic.look(true, DriveStage.IDLE))
        assertEquals("just started, no tier yet", TileLook(true, "On"), TileLogic.look(true, null))
        assertTrue(TileLogic.look(true, null).active)
    }

    @Test
    fun tapsFollowTheInAppToggleAndItsPermissionCheck() {
        assertEquals(TileTap.STOP, TileLogic.tap(running = true, fineLocation = true))
        assertEquals(TileTap.STOP, TileLogic.tap(running = true, fineLocation = false))
        assertEquals(TileTap.START, TileLogic.tap(running = false, fineLocation = true))
        assertEquals(TileTap.OPEN_APP, TileLogic.tap(running = false, fineLocation = false))
    }
}

class DrivingShortcutTest {
    @Test
    fun theShortcutLabelIsTheActionItWillTake() {
        assertEquals("Start Driving mode", DrivingShortcut.label(running = false))
        assertEquals("Stop Driving mode", DrivingShortcut.label(running = true))
    }
}
