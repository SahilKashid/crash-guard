package dev.sahilkashid.crashguard.tile

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.content.Intent
import androidx.core.content.ContextCompat
import dev.sahilkashid.crashguard.MainActivity
import dev.sahilkashid.crashguard.R
import dev.sahilkashid.crashguard.driving.DrivingService
import dev.sahilkashid.crashguard.trip.TripLog

/**
 * ONE launcher shortcut (long-press the app icon, or pinned to the home screen) that toggles Driving mode
 * every time it is tapped. Its id never changes; its label shows the current state where the launcher allows.
 */
object DrivingShortcut {
    const val ID = "toggle_driving"

    fun label(running: Boolean) = if (running) "Driving mode · On" else "Driving mode · Off"

    /** Adaptive icon (logo on the app's dark background), showing the current state. */
    fun iconRes(running: Boolean) = if (running) R.mipmap.ic_shortcut_driving_on else R.mipmap.ic_shortcut_driving_off

    /** The toast after a tap. */
    fun toast(runningAfter: Boolean) = if (runningAfter) "Driving mode on" else "Driving mode off"

    private fun info(app: Context, running: Boolean): ShortcutInfo {
        val intent = Intent(app, ToggleDrivingActivity::class.java).setAction(Intent.ACTION_VIEW)
        return ShortcutInfo.Builder(app, ID)
            .setShortLabel(label(running))
            .setLongLabel(label(running))
            .setIcon(Icon.createWithResource(app, iconRes(running)))
            .setIntent(intent)
            .build()
    }

    /** Publishes the dynamic shortcut, and updates it (and a pinned copy with the same id) to the current state. */
    fun update(context: Context) {
        try {
            val app = context.applicationContext
            val sm = app.getSystemService(ShortcutManager::class.java) ?: return
            val shortcut = info(app, DrivingService.running.value)
            if (sm.dynamicShortcuts.none { it.id == ID }) sm.setDynamicShortcuts(listOf(shortcut))
            sm.updateShortcuts(listOf(shortcut))
        } catch (_: Exception) {}
    }
}

/** Shared by the tile and the shortcut: what to do, with the same permission check as the in-app toggle. */
object DrivingToggle {
    fun fineLocation(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Returns false if the app must be opened instead (missing permission, or the start failed). */
    fun perform(context: Context): Boolean {
        val running = DrivingService.running.value
        return when (TileLogic.tap(running, fineLocation(context))) {
            TileTap.STOP -> { DrivingService.stopByUser(context); true }
            TileTap.START -> try {
                DrivingService.startByUser(context); true
            } catch (t: Exception) {
                TripLog.error(context, "Start from shortcut failed", t); false
            }
            TileTap.OPEN_APP -> false
        }
    }

    fun openApp(context: Context) {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
    }
}
