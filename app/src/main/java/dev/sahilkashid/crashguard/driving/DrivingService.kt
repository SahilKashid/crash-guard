package dev.sahilkashid.crashguard.driving

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener2
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import dev.sahilkashid.crashguard.CrashGuardApp
import dev.sahilkashid.crashguard.alert.AlertController
import dev.sahilkashid.crashguard.alert.AlertState
import dev.sahilkashid.crashguard.alert.LocationCache
import dev.sahilkashid.crashguard.alert.Notifications
import dev.sahilkashid.crashguard.data.EventRecord
import dev.sahilkashid.crashguard.detection.CandidateResult
import dev.sahilkashid.crashguard.detection.CrashDetector
import dev.sahilkashid.crashguard.detection.DetectionConfig
import dev.sahilkashid.crashguard.power.BurstController
import dev.sahilkashid.crashguard.power.IdlePlan
import dev.sahilkashid.crashguard.power.LocationPlan
import dev.sahilkashid.crashguard.power.LocationTier
import dev.sahilkashid.crashguard.power.PowerConfig
import dev.sahilkashid.crashguard.power.PowerMode
import dev.sahilkashid.crashguard.power.PowerStatus
import dev.sahilkashid.crashguard.power.SensorCaps
import dev.sahilkashid.crashguard.power.SensorPlanner
import dev.sahilkashid.crashguard.power.SensorRate
import dev.sahilkashid.crashguard.trip.TripCoordinator
import dev.sahilkashid.crashguard.trip.TripEvent
import dev.sahilkashid.crashguard.tile.DrivingShortcut
import dev.sahilkashid.crashguard.tile.DrivingTileService
import dev.sahilkashid.crashguard.trip.TripLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Driving mode, tuned for battery. A foreground service that:
 * - registers wake-up accelerometer, gyro and barometer at watch rates with a 2 s max report
 *   latency, so the sensor hub buffers samples and the CPU sleeps between batches (no permanent
 *   wake lock unless the phone lacks a wake-up accelerometer or a FIFO);
 * - bursts to the fastest rate, unbatched, under a short wake lock once a jolt opens a candidate,
 *   after flushing the FIFO so the pre-trigger history is complete;
 * - asks for location on an adaptive schedule ([LocationPlan]) and also listens passively;
 * - feeds speed and busy state to auto trip detection, which may end the trip.
 */
class DrivingService : Service(), LocationListener {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val io = Executors.newSingleThreadExecutor()
    private val detector = CrashDetector()
    private lateinit var sm: SensorManager
    private lateinit var pm: PowerManager

    private var cpuLock: PowerManager.WakeLock? = null
    private var burstLock: PowerManager.WakeLock? = null
    private var burstLockAtMs = 0L
    private val burst = BurstController()
    private var burstRegistered = false
    private var alertActive = false

    private data class Picked(val sensor: Sensor, val rate: SensorRate)
    private var accel: Picked? = null
    private var gyro: Picked? = null
    private var baro: Picked? = null
    private var mode: PowerMode = PowerMode.STREAMING
    private val lastTs = LongArray(3) { Long.MIN_VALUE }

    private var sound: SoundMonitor? = null
    private var micInForeground = false
    private var started = false
    private var fusedCallback: LocationCallback? = null
    private var gpsListening = false
    private var tier: LocationTier? = null
    private val recentKmh = ArrayDeque<Double>()
    private var lastFixNs = -1L
    private var imuMoving = true
    private var lastMotionCheckNs = 0L
    /** Sensor time the accelerometer last showed motion (or the start), for idle and the location pause. */
    private var lastImuMotionNs = 0L
    private var lastFixAtNs = -1L
    private var idleSensors = false
    private var lastStageCheckNs = 0L
    private var lastTripSpeedMs = 0L
    private var lastTripMoving: Boolean? = null
    private var lastAccuracyM: Float? = null
    private var lastSpeedAccKmh: Double? = null
    private var carModeReceiver: BroadcastReceiver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private var tickCount = 0

