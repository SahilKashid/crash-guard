package dev.sahilkashid.crashguard.trip

import android.content.Context
import android.location.Location
import androidx.core.content.edit
import dev.sahilkashid.crashguard.alert.AlertController
import dev.sahilkashid.crashguard.alert.AlertState
import dev.sahilkashid.crashguard.alert.CallChainRunner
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
        note?.let { logOutcome(app, "${TripNarration.event(event)} → $it", event.atMs) }
        actions.forEach { perform(app, it) }
    }

    private var lastHeldBackLogMs = 0L

    /** Held-back starts can repeat with every fix: log one every 30 s, keep the rest as the latest signal. */
    private fun logOutcome(app: Context, line: String, atMs: Long) {
        if (line.contains("→ No start") && atMs - lastHeldBackLogMs in 0 until 30_000) {
            TripLog.noteSignal(app, line, atMs)
            return
        }
        if (line.contains("→ No start")) lastHeldBackLogMs = atMs
        TripLog.log(app, "TRIP", line)
    }

    private var stepCount = 0
    private var stepLastMs = -1L
    private var stepSentMs = 0L

    /** Steps from the step detector, batched: one event per 15 s at most. [atMs] is the wall time of the last step. */
    fun onSteps(context: Context, count: Int, atMs: Long) {
        val send = synchronized(lock) {
            stepCount += count
            stepLastMs = maxOf(stepLastMs, atMs)
            if (System.currentTimeMillis() - stepSentMs < 15_000) null else {
                val e = TripEvent.Steps(stepLastMs, stepCount)
                stepCount = 0
                stepSentMs = System.currentTimeMillis()
                e
            }
        }
        send?.let { send(context, it) }
    }

    /** Saved state says driving, but no service runs and no start is pending. */
    fun isStale(savedDriving: Boolean, serviceRunning: Boolean, lastStartRequestMs: Long, nowMs: Long): Boolean =
        savedDriving && !serviceRunning && nowMs - lastStartRequestMs > START_GRACE_MS

    /** A low-power or passive fix arrived while Driving mode is off. */
    fun onIdleFix(context: Context, location: Location, source: String) {
        val app = context.applicationContext
        val fix = location.toFix()
        val ingest = synchronized(lock) {
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val history = SpeedEstimator.decode(prefs.getString(KEY_FIXES, null))
            val i = SpeedEstimator.ingest(history, fix) ?: return
            prefs.edit { putString(KEY_FIXES, SpeedEstimator.encode(i.kept)) }
            i
        }
        logFix(app, source, location, ingest.kmh, ingest)
        val kmh = ingest.kmh ?: ingest.window?.medianKmh ?: return
        send(app, TripEvent.Speed(System.currentTimeMillis(), kmh, fix.accuracyM, fix.speedAccKmh, ingest.window))
    }

    private var lastFixLogMs = 0L

    /** Fixes can come every few seconds: log moving ones (at most every 10 s), and one still fix per minute. */
    private fun logFix(app: Context, source: String, l: Location, kmh: Double?, i: Ingest) {
        val now = System.currentTimeMillis()
        val gap = if ((kmh ?: 0.0) < 12.0) 60_000 else 10_000
        if (now - lastFixLogMs < gap) return
        lastFixLogMs = now
        val acc = if (l.hasAccuracy()) " ±${l.accuracy.toInt()} m" else ""
        val speed = kmh?.let { "%.0f km/h".format(java.util.Locale.US, it) } ?: "speed unknown"
        val w = i.window?.let { "median %.0f km/h, %.0f m in %d s".format(java.util.Locale.US, it.medianKmh, it.distanceM, it.spanMs / 1000) }
            ?: "unverified: ${i.windowWhy}"
        TripLog.log(app, "LOC", "$source fix · $speed$acc · ${l.provider ?: "?"} · $w")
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
            // No "trip ended" notification: Driving mode's own notification simply goes away.
            is TripAction.Stop -> {
                TripLog.log(app, "STOP", "Auto stop · ${action.reason}")
                DrivingService.stop(app)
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

    /** Fixes reduced for the speed checks; speed accuracy counts only when Android reports it. */
    private fun Location.toFix() = Fix(
        atMs = time,
        lat = latitude,
        lon = longitude,
        accuracyM = if (hasAccuracy()) accuracy else null,
        speedKmh = if (hasSpeed() && (!hasSpeedAccuracy() || speedAccuracyMetersPerSecond < 3f)) speed * 3.6 else null,
        speedAccKmh = if (hasSpeedAccuracy()) speedAccuracyMetersPerSecond * 3.6 else null,
    )

    private fun load(app: Context): TripState =
        TripCodec.decode(app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_STATE, null)).also { _state.value = it }

    private fun save(app: Context, s: TripState) {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString(KEY_STATE, TripCodec.encode(s)) }
        _state.value = s
    }
}
