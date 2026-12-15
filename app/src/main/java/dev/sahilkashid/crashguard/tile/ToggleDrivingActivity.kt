package dev.sahilkashid.crashguard.tile

import android.app.Activity
import android.os.Bundle
import dev.sahilkashid.crashguard.driving.DrivingService

/** Target of the launcher shortcut: toggles Driving mode without showing the app, unless it has to open it. */
class ToggleDrivingActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val wasRunning = DrivingService.running.value
        if (DrivingToggle.perform(this)) {
            // The service flips its flag a moment after starting; the tap itself says which way it went.
            android.widget.Toast.makeText(this, DrivingShortcut.toast(!wasRunning), android.widget.Toast.LENGTH_SHORT).show()
        } else {
            DrivingToggle.openApp(this)
        }
        DrivingShortcut.update(this)
        finish()
    }
}
