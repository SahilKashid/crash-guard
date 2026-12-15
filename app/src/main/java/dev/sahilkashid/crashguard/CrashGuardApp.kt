package dev.sahilkashid.crashguard

import android.app.Application
import dev.sahilkashid.crashguard.alert.Notifications
import dev.sahilkashid.crashguard.tile.DrivingShortcut
import dev.sahilkashid.crashguard.data.EventLog
import dev.sahilkashid.crashguard.data.SettingsRepository
import dev.sahilkashid.crashguard.trip.TripCoordinator
import dev.sahilkashid.crashguard.trip.TripEvent
import dev.sahilkashid.crashguard.trip.TripLog
import dev.sahilkashid.crashguard.driving.AutoStart
import dev.sahilkashid.crashguard.driving.CarLink
import dev.sahilkashid.crashguard.driving.TripWatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.File

class CrashGuardApp : Application() {
    lateinit var settings: SettingsRepository
        private set

    lateinit var events: EventLog
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = SettingsRepository(this)
        events = EventLog(File(filesDir, "events.jsonl"))
        Notifications.ensureChannels(this)
        DrivingShortcut.update(this)
        // v0.1.0 left a "Trip ended" note behind; nothing posts it any more.
        Notifications.cancel(this, Notifications.ID_TRIP_END)
        // Keep trip detection's copy of the setting in step with Settings (e.g. after Reset or a restore).
        val app = this
        CoroutineScope(Dispatchers.Default).launch {
            var first = true
            settings.settings.distinctUntilChanged { a, b ->
                a.autoStart == b.autoStart && a.tripWatcher == b.tripWatcher && a.carBtAddress == b.carBtAddress
            }.collect { s ->
                val on = s.autoStart
                if (TripCoordinator.current(app).autoTrip != on) TripCoordinator.send(app, TripEvent.AutoTrip(System.currentTimeMillis(), on))
                // Every process start: make sure the registrations exist (Play services or the phone may have
                // dropped them). Cheap, and throttled so broadcast-woken processes don't re-register each time.
                if (on && (!first || System.currentTimeMillis() - TripLog.diag(app).registeredAtMs > REREGISTER_MS || TripLog.diag(app).registerOk != true)) {
                    AutoStart.register(app, if (first) "app start" else "setting")
                }
                TripWatcher.sync(app, s, if (first) "app start" else "setting")
                // A saved "car connected" from before a restart, or for a car no longer picked, is re-checked.
                CarLink.verify(app, s.carBtAddress, if (first) "app start" else "car changed")
                first = false
            }
        }
    }

    companion object {
        private const val REREGISTER_MS = 60 * 60_000L

        lateinit var instance: CrashGuardApp
            private set
    }
}