    /** Keeps the trip-end rules ticking when GPS is paused and nothing else arrives; re-checks the car link now and then. */
    private val tripTick = object : Runnable {
        override fun run() {
            val app = applicationContext
            val check = ++tickCount % 10 == 0
            bg { TripCoordinator.send(app, TripEvent.Tick(System.currentTimeMillis())) }
            if (check) scope.launch { CarLink.verify(app, CrashGuardApp.instance.settings.current().carBtAddress, "driving mode") }
            handler.postDelayed(this, TRIP_TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("CrashGuard-detector").apply { start() }
        handler = Handler(thread.looper)
        sm = getSystemService(SensorManager::class.java)
        pm = getSystemService(PowerManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // "Stop" in the notification: a manual stop, which snoozes auto-start for this trip.
            bg { TripCoordinator.send(this, TripEvent.ManualStop(System.currentTimeMillis())) }
            stopSelf()
            return START_NOT_STICKY
        }
        val auto = intent?.getBooleanExtra(EXTRA_AUTO, false) == true
        val attempt = intent?.getIntExtra(EXTRA_ATTEMPT, 0) ?: 0
        if (!goForeground(auto, attempt)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            TripLog.log(this, "START", "Driving mode on (${if (auto) "auto trip" else "manual"}${if (intent == null) ", restarted by Android" else ""})")
            Notifications.cancel(this, Notifications.ID_TRIP_TAP)
            _running.value = true
            DrivingTileService.refresh(this); DrivingShortcut.update(this)
            _autoStarted.value = auto
            begin()
        } else if (!auto) {
            _autoStarted.value = false
        }
        return START_STICKY
    }

    private fun goForeground(auto: Boolean, attempt: Int): Boolean {
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            toast("Crash Guard needs precise location")
            if (auto) TripCoordinator.startFailed(this, "no precise location", null, attempt = 1)
            return false
        }
        val notification = Notifications.driving(this, auto)
        // A background (auto) start never gets the mic, and asking for it only risks a SecurityException.
        val withMic = !auto && has(Manifest.permission.RECORD_AUDIO) && Build.VERSION.SDK_INT >= 30
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or
            (if (withMic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        return try {
            ServiceCompat.startForeground(this, Notifications.ID_DRIVING, notification, types)
            micInForeground = withMic
            true
        } catch (_: Exception) {
            // Started from the background: Android withholds the mic. Run without it.
            try {
                ServiceCompat.startForeground(this, Notifications.ID_DRIVING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                micInForeground = false
                true
            } catch (t: Exception) {
                // Typically: started from the background without "Location · all the time" (Android 14+).
                if (auto) TripCoordinator.startFailed(this, "startForeground", t, attempt) else TripLog.error(this, "Driving mode refused", t)
                // Android requires startForeground after startForegroundService, or it crashes the app.
                // Satisfy it with the permission-free type for the moment before stopping.
                if (Build.VERSION.SDK_INT >= 34) {
                    try {
                        ServiceCompat.startForeground(this, Notifications.ID_DRIVING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                    } catch (_: Exception) {}
                }
                false
            }
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun begin() {
        lastImuMotionNs = SystemClock.elapsedRealtimeNanos()
        registerCharging()
        planSensors()
        if (mode.holdsCpu && cpuLock == null) {
            // Compatibility: without a wake-up accelerometer (or a FIFO), sensors stop while the CPU sleeps.
            cpuLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CrashGuard:compat").apply { setReferenceCounted(false); acquire() }
        }
        registerWatch()
        startPassive()
        AutoStart.register(this, "driving mode") // Activity Recognition context for the detector's gate, when allowed
        handler.post { evaluateLocation() }
        registerCarMode()
        StepWatch.start(this, StepWatch.Owner.DRIVING)
        handler.postDelayed(tripTick, TRIP_TICK_MS)

        scope.launch {
            CrashGuardApp.instance.settings.settings.collect { s ->
                handler.post { detector.updateConfig(DetectionConfig(sensitivity = s.sensitivity)) }
                if (s.soundDetection && micInForeground) startSound() else stopSound()
                publishStatus()
            }
        }
        scope.launch { VehicleContext.inVehicle.collect { v -> handler.post { detector.onVehicle(v) } } }
        // On-foot evidence vetoes crash candidates: steps from the step detector, and AR saying walking/running.
        scope.launch { StepWatch.steps.collect { t -> handler.post { detector.onSteps(t) } } }
        scope.launch {
            VehicleContext.onFootAtMs.collect { at ->
                if (at < 0) return@collect
                val t = SystemClock.elapsedRealtimeNanos() - (System.currentTimeMillis() - at).coerceAtLeast(0) * 1_000_000
                handler.post { detector.onFoot(t) }
            }
        }
        scope.launch {
            var wasActive = false
            AlertController.state.collect { st ->
                val active = st !is AlertState.Idle
                handler.post {
                    alertActive = active
                    if (wasActive && !active) detector.reset()
                    wasActive = active
                    updateBurst()
                }
                if (!active) bg { TripCoordinator.send(this@DrivingService, TripEvent.Tick(System.currentTimeMillis())) }
            }
        }
    }

    // ---- Sensors ----

    private fun caps(s: Sensor) = SensorCaps(s.fifoReservedEventCount, s.fifoMaxEventCount, s.minDelay, s.isWakeUpSensor)

    /** Prefer wake-up variants: their batches wake the CPU when due, so it can sleep in between. */
    private fun pick(type: Int, desiredHz: Int, minHz: Int): Picked? {
        val s = sm.getDefaultSensor(type, true) ?: sm.getDefaultSensor(type) ?: return null
        val latency = if (charging) PowerConfig.CHARGING_LATENCY_MS else PowerConfig.TARGET_LATENCY_MS
        return Picked(s, SensorPlanner.watch(caps(s), desiredHz, minHz, targetLatencyMs = latency))
    }

    private var charging = false
    private var chargingReceiver: BroadcastReceiver? = null

    private fun pluggedIn(): Boolean = try {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        (i?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    } catch (_: Exception) { false }

    /** Plugged in: quicker settings (2 s batches, gyro 100 Hz, baro 25 Hz). Unplugged: the low-power ones. */
    private fun registerCharging() {
        charging = pluggedIn()
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val now = pluggedIn()
                handler.post {
                    if (now == charging || !started) return@post
                    charging = now
                    try { sm.unregisterListener(watchListener) } catch (_: Exception) {}
                    planSensors()
                    registerWatch()
                }
            }
        }
        val f = IntentFilter().apply { addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED) }
        ContextCompat.registerReceiver(this, r, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        chargingReceiver = r
    }

    private fun planSensors() {
        accel = pick(Sensor.TYPE_ACCELEROMETER, PowerConfig.ACCEL_WATCH_HZ, PowerConfig.ACCEL_MIN_HZ)
        gyro = pick(Sensor.TYPE_GYROSCOPE, if (charging) PowerConfig.CHARGING_GYRO_HZ else PowerConfig.GYRO_WATCH_HZ, PowerConfig.GYRO_MIN_HZ)
        baro = pick(Sensor.TYPE_PRESSURE, if (charging) PowerConfig.CHARGING_BARO_HZ else PowerConfig.BARO_WATCH_HZ, PowerConfig.BARO_MIN_HZ)
        mode = accel?.let { SensorPlanner.mode(it.rate, it.sensor.isWakeUpSensor) } ?: PowerMode.STREAMING
        _sensors.value = listOfNotNull(accel, gyro, baro).map { it.sensor.stringType }
    }

    private fun registerWatch() {
        for (p in listOfNotNull(accel, gyro, baro)) {
            val latencyMs = if (idleSensors) IdlePlan.latencyMs(caps(p.sensor), p.rate) else p.rate.latencyMs
            sm.registerListener(watchListener, p.sensor, p.rate.periodUs, latencyMs * 1_000, handler)
        }
        publishStatus()
    }

    private fun startBurst() {
        if (burstRegistered) return
        burstRegistered = true
        // Deliver what the FIFO holds first, then run at full rate with no batching.
        val a = accel
        if (a == null || !sm.flush(watchListener)) registerBurstListeners()
        publishStatus()
    }

    private fun registerBurstListeners() {
        if (!burstRegistered) return
        for (p in listOfNotNull(accel, gyro, baro)) {
            sm.registerListener(burstListener, p.sensor, SensorManager.SENSOR_DELAY_FASTEST, 0, handler)
        }
    }

    private fun stopBurst() {
        if (!burstRegistered) return
        burstRegistered = false
        sm.unregisterListener(burstListener)
        // The watch listeners may have been left at the other batching length during the burst.
        val idle = IdlePlan.idle(stillForMs(SystemClock.elapsedRealtimeNanos()), imuMoving, false)
        if (idle != idleSensors) {
            idleSensors = idle
            try { sm.unregisterListener(watchListener) } catch (_: Exception) {}
            registerWatch()
        }
        publishStatus()
    }

    private abstract inner class Listener : SensorEventListener2 {
        override fun onSensorChanged(event: SensorEvent) = onSensor(event)
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val watchListener = object : Listener() {
        override fun onFlushCompleted(sensor: Sensor) {
            if (sensor == accel?.sensor) registerBurstListeners()
        }
    }

    private val burstListener = object : Listener() {
        override fun onFlushCompleted(sensor: Sensor) = Unit
    }

    private fun onSensor(event: SensorEvent) {
        val kind = when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> 0
            Sensor.TYPE_GYROSCOPE -> 1
            Sensor.TYPE_PRESSURE -> 2
            else -> return
        }
        // Both listeners may see the same samples during a burst; keep each sensor's timeline strictly increasing.
        if (event.timestamp <= lastTs[kind]) return
        lastTs[kind] = event.timestamp
        val v = event.values
        val r = when (kind) {
            0 -> detector.onAccel(event.timestamp, v[0], v[1], v[2])
            1 -> detector.onGyro(event.timestamp, v[0], v[1], v[2])
            else -> detector.onPressure(event.timestamp, v[0].toDouble())
        }
        handle(r)
        if (kind == 0) {
            updateBurst()
            if (event.timestamp - lastMotionCheckNs >= 2_000_000_000L) {
                lastMotionCheckNs = event.timestamp
                val moving = (detector.recentMotionStdG() ?: 1.0) > PowerConfig.IMU_MOVING_STD_G
                if (moving) lastImuMotionNs = event.timestamp
                if (moving != imuMoving) {
                    imuMoving = moving
                    evaluateLocation()
                }
                updateIdleSensors()
            }
            if (event.timestamp - lastStageCheckNs >= 15_000_000_000L) {
                // Stillness grows with time even when nothing changes: re-check now and then.
                lastStageCheckNs = event.timestamp
                evaluateLocation()
                updateIdleSensors()
            }
        }
    }

    private fun stillForMs(nowNs: Long) = (nowNs - lastImuMotionNs) / 1_000_000

    /** Longer sensor batches while the phone is still; back to the watch latency as soon as it moves. */
    private fun updateIdleSensors() {
        val idle = IdlePlan.idle(stillForMs(lastMotionCheckNs), imuMoving, detector.busy || alertActive || burstRegistered)
        if (idle == idleSensors) return
        idleSensors = idle
        if (!burstRegistered) {
            try { sm.unregisterListener(watchListener) } catch (_: Exception) {}
            registerWatch()
        }
        publishStatus()
    }

    private fun updateBurst() {
        val busy = detector.busy || alertActive
        if (_detectorBusy.value != detector.busy) {
            _detectorBusy.value = detector.busy
            if (!detector.busy) bg { TripCoordinator.send(this, TripEvent.Tick(System.currentTimeMillis())) }
        }
        val now = SystemClock.elapsedRealtime()
        when (burst.update(now, busy)) {
            BurstController.Change.ENTER -> {
                holdCpu(now)
                startBurst()
                handler.removeCallbacks(ticker)
                handler.post(ticker)
                evaluateLocation()
            }
            BurstController.Change.EXIT -> {
                stopBurst()
                handler.removeCallbacks(ticker)
                burstLock?.let { if (it.isHeld) it.release() }
                evaluateLocation()
            }
            null -> if (burst.burst && busy && now - burstLockAtMs > PowerConfig.CANDIDATE_WAKE_MS / 2) holdCpu(now)
        }
    }

    /** Short, self-expiring wake lock while a candidate is judged. The alert holds its own. */
    private fun holdCpu(now: Long) {
        val lock = burstLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CrashGuard:candidate")
            .apply { setReferenceCounted(false) }.also { burstLock = it }
        lock.acquire(PowerConfig.CANDIDATE_WAKE_MS)
        burstLockAtMs = now
    }

    /** Runs only during a burst, so the decision timing works even if sensors go quiet. */
    private val ticker = object : Runnable {
        override fun run() {
            handle(detector.onTick(SystemClock.elapsedRealtimeNanos()))
            updateBurst()
            if (burst.burst) handler.postDelayed(this, 500L)
        }
    }

    // ---- Location ----

    @SuppressLint("MissingPermission")
    private fun startPassive() {
        try {
            getSystemService(LocationManager::class.java)
                .requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 1_000L, 0f, passiveListener, thread.looper)
        } catch (_: Exception) {}
    }

    private val passiveListener = LocationListener { onLocationChanged(it) }

    /** Re-plans the location request. Called on each fix and when burst, stillness or motion change. */
    private fun evaluateLocation() {
        val now = SystemClock.elapsedRealtimeNanos()
        // Fixes that stopped arriving (indoors, GPS lost) are not evidence of moving.
        val fresh = lastFixAtNs >= 0 && now - lastFixAtNs <= FIX_STALE_NS
        val speeds = if (fresh) recentKmh.toList() else if (recentKmh.isEmpty()) emptyList() else listOf(0.0, 0.0)
        val next = LocationPlan.tier(speeds, burst.burst, stillForMs(now), imuMoving)
        if (next == tier) return
        tier = next
        requestLocation(next)
        publishStatus()
    }

    @SuppressLint("MissingPermission")
    private fun requestLocation(t: LocationTier) {
        removeActiveLocation()
        if (t == LocationTier.PAUSED) return
        if (AutoStart.playServicesAvailable(this)) {
            try {
                val priority = if (t.highAccuracy) Priority.PRIORITY_HIGH_ACCURACY else Priority.PRIORITY_BALANCED_POWER_ACCURACY
                val request = LocationRequest.Builder(priority, t.intervalMs)
                    .setMinUpdateIntervalMillis(1_000L)
                    .setWaitForAccurateLocation(false)
                    .build()
                val cb = object : LocationCallback() {
                    override fun onLocationResult(result: LocationResult) { result.locations.forEach(::onLocationChanged) }
                }
                LocationServices.getFusedLocationProviderClient(this).requestLocationUpdates(request, cb, thread.looper)
                fusedCallback = cb
                return
            } catch (_: Throwable) {}
        }
        try {
            getSystemService(LocationManager::class.java)
                .requestLocationUpdates(if (t.highAccuracy) LocationManager.GPS_PROVIDER else LocationManager.NETWORK_PROVIDER, t.intervalMs, 0f, this, thread.looper)
            gpsListening = true
        } catch (_: Exception) {
            toast("GPS unavailable")
        }
    }

    private fun removeActiveLocation() {
        fusedCallback?.let { cb -> try { LocationServices.getFusedLocationProviderClient(this).removeLocationUpdates(cb) } catch (_: Throwable) {} }
        fusedCallback = null
        if (gpsListening) try { getSystemService(LocationManager::class.java).removeUpdates(this) } catch (_: Exception) {}
        gpsListening = false
    }

    override fun onLocationChanged(location: Location) {
        // Fused and passive can deliver the same fix twice.
        if (location.elapsedRealtimeNanos <= lastFixNs) return
        lastFixNs = location.elapsedRealtimeNanos
        lastFixAtNs = SystemClock.elapsedRealtimeNanos()
        LocationCache.update(location)
        if (!location.hasSpeed()) return
        val kmh = location.speed * 3.6
        lastAccuracyM = if (location.hasAccuracy()) location.accuracy else null
        lastSpeedAccKmh = if (location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond * 3.6 else null
        _speedKmh.value = kmh
        recentKmh.addLast(kmh)
        while (recentKmh.size > 2) recentKmh.removeFirst()
        handle(detector.onLocation(location.elapsedRealtimeNanos, kmh, if (location.hasBearing()) location.bearing.toDouble() else null, lastAccuracyM))
        evaluateLocation()
        reportSpeedToTrip(kmh)
    }

    /** At most every 5 s, or at once when moving/stopped flips. */
    private fun reportSpeedToTrip(kmh: Double) {
        val now = System.currentTimeMillis()
        val moving = kmh >= 3.0
        if (now - lastTripSpeedMs < 5_000 && moving == lastTripMoving) return
        lastTripSpeedMs = now
        lastTripMoving = moving
        val acc = lastAccuracyM
        val sAcc = lastSpeedAccKmh
        bg { TripCoordinator.send(this, TripEvent.Speed(now, kmh, acc, sAcc)) }
    }

    override fun onProviderDisabled(provider: String) = Unit
    override fun onProviderEnabled(provider: String) = Unit

    // ---- Car mode while running (no reliable manifest broadcast) ----

    private fun registerCarMode() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val on = intent.action == UiModeManager.ACTION_ENTER_CAR_MODE
                bg { TripCoordinator.send(context, TripEvent.CarMode(System.currentTimeMillis(), on)) }
            }
        }
        val filter = IntentFilter().apply {
            addAction(UiModeManager.ACTION_ENTER_CAR_MODE)
            addAction(UiModeManager.ACTION_EXIT_CAR_MODE)
        }
        ContextCompat.registerReceiver(this, r, filter, ContextCompat.RECEIVER_EXPORTED)
        carModeReceiver = r
    }

    // ---- Results ----

    private fun handle(result: CandidateResult?) {
        result ?: return
        val record = EventRecord.from(result, System.currentTimeMillis())
        bg { CrashGuardApp.instance.events.append(record) }
        if (!result.fired) return
        val f = result.features
        val reason = String.format(
            Locale.US, "%d%% · %.1f g · %s km/h · %s",
            (result.score.probability * 100).toInt(), f.peakG,
            f.speedAtImpactKmh?.let { "%.0f".format(Locale.US, it) } ?: "?", f.direction,
        )
        scope.launch { AlertController.trigger(this@DrivingService, dryRun = false, reason = reason) }
    }

    private fun startSound() {
        if (sound != null) return
        val monitor = SoundMonitor { frame -> handler.post { handle(detector.onSound(frame)) } }
        if (monitor.start()) sound = monitor
    }

    private fun stopSound() {
        sound?.stop()
        sound = null
    }

    private fun publishStatus() {
        val next = PowerStatus(
            mode = mode,
            accelHz = accel?.rate?.hz ?: 0,
            gyroHz = gyro?.rate?.hz ?: 0,
            baroHz = baro?.rate?.hz ?: 0,
            batchMs = accel?.let { if (idleSensors) IdlePlan.latencyMs(caps(it.sensor), it.rate) else it.rate.latencyMs } ?: 0,
            burst = burstRegistered,
            location = tier,
            mic = sound != null,
            stage = tier?.let { LocationPlan.stage(it) },
        )
        val stageChanged = next.stage != _power.value.stage
        _power.value = next
        if (stageChanged && started) {
            DrivingTileService.refresh(this)
            DrivingShortcut.update(this)
        }
    }

    override fun onDestroy() {
        // Driving mode's notification simply goes away. No "trip ended" note replaces it.
        try { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        Notifications.cancel(this, Notifications.ID_DRIVING)
        Notifications.cancel(this, Notifications.ID_TRIP_END)
        Notifications.cancel(this, Notifications.ID_TRIP_TAP)
        StepWatch.stop(this, StepWatch.Owner.DRIVING)
        scope.cancel()
        stopSound()
        try { sm.unregisterListener(watchListener) } catch (_: Exception) {}
        try { sm.unregisterListener(burstListener) } catch (_: Exception) {}
        removeActiveLocation()
        try { getSystemService(LocationManager::class.java).removeUpdates(passiveListener) } catch (_: Exception) {}
        carModeReceiver?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        chargingReceiver?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
        cpuLock?.let { if (it.isHeld) it.release() }
        burstLock?.let { if (it.isHeld) it.release() }
        val app = applicationContext
        // A start that never went foreground was already reported by goForeground.
        if (started) bg {
            TripLog.log(app, "STOP", "Driving mode off")
            TripCoordinator.send(app, TripEvent.ServiceStopped(System.currentTimeMillis()))
            if (!TripCoordinator.current(app).autoTrip) AutoStart.unregister(app)
        }
        io.shutdown()
        _running.value = false
        DrivingTileService.refresh(this); DrivingShortcut.update(this)
        _autoStarted.value = false
        _speedKmh.value = 0.0
        _detectorBusy.value = false
        _power.value = PowerStatus()
        super.onDestroy()
    }

    /** Background work (event log, trip events), dropped quietly once the service is gone. */
    private fun bg(work: () -> Unit) {
        try { io.execute(work) } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    private fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun toast(text: String) {
        Handler(mainLooper).post { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
    }

    companion object {
        private const val TRIP_TICK_MS = 30_000L
        private const val FIX_STALE_NS = 30_000_000_000L
        const val ACTION_STOP = "dev.sahilkashid.crashguard.STOP_DRIVING"
        const val EXTRA_AUTO = "auto"
        const val EXTRA_ATTEMPT = "attempt"

        /** When the last start was asked for, so a slow start isn't mistaken for a dead one. */
        @Volatile var lastStartRequestMs = 0L

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running
        private val _autoStarted = MutableStateFlow(false)
        val autoStarted: StateFlow<Boolean> = _autoStarted
        private val _speedKmh = MutableStateFlow(0.0)
        val speedKmh: StateFlow<Double> = _speedKmh
        private val _sensors = MutableStateFlow<List<String>>(emptyList())
        val sensors: StateFlow<List<String>> = _sensors
        private val _detectorBusy = MutableStateFlow(false)
        val detectorBusy: StateFlow<Boolean> = _detectorBusy
        private val _power = MutableStateFlow(PowerStatus())
        val power: StateFlow<PowerStatus> = _power

        fun start(context: Context, auto: Boolean, attempt: Int = 0) {
            lastStartRequestMs = System.currentTimeMillis()
            ContextCompat.startForegroundService(
                context,
                Intent(context, DrivingService::class.java).putExtra(EXTRA_AUTO, auto).putExtra(EXTRA_ATTEMPT, attempt),
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, DrivingService::class.java))
        }

        /** The Home toggle: tells trip detection, then starts or stops. */
        fun startByUser(context: Context) {
            TripCoordinator.send(context, TripEvent.ManualStart(System.currentTimeMillis()))
            start(context, auto = false)
        }

        fun stopByUser(context: Context) {
            TripCoordinator.send(context, TripEvent.ManualStop(System.currentTimeMillis()))
            stop(context)
        }
    }
}
