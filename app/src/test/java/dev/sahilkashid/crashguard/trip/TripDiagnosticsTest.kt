package dev.sahilkashid.crashguard.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneId

class TripLogStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun appendsAndReadsInOrder() {
        val log = TripLogStore(tmp.newFile("log.txt"))
        log.append(TripLogEntry(1, "AR", "in_vehicle 80%"))
        log.append(TripLogEntry(2, "ERR", "Start refused"))
        assertEquals(listOf(TripLogEntry(1, "AR", "in_vehicle 80%"), TripLogEntry(2, "ERR", "Start refused")), log.read())
    }

    @Test
    fun survivesANewInstance() {
        val f = tmp.newFile("log.txt")
        TripLogStore(f).append(TripLogEntry(5, "BT", "Connected your car"))
        assertEquals(1, TripLogStore(f).read().size)
    }

    @Test
    fun trimsToTheNewest() {
        val log = TripLogStore(tmp.newFile("log.txt"), maxLines = 20, keepLines = 10)
        repeat(25) { log.append(TripLogEntry(it.toLong(), "LOC", "fix $it")) }
        val read = log.read()
        assertTrue(read.size in 10..20)
        assertEquals(24L, read.last().atMs)
    }

    @Test
    fun tabsAndNewlinesCannotBreakALine() {
        val log = TripLogStore(tmp.newFile("log.txt"))
        log.append(TripLogEntry(1, "ERR", "bad\tmessage\nsecond line"))
        assertEquals("bad message second line", log.read().single().text)
    }

    @Test
    fun garbageLinesAreSkippedAndClearEmpties() {
        val f = tmp.newFile("log.txt")
        f.writeText("not a line\n12\tAR\tok\n")
        val log = TripLogStore(f)
        assertEquals(1, log.read().size)
        log.clear()
        assertTrue(log.read().isEmpty())
    }

    @Test
    fun exportHasZonedTimes() {
        val text = TripLogStore.exportText(listOf(TripLogEntry(0, "AR", "x")), ZoneId.of("Asia/Kolkata"))
        assertEquals("1970-01-01 05:30:00 +05:30  AR    x", text)
    }
}

class DetectorStatusTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = 1_764_750_000_000L // 3 Dec 2025, 13:50 IST
    private val ok = DetectorInputs(
        autoOn = true, playServices = true, activityPermission = true, fineLocation = true, backgroundLocation = true,
        notifications = true, batteryUnrestricted = true, carChosen = false, bluetoothPermission = false,
        registeredAtMs = now - 60_000, registerOk = true, registerError = null,
        lastEventAtMs = now - 30_000, lastEventText = "ACT in_vehicle 80%", snoozed = false, driving = false, nowMs = now,
    )

    @Test
    fun healthy() {
        assertEquals(listOf("Watching · registered 1:49 PM", "Last signal 1:49 PM · ACT in_vehicle 80%"), DetectorStatus.lines(ok, zone))
    }

    @Test
    fun offSaysSoAndNothingElse() {
        assertEquals(listOf("Off · Driving mode is manual"), DetectorStatus.lines(ok.copy(autoOn = false), zone))
    }

    @Test
    fun registrationFailureAndMissingPermissionsShow() {
        val lines = DetectorStatus.lines(
            ok.copy(registerOk = false, registerError = "Physical activity not allowed", activityPermission = false,
                backgroundLocation = false, batteryUnrestricted = false, lastEventAtMs = -1),
            zone,
        )
        assertEquals("Not registered · Physical activity not allowed", lines[0])
        assertEquals("No signal received yet", lines[1])
        assertEquals("Missing: Physical activity, Location · all the time, Unrestricted battery", lines[2])
    }

    @Test
    fun bluetoothOnlyMattersWithACar() {
        assertFalse(DetectorStatus.missing(ok).contains("Nearby devices"))
        assertTrue(DetectorStatus.missing(ok.copy(carChosen = true)).contains("Nearby devices"))
    }

    @Test
    fun snoozedAndOlderTimes() {
        assertEquals("Paused until this trip ends", DetectorStatus.headline(ok.copy(snoozed = true), zone))
        assertEquals("2 Dec, 1:50 PM", DetectorStatus.time(now - 86_400_000L, now, zone))
    }
}

class TripNarrationTest {
    private val on = TripState(autoTrip = true)

    private fun outcome(s: TripState, e: TripEvent) = TripNarration.outcome(s, e, TripEngine.reduce(s, e, false))

    @Test
    fun saysWhyAVehicleSignalDidNotStart() {
        assertEquals("No start · auto trip detection is off", outcome(TripState(), TripEvent.ArEnter(1)))
        assertEquals(
            "No start · paused, you stopped Driving mode on this trip",
            outcome(on.copy(snoozed = true, snoozeAtMs = 0, lastMovingMs = 0), TripEvent.ArActivity(1_000, Activity.IN_VEHICLE, 90)),
        )
    }

    @Test
    fun saysWhatItStarted() {
        assertEquals("Speed check on for 3 min", outcome(on, TripEvent.ArEnter(1)))
        assertEquals(
            "No start · AR not sure enough (need 85% or a minute), and no confirmed speed",
            outcome(on.copy(probeAtMs = 0, probeUntilMs = 180_000), TripEvent.ArEnter(1)),
        )
        val moving = on.copy(windowAtMs = 1, windowKmh = 40.0, windowM = 400.0, windowSpanMs = 35_000)
        assertEquals("START · Moving at 40 km/h median over 35 s, 400 m", outcome(moving, TripEvent.Speed(2, 40.0)))
        assertEquals("START · Car Bluetooth connected", outcome(on, TripEvent.CarBluetooth(1, true)))
    }

    @Test
    fun quietForNoise() {
        assertNull(outcome(on, TripEvent.ArActivity(1, Activity.STILL, 90)))
        assertNull(outcome(on, TripEvent.Tick(1)))
    }
}

class StaleStateTest {
    @Test
    fun drivingWithoutAServiceIsStale() {
        assertTrue(TripCoordinator.isStale(savedDriving = true, serviceRunning = false, lastStartRequestMs = 0, nowMs = 60_000))
    }

    @Test
    fun aStartInProgressIsNot() {
        assertFalse(TripCoordinator.isStale(savedDriving = true, serviceRunning = false, lastStartRequestMs = 50_000, nowMs = 60_000))
        assertFalse(TripCoordinator.isStale(savedDriving = true, serviceRunning = true, lastStartRequestMs = 0, nowMs = 60_000))
        assertFalse(TripCoordinator.isStale(savedDriving = false, serviceRunning = false, lastStartRequestMs = 0, nowMs = 60_000))
    }
}
