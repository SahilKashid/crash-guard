package dev.sahilkashid.crashguard.tile

import android.app.Activity
import android.os.Bundle

/** Target of the launcher shortcut: toggles Driving mode without showing the app, unless it has to open it. */
class ToggleDrivingActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!DrivingToggle.perform(this)) DrivingToggle.openApp(this)
        DrivingShortcut.update(this)
        finish()
    }
}
