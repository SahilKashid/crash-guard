package dev.sahilkashid.crashguard.trip

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import dev.sahilkashid.crashguard.driving.DrivingService
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The field bug's wiring, end to end through SharedPreferences, the log and the service start. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TripCoordinatorRobolectricTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun reset() {
        app.getSharedPreferences("trip", Context.MODE_PRIVATE).edit { clear() }
        TripLog.clear(app)
        DrivingService.lastStartRequestMs = 0
    }

    private fun saved(s: TripState) = app.getSharedPreferences("trip", Context.MODE_PRIVATE).edit { putString("state", TripCodec.encode(s)) }

    private fun startedService() = shadowOf(app).nextStartedService?.component?.className == DrivingService::class.java.name

    @Test
    fun staleDrivingStateNoLongerBlocksTheNextTrip() {
        // Saved "driving" from a process that died, with no service running now.
        saved(TripState(autoTrip = true, driving = true, auto = true, startedAtMs = 0, lastMovingMs = 0, movedSinceStart = true))
        TripCoordinator.send(app, TripEvent.CarMode(System.currentTimeMillis(), true))
        assertTrue("Driving mode was started", startedService())
        val log = TripLog.entries(app).map { it.text }
        assertTrue(log.toString(), log.any { it.contains("wasn't running") })
        assertTrue(log.toString(), log.any { it.startsWith("Car mode on → START") })
    }

    @Test
    fun theOldStuckSnoozeIsClearedOnTheNextSignal() {
        saved(TripState(autoTrip = true, snoozed = true))
        TripCoordinator.send(app, TripEvent.CarMode(System.currentTimeMillis(), true))
        assertTrue(TripLog.entries(app).map { it.text }.toString(), startedService())
    }

    @Test
    fun anAutoStopLeavesNoNotificationBehind() {
        val now = System.currentTimeMillis()
        DrivingService.lastStartRequestMs = now // the service is "starting", so the state isn't stale
        saved(TripState(autoTrip = true, driving = true, auto = true, startedAtMs = now - 600_000, lastMovingMs = now - 600_000, movedSinceStart = true))
        TripCoordinator.send(app, TripEvent.Tick(now))
        assertTrue("stopped", !TripCoordinator.current(app).driving)
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        assertTrue("no trip-ended notification", shadowOf(nm).allNotifications.isEmpty())
        assertTrue(TripLog.entries(app).any { it.text.startsWith("Auto stop") })
    }

    @Test
    fun anIgnoredSignalIsExplained() {
        saved(TripState(autoTrip = false))
        TripCoordinator.send(app, TripEvent.ArEnter(System.currentTimeMillis()))
        assertTrue(TripLog.entries(app).any { it.text.endsWith("auto trip detection is off") })
    }
}
