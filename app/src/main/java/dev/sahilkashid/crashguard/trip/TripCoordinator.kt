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
import dev.sahilkashid.crashguard.driving.StartFallback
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
    /** How long a requested start may take before "driving" without a running service counts as stale. */
    private const val START_GRACE_MS = 20_000L
    private val lock = Any()

    private val _state = MutableStateFlow(TripState())
    val state: StateFlow<TripState> = _state
    private val _lastStart = MutableStateFlow<String?>(null)
    /** Why the current trip started, for the Home screen. */
    val lastStart: StateFlow<String?> = _lastStart

    /** A candidate, countdown, alert or call chain is in progress: never stop Driving mode then. */
    fun busy(): Boolean = DrivingService.detectorBusy.value || AlertController.state.value !is AlertState.Idle || CallChainRunner.running

    fun current(context: Context): TripState = synchronized(lock) { load(context.applicationContext) }

    fun send(context: Context, event: TripEvent) {
        val app = context.applicationContext
        val (actions, note) = synchronized(lock) {
            var s = load(app)
            // The service runs in this process, so its flag is the truth. A saved "driving" with no service
            // (process killed, start refused) would otherwise block every future auto-start.
            if (isStale(s.driving, DrivingService.running.value, DrivingService.lastStartRequestMs, event.atMs) &&
                event !is TripEvent.ServiceStopped && event !is TripEvent.ManualStart
            ) {
                s = TripEngine.reduce(s, TripEvent.ServiceStopped(event.atMs), false).state
                TripLog.log(app, "SYS", "Saved state said Driving mode was on, but it wasn't running. Fixed.")
            }
            val d = TripEngine.reduce(s, event, busy())
            save(app, d.state)
            d.actions to TripNarration.outcome(s, event, d)
        }
        note?.let { TripLog.log(app, "TRIP", "${TripNarration.event(event)} → $it") }
        actions.forEach { perform(app, it) }
    }

    /** Saved state says driving, but no service runs and no start is pending. */
    fun isStale(savedDriving: Boolean, serviceRunning: Boolean, lastStartRequestMs: Long, nowMs: Long): Boolean =
        savedDriving && !serviceRunning && nowMs - lastStartRequestMs > START_GRACE_MS

    /** A low-power or passive fix arrived while Driving mode is off. */
    fun onIdleFix(context: Context, location: Location, source: String) {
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
        }
        logFix(app, source, location, kmh)
        if (kmh != null) send(app, TripEvent.Speed(System.currentTimeMillis(), kmh))
    }

    private var lastFixLogMs = 0L

    /** Fixes can come every few seconds: log moving ones, and one still fix per minute. */
    private fun logFix(app: Context, source: String, l: Location, kmh: Double?) {
        val now = System.currentTimeMillis()
        if ((kmh ?: 0.0) < 12.0 && now - lastFixLogMs < 60_000) return
        lastFixLogMs = now
        val acc = if (l.hasAccuracy()) " ±${l.accuracy.toInt()} m" else ""
        val speed = kmh?.let { "%.0f km/h".format(java.util.Locale.US, it) } ?: "speed unknown"
        TripLog.log(app, "LOC", "$source fix · $speed$acc · ${l.provider ?: "?"}")
    }

    private fun perform(app: Context, action: TripAction) {
        when (action) {
            is TripAction.Start -> {
                _lastStart.value = action.reason
                try {
                    DrivingService.start(app, auto = true)
                    TripLog.log(app, "START", "Asked Android to start Driving mode")
                } catch (t: Throwable) {
                    // Android refused a background start. Say so and try the fallbacks.
                    startFailed(app, "startForegroundService", t, attempt = 0)
                }
            }
            is TripAction.Stop -> {
                DrivingService.stop(app)
                Notifications.post(app, Notifications.ID_TRIP_END, Notifications.tripEnded(app, action.reason))
            }
            is TripAction.Probe -> if (action.on) AutoStart.startProbe(app) else AutoStart.stopProbe(app)
        }
    }

    /**
     * An auto start didn't take. Logs it. The first time, retries from an exact alarm (an exact alarm may
     * start a foreground service from the background); after that, resets the state and asks for a tap.
     */
    fun startFailed(context: Context, where: String, t: Throwable?, attempt: Int) {
        val app = context.applicationContext
        if (t != null) TripLog.error(app, "Start refused ($where, try ${attempt + 1})", t)
        else TripLog.log(app, "ERR", "Start refused ($where, try ${attempt + 1})")
        val reason = _lastStart.value ?: "Trip detected"
        if (attempt == 0 && StartFallback.retry(app, reason)) return
        send(app, TripEvent.ServiceStopped(System.currentTimeMillis()))
        StartFallback.askForTap(app, reason)
    }

    private fun load(app: Context): TripState =
        TripCodec.decode(app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_STATE, null)).also { _state.value = it }

    private fun save(app: Context, s: TripState) {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString(KEY_STATE, TripCodec.encode(s)) }
        _state.value = s
    }
}
