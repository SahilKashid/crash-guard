package dev.sahilkashid.crashguard.trip

import android.content.Context
import android.location.Location
import androidx.core.content.edit
import dev.sahilkashid.crashguard.alert.AlertController
import dev.sahilkashid.crashguard.alert.AlertState
import dev.sahilkashid.crashguard.alert.CallChainRunner
import dev.sahilkashid.crashguard.alert.Notifications
import dev.sahilkashid.crashguard.driving.AutoStart
import dev.sahilkashid.crashguard.driving.DrivingService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Runs [TripEngine] for the whole app: receivers and the service send events here; the state lives
 * in SharedPreferences so it survives the process being killed between broadcasts.
 */
object TripCoordinator {
    private const val PREFS = "trip"
    private const val KEY_STATE = "state"
    private const val KEY_FIXES = "fixes"
    private val lock = Any()

    private val _state = MutableStateFlow(TripState())
    val state: StateFlow<TripState> = _state
    private val _lastStart = MutableStateFlow<String?>(null)
    /** Why the current trip started, for the Home screen. */
    val lastStart: StateFlow<String?> = _lastStart

    /** A candidate, countdown, alert or call chain is in progress: never stop Driving mode then. */
    fun busy(): Boolean = DrivingService.detectorBusy.value || AlertController.state.value !is AlertState.Idle || CallChainRunner.running

    fun current(context: Context): TripState = synchronized(lock) { load(context) }

    fun send(context: Context, event: TripEvent) {
        val app = context.applicationContext
        val actions = synchronized(lock) {
            val d = TripEngine.reduce(load(app), event, busy())
            save(app, d.state)
            d.actions
        }
        actions.forEach { perform(app, it) }
    }

    /** A low-power or passive fix arrived while Driving mode is off. */
    fun onIdleFix(context: Context, location: Location) {
        val app = context.applicationContext
        val kmh = synchronized(lock) {
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val history = SpeedEstimator.decode(prefs.getString(KEY_FIXES, null))
            val fix = Fix(
                atMs = location.time,
                lat = location.latitude,
                lon = location.longitude,
                accuracyM = if (location.hasAccuracy()) location.accuracy else null,
                speedKmh = if (location.hasSpeed() && (!location.hasSpeedAccuracy() || location.speedAccuracyMetersPerSecond < 3f)) {
                    location.speed * 3.6
                } else {
                    null
                },
            )
            if (history.lastOrNull()?.atMs?.let { it >= fix.atMs } == true) return
            val kept = (history + fix).filter { fix.atMs - it.atMs <= SpeedEstimator.MAX_SPAN_MS }.takeLast(12)
            prefs.edit { putString(KEY_FIXES, SpeedEstimator.encode(kept)) }
            SpeedEstimator.estimate(history, fix)
        } ?: return
        send(app, TripEvent.Speed(System.currentTimeMillis(), kmh))
    }

    private fun perform(app: Context, action: TripAction) {
        when (action) {
            is TripAction.Start -> {
                _lastStart.value = action.reason
                try {
                    DrivingService.start(app, auto = true)
                } catch (_: Exception) {
                    // Android refused a background start (battery restrictions). Keep the state honest.
                    send(app, TripEvent.ServiceStopped(System.currentTimeMillis()))
                }
            }
            is TripAction.Stop -> {
                DrivingService.stop(app)
                Notifications.post(app, Notifications.ID_TRIP_END, Notifications.tripEnded(app, action.reason))
            }
            is TripAction.Probe -> if (action.on) AutoStart.startProbe(app) else AutoStart.stopProbe(app)
        }
    }

    private fun load(app: Context): TripState =
        TripCodec.decode(app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_STATE, null)).also { _state.value = it }

    private fun save(app: Context, s: TripState) {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString(KEY_STATE, TripCodec.encode(s)) }
        _state.value = s
    }
}
