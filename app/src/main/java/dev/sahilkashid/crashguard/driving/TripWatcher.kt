package dev.sahilkashid.crashguard.driving

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.sahilkashid.crashguard.CrashGuardApp
import dev.sahilkashid.crashguard.alert.Notifications
import dev.sahilkashid.crashguard.data.Settings
import dev.sahilkashid.crashguard.trip.TripCoordinator
import dev.sahilkashid.crashguard.trip.TripEvent
import dev.sahilkashid.crashguard.trip.TripLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Whether the trip watcher should run, and starting or stopping it to match. */
object TripWatcher {
    fun wanted(s: Settings) = s.autoStart && s.tripWatcher

    fun sync(context: Context, settings: Settings, why: String) {
        val app = context.applicationContext
        if (wanted(settings)) {
            if (TripWatcherService.running.value) return
            try {
                ContextCompat.startForegroundService(app, Intent(app, TripWatcherService::class.java).putExtra(TripWatcherService.EXTRA_WHY, why))
            } catch (t: Throwable) {
                TripLog.error(app, "Trip watcher not started ($why)", t)
            }
        } else if (TripWatcherService.running.value) {
            app.stopService(Intent(app, TripWatcherService::class.java))
        }
    }
}

/**
 * "Watching for trips": a foreground service that does almost nothing on its own. No location, no wake
 * lock, no timers; the only sensor is the hardware step detector (non-wake-up, batched on the sensor hub). Being a foreground service keeps the app's process out of Samsung's
 * clean-ups and deep sleep, so Activity Recognition, Bluetooth and location broadcasts keep arriving.
 * It also listens for car mode, which only reaches running apps. Trips are started by [TripCoordinator].
 */
class TripWatcherService : Service() {
    private var carMode: BroadcastReceiver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val why = intent?.getStringExtra(EXTRA_WHY) ?: "restart"
        val types = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            ServiceCompat.startForeground(this, Notifications.ID_WATCHER, Notifications.watcher(this), types)
        } catch (t: Throwable) {
            TripLog.error(this, "Trip watcher refused ($why)", t)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!_running.value) {
            _running.value = true
            TripLog.log(this, "SYS", "Trip watcher on ($why)")
            registerCarMode()
        }
        val app = applicationContext
        CoroutineScope(Dispatchers.Default).launch {
            val s = CrashGuardApp.instance.settings.current()
            if (!TripWatcher.wanted(s)) {
                stopSelf()
                return@launch
            }
            AutoStart.register(app, "trip watcher $why")
            StepWatch.start(app, StepWatch.Owner.WATCHER)
            CarLink.verify(app, s.carBtAddress, "trip watcher $why")
            val car = AutoStart.inCarMode(app)
            if (car != TripCoordinator.current(app).carMode) TripCoordinator.send(app, TripEvent.CarMode(System.currentTimeMillis(), car))
        }
        return START_STICKY
    }

    private fun registerCarMode() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val on = intent.action == UiModeManager.ACTION_ENTER_CAR_MODE
                val app = context.applicationContext
                CoroutineScope(Dispatchers.Default).launch {
                    TripLog.log(app, "CAR", "Car mode ${if (on) "on" else "off"}")
                    TripCoordinator.send(app, TripEvent.CarMode(System.currentTimeMillis(), on))
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(UiModeManager.ACTION_ENTER_CAR_MODE)
            addAction(UiModeManager.ACTION_EXIT_CAR_MODE)
        }
        try {
            ContextCompat.registerReceiver(this, r, filter, ContextCompat.RECEIVER_EXPORTED)
            carMode = r
        } catch (_: Exception) {}
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        TripLog.log(this, "SYS", "App swiped from recents · trip watcher stays on")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        carMode?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        StepWatch.stop(this, StepWatch.Owner.WATCHER)
        _running.value = false
        TripLog.log(this, "SYS", "Trip watcher off")
        super.onDestroy()
    }

    companion object {
        const val EXTRA_WHY = "why"
        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running
    }
}

/**
 * When Android refuses to start Driving mode from the background: one retry from an exact alarm
 * (exact alarms may start foreground services), then a notification to tap.
 */
object StartFallback {
    fun retry(context: Context, reason: String): Boolean {
        val am = context.getSystemService(AlarmManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
            TripLog.log(context, "ERR", "No exact-alarm retry: Alarms & reminders not allowed")
            return false
        }
        return try {
            DrivingService.lastStartRequestMs = System.currentTimeMillis() + RETRY_DELAY_MS
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + RETRY_DELAY_MS, retryIntent(context, reason))
            TripLog.log(context, "START", "Retrying from an exact alarm in ${RETRY_DELAY_MS / 1000} s")
            true
        } catch (t: Throwable) {
            TripLog.error(context, "Exact-alarm retry not set", t)
            false
        }
    }

    fun askForTap(context: Context, reason: String) {
        TripLog.log(context, "START", "Asked you to tap the Trip detected notification")
        Notifications.post(context, Notifications.ID_TRIP_TAP, Notifications.tripDetected(context, reason))
    }

    private fun retryIntent(context: Context, reason: String) = PendingIntent.getBroadcast(
        context, 21, Intent(context, StartRetryReceiver::class.java).putExtra(EXTRA_REASON, reason),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    const val EXTRA_REASON = "reason"
    private const val RETRY_DELAY_MS = 2_000L
}

class StartRetryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        if (DrivingService.running.value) return
        if (!TripCoordinator.current(app).driving) {
            TripLog.log(app, "START", "Retry skipped: the trip already ended")
            return
        }
        try {
            DrivingService.start(app, auto = true, attempt = 1)
            TripLog.log(app, "START", "Retry: asked Android to start Driving mode")
        } catch (t: Throwable) {
            TripCoordinator.startFailed(app, "exact-alarm retry", t, attempt = 1)
        }
    }
}
