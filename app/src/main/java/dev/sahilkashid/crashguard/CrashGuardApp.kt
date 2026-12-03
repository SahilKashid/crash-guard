package dev.sahilkashid.crashguard

import android.app.Application
import dev.sahilkashid.crashguard.alert.Notifications
import dev.sahilkashid.crashguard.data.SettingsRepository

class CrashGuardApp : Application() {
    lateinit var settings: SettingsRepository
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = SettingsRepository(this)
        Notifications.ensureChannels(this)
    }

    companion object {
        lateinit var instance: CrashGuardApp
            private set
    }
}
