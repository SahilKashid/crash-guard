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
    fun oneShortcutNamedDrivingModeShowsTheCurrentState() {
        assertEquals("Driving mode · Off", DrivingShortcut.label(running = false))
        assertEquals("Driving mode · On", DrivingShortcut.label(running = true))
        assertEquals("toggle_driving", DrivingShortcut.ID)
    }

    @Test
    fun theSameShortcutTogglesBothWays() {
        // Off -> tap -> start; on -> tap -> stop. Same decision path, same shortcut id.
        var running = false
        val seen = mutableListOf<TileTap>()
        repeat(4) {
            val tap = TileLogic.tap(running = running, fineLocation = true)
            seen += tap
            running = tap == TileTap.START
        }
        assertEquals(listOf(TileTap.START, TileTap.STOP, TileTap.START, TileTap.STOP), seen)
    }

    @Test
    fun theToastSaysWhichWayItWent() {
        assertEquals("Driving mode on", DrivingShortcut.toast(runningAfter = true))
        assertEquals("Driving mode off", DrivingShortcut.toast(runningAfter = false))
    }

    @Test
    fun aTapWithoutPreciseLocationOpensTheAppInstead() {
        assertEquals(TileTap.OPEN_APP, TileLogic.tap(running = false, fineLocation = false))
    }
}

class DrivingTileTogglePathTest {
    @Test
    fun theTileRedrawsRightAfterATapInsteadOfWaitingForThePanelToReopen() {
        // Off -> tap: show On straight away. On -> tap: show Off straight away.
        assertEquals(TileLook(true, "On"), TileLogic.afterTap(TileLogic.tap(running = false, fineLocation = true)))
        assertEquals(TileLook(false, "Off"), TileLogic.afterTap(TileLogic.tap(running = true, fineLocation = true)))
        assertEquals(TileLook(false, "Off"), TileLogic.afterTap(TileLogic.tap(running = true, fineLocation = false)))
        // Missing permission opens the app and leaves the tile as it is.
        org.junit.Assert.assertNull(TileLogic.afterTap(TileLogic.tap(running = false, fineLocation = false)))
    }

    @Test
    fun repeatedTapsFlipTheTileLookEachTime() {
        var running = false
        val looks = mutableListOf<TileLook?>()
        repeat(4) {
            val tap = TileLogic.tap(running = running, fineLocation = true)
            looks += TileLogic.afterTap(tap)
            running = tap == TileTap.START
        }
        assertEquals(listOf(TileLook(true, "On"), TileLook(false, "Off"), TileLook(true, "On"), TileLook(false, "Off")), looks)
    }

    @Test
    fun tileTogglesBothWaysThroughTheSameDecisionAsTheShortcut() {
        var running = false
        val seen = mutableListOf<TileTap>()
        repeat(4) {
            val tap = TileLogic.tap(running = running, fineLocation = true)
            seen += tap
            running = tap == TileTap.START
        }
        assertEquals(listOf(TileTap.START, TileTap.STOP, TileTap.START, TileTap.STOP), seen)
        // Turning off never needs the permission; turning on without it opens the app.
        assertEquals(TileTap.STOP, TileLogic.tap(running = true, fineLocation = false))
        assertEquals(TileTap.OPEN_APP, TileLogic.tap(running = false, fineLocation = false))
    }

    @Test
    fun shortcutIconIsTheAdaptiveLogoAndShowsTheState() {
        assertEquals(dev.sahilkashid.crashguard.R.mipmap.ic_shortcut_driving_on, DrivingShortcut.iconRes(running = true))
        assertEquals(dev.sahilkashid.crashguard.R.mipmap.ic_shortcut_driving_off, DrivingShortcut.iconRes(running = false))
        org.junit.Assert.assertNotEquals(DrivingShortcut.iconRes(true), DrivingShortcut.iconRes(false))
    }
}
