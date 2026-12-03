package dev.sahilkashid.crashguard.alert

import android.content.Context
import android.os.PowerManager
import dev.sahilkashid.crashguard.CrashGuardApp
import dev.sahilkashid.crashguard.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface AlertState {
    data object Idle : AlertState
    data class Armed(val firesAtEpochMs: Long) : AlertState
    data class Counting(
        val dryRun: Boolean,
        val endsAtEpochMs: Long,
        val totalSeconds: Int,
        val settings: Settings,
        val reason: String,
    ) : AlertState
    data class Sending(val dryRun: Boolean) : AlertState
    data class Done(val report: DispatchReport) : AlertState
}

/** Runs one alert at a time: siren + full-screen countdown, then SMS + call (or a dry-run preview). */
object AlertController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<AlertState>(AlertState.Idle)
    val state: StateFlow<AlertState> = _state
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var skip: (() -> Unit)? = null

    fun trigger(context: Context, dryRun: Boolean, reason: String) {
        val app = context.applicationContext
        val s = _state.value
        if (s is AlertState.Counting || s is AlertState.Sending) return
        // A real crash replaces a finished preview or a pending test.
        job?.cancel()
        job = scope.launch { run(app, dryRun, reason) }
    }

    /** Fires a dry-run alert after [delayMs], so the lock-screen path can be tried. */
    fun armTest(context: Context, delayMs: Long) {
        val app = context.applicationContext
        if (_state.value !is AlertState.Idle && _state.value !is AlertState.Done) return
        job?.cancel()
        acquireWake(app, delayMs + 5 * 60_000)
        _state.value = AlertState.Armed(System.currentTimeMillis() + delayMs)
        job = scope.launch {
            delay(delayMs)
            run(app, dryRun = true, reason = "Lock-screen test")
        }
    }

    /** Stop the call chain (result screen or notification). The current call isn't hung up. */
    fun stopCalls() = CallChainRunner.stop()

    /** "I'm OK". */
    fun cancel(context: Context) {
        CallChainRunner.stop()
        job?.cancel()
        job = null
        finish(context.applicationContext)
        _state.value = AlertState.Idle
    }

    /** Dry run only: jump to the preview. */
    fun skipCountdown() {
        if ((_state.value as? AlertState.Counting)?.dryRun == true) skip?.invoke()
    }

    fun dismissResult() {
        if (CallChainRunner.running) return
        if (_state.value is AlertState.Done) {
            CallChainRunner.clear()
            _state.value = AlertState.Idle
        }
    }

    private suspend fun run(app: Context, dryRun: Boolean, reason: String) {
        val settings = CrashGuardApp.instance.settings.current()
        val total = settings.countdownSeconds
        val endsAt = System.currentTimeMillis() + total * 1000L
        acquireWake(app, total * 1000L + 30 * 60_000) // countdown + a full call chain
        _state.value = AlertState.Counting(dryRun, endsAt, total, settings, reason)
        LocationCache.refresh(app)
        Siren.start(app)
        Notifications.post(app, Notifications.ID_ALERT, Notifications.alert(app, dryRun, endsAt))
        try {
            app.startActivity(AlertActivity.intent(app))
        } catch (_: Exception) {
            // Background start blocked; the full-screen notification covers the lock screen.
        }

        val skipped = kotlinx.coroutines.CompletableDeferred<Unit>()
        skip = { skipped.complete(Unit) }
        while (System.currentTimeMillis() < endsAt && !skipped.isCompleted) delay(200)
        skip = null

        Siren.stop(app)
        Notifications.cancel(app, Notifications.ID_ALERT)
        _state.value = AlertState.Sending(dryRun)
        // SMS first: a written record with the location. Then calls, the primary alert.
        val report = withContext(Dispatchers.IO) { Dispatcher.sendSms(app, settings, dryRun) }
        _state.value = AlertState.Done(report)
        if (!dryRun) {
            try {
                CallChainRunner.run(app, Dispatcher.buildChain(settings))
            } finally {
                Notifications.cancel(app, Notifications.ID_ALERT)
            }
        }
        releaseWake()
    }

    private fun finish(app: Context) {
        skip = null
        Siren.stop(app)
        Notifications.cancel(app, Notifications.ID_ALERT)
        releaseWake()
    }

    private fun acquireWake(app: Context, timeoutMs: Long) {
        releaseWake()
        val pm = app.getSystemService(PowerManager::class.java) ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CrashGuard:alert").apply {
            setReferenceCounted(false)
            acquire(timeoutMs)
        }
    }

    private fun releaseWake() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }
}
