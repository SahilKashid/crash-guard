package dev.sahilkashid.crashguard

import android.app.Application
import dev.sahilkashid.crashguard.alert.Notifications
import dev.sahilkashid.crashguard.data.EventLog
import dev.sahilkashid.crashguard.data.SettingsRepository
import dev.sahilkashid.crashguard.trip.TripCoordinator
import dev.sahilkashid.crashguard.trip.TripEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
        // Keep trip detection's copy of the setting in step with Settings (e.g. after Reset or a restore).
        val app = this
        CoroutineScope(Dispatchers.Default).launch {
            settings.settings.map { it.autoStart }.distinctUntilChanged().collect { on ->
                if (TripCoordinator.current(app).autoTrip != on) TripCoordinator.send(app, TripEvent.AutoTrip(System.currentTimeMillis(), on))
            }
        }
    }

    companion object {
        lateinit var instance: CrashGuardApp
            private set
    }
}
