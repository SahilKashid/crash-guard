package dev.sahilkashid.crashguard.tile

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.sahilkashid.crashguard.MainActivity
import dev.sahilkashid.crashguard.R
import dev.sahilkashid.crashguard.driving.DrivingService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Quick Settings tile: toggles Driving mode. Its state comes from the running service itself, so it is
 * right whenever the panel opens (after a reboot Driving mode is off until something starts it).
 *
 * While the panel is open the system keeps this service listening, and requestListeningState() does nothing
 * for a tile that is already listening. So while listening, the tile follows the service's running and stage
 * flows directly, and a tap redraws it straight away (optimistically) instead of waiting for the panel to
 * close and reopen.
 */
class DrivingTileService : TileService() {
    private var scope: CoroutineScope? = null
    private var settle: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        render()
        scope?.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { s ->
            s.launch {
                combine(DrivingService.running, DrivingService.power) { running, power -> running to power.stage }
                    .collect { (running, stage) ->
                        settle?.cancel()
                        apply(TileLogic.look(running, stage))
                    }
            }
        }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
        settle = null
        super.onStopListening()
    }

    override fun onDestroy() {
        scope?.cancel()
        scope = null
        super.onDestroy()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        render()
    }

    override fun onClick() {
        super.onClick()
        val action = {
            val wasRunning = DrivingService.running.value
            val tap = TileLogic.tap(wasRunning, DrivingToggle.fineLocation(this))
            // Redraw now, from what the tap is about to do, so the tile changes while the panel is still open.
            TileLogic.afterTap(tap)?.let { apply(it) }
            val ok = DrivingToggle.perform(this)
            if (!ok) {
                render()
                openApp()
            } else {
                // If the service never reaches the new state (a refused start, say), fall back to the real state.
                settle?.cancel()
                settle = scope?.launch {
                    delay(SETTLE_MS)
                    render()
                }
            }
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
        apply(TileLogic.look(DrivingService.running.value, DrivingService.power.value.stage))
    }

    private fun apply(look: TileLook) {
        val tile = qsTile ?: return
        tile.state = if (look.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Crash Guard"
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = look.subtitle
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_guard)
        tile.updateTile()
    }

    companion object {
        private const val SETTLE_MS = 4_000L

        /** Asks the system to re-read the tile if it is in the panel but not listening. Safe to call any time. */
        fun refresh(context: Context) {
            try {
                requestListeningState(context.applicationContext, ComponentName(context.applicationContext, DrivingTileService::class.java))
            } catch (_: Exception) {}
        }
    }
}
