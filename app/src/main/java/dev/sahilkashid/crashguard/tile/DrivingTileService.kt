package dev.sahilkashid.crashguard.tile

import android.Manifest
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import dev.sahilkashid.crashguard.MainActivity
import dev.sahilkashid.crashguard.driving.DrivingService
import dev.sahilkashid.crashguard.trip.TripLog

/**
 * Quick Settings tile: toggles Driving mode. Its state comes from the running service itself, so it is
 * right whenever the panel opens (after a reboot Driving mode is off until something starts it).
 * Changes made in the app or by auto trip detection refresh it through [refresh].
 */
class DrivingTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        render()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        render()
    }

    override fun onClick() {
        super.onClick()
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val action = {
            when (TileLogic.tap(DrivingService.running.value, fine)) {
                TileTap.STOP -> DrivingService.stopByUser(this)
                TileTap.START -> try {
                    DrivingService.startByUser(this)
                } catch (t: Exception) {
                    TripLog.error(this, "Start from Quick Settings failed", t)
                    openApp()
                }
                TileTap.OPEN_APP -> openApp()
            }
            render()
        }
        if (isLocked) unlockAndRun(action) else action()
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }

    private fun render() {
        val tile = qsTile ?: return
        val look = TileLogic.look(DrivingService.running.value, DrivingService.power.value.stage)
        tile.state = if (look.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Crash Guard"
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = look.subtitle
        tile.updateTile()
    }

    companion object {
        /** Asks the system to re-read the tile if it is in the panel. Safe to call any time. */
        fun refresh(context: Context) {
            try {
                requestListeningState(context.applicationContext, ComponentName(context.applicationContext, DrivingTileService::class.java))
            } catch (_: Exception) {}
        }
    }
}
