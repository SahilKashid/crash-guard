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

/** The launcher shortcut (long-press the app icon) that toggles Driving mode. */
object DrivingShortcut {
    const val ID = "toggle_driving"

    fun label(running: Boolean) = if (running) "Stop Driving mode" else "Start Driving mode"

    /** Publishes or updates the dynamic shortcut. Safe to call any time. */
    fun update(context: Context) {
        try {
            val app = context.applicationContext
            val sm = app.getSystemService(ShortcutManager::class.java) ?: return
            val intent = Intent(app, ToggleDrivingActivity::class.java).setAction(Intent.ACTION_VIEW)
            val info = ShortcutInfo.Builder(app, ID)
                .setShortLabel(label(DrivingService.running.value))
                .setLongLabel(label(DrivingService.running.value))
                .setIcon(Icon.createWithResource(app, R.drawable.ic_stat_guard))
                .setIntent(intent)
                .build()
            sm.setDynamicShortcuts(listOf(info))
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
