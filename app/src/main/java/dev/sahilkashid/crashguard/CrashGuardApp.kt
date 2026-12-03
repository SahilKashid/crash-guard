package dev.sahilkashid.crashguard

import android.app.Application
import dev.sahilkashid.crashguard.alert.Notifications
import dev.sahilkashid.crashguard.data.EventLog
import dev.sahilkashid.crashguard.data.SettingsRepository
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
    }

    companion object {
        lateinit var instance: CrashGuardApp
            private set
    }
}
