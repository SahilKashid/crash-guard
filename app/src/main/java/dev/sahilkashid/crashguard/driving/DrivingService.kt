package dev.sahilkashid.crashguard.driving

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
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
 * Driving mode. A foreground service that streams the accelerometer, gyroscope and
 * barometer at the fastest rate the phone allows, location (fused when Play
 * services are present, else raw GPS), optional mic features, and in-vehicle
 * context into [CrashDetector] on one background thread.
 */
class DrivingService : Service(), SensorEventListener, LocationListener {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val logWriter = Executors.newSingleThreadExecutor()
    private val detector = CrashDetector()
    private var wakeLock: PowerManager.WakeLock? = null
    private var sound: SoundMonitor? = null
    private var micInForeground = false
    private var started = false
    private var fusedCallback: LocationCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("CrashGuard-detector").apply { start() }
        handler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val auto = intent?.getBooleanExtra(EXTRA_AUTO, false) == true
        if (!goForeground(auto)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            _running.value = true
            _autoStarted.value = auto
            begin()
        } else if (!auto) {
            _autoStarted.value = false // a manual start keeps it on after the drive ends
        }
        return START_STICKY
    }

    private fun goForeground(auto: Boolean): Boolean {
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            toast("Crash Guard needs precise location")
            return false
        }
        val notification = Notifications.driving(this, auto)
        val withMic = has(Manifest.permission.RECORD_AUDIO) && Build.VERSION.SDK_INT >= 30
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
            } catch (_: Exception) {
                false
            }
        }
    }

    @SuppressLint("MissingPermission", "WakelockTimeout")
    private fun begin() {
        // Sensors pause when the CPU sleeps; hold it awake while driving.
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CrashGuard:driving")
            .apply { setReferenceCounted(false); acquire() }

        val sm = getSystemService(SensorManager::class.java)
        val found = mutableListOf<String>()
        for (type in intArrayOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_PRESSURE)) {
            val sensor = sm.getDefaultSensor(type) ?: continue
            if (sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_FASTEST, handler)) found += sensor.stringType
        }
        _sensors.value = found

        startLocation()
        AutoStart.register(this) // in-vehicle context for the detector, when allowed
        handler.post(ticker)

        scope.launch {
            CrashGuardApp.instance.settings.settings.collect { s ->
                handler.post { detector.updateConfig(DetectionConfig(sensitivity = s.sensitivity)) }
                if (s.soundDetection && micInForeground) startSound() else stopSound()
            }
        }
        scope.launch {
            VehicleContext.inVehicle.collect { v -> handler.post { detector.onVehicle(v) } }
        }
        scope.launch {
            var wasActive = false
            AlertController.state.collect { st ->
                val active = st !is AlertState.Idle
                if (wasActive && !active) handler.post { detector.reset() }
                wasActive = active
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (AutoStart.playServicesAvailable(this)) {
            try {
                val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
                    .setMinUpdateIntervalMillis(500L)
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
                .requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, thread.looper)
        } catch (_: Exception) {
            toast("GPS unavailable")
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            handle(detector.onTick(SystemClock.elapsedRealtimeNanos()))
            handler.postDelayed(this, 500L)
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        // Sensor timestamps share the elapsed-realtime base.
        val v = event.values
        val r = when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> detector.onAccel(event.timestamp, v[0], v[1], v[2])
            Sensor.TYPE_GYROSCOPE -> detector.onGyro(event.timestamp, v[0], v[1], v[2])
            Sensor.TYPE_PRESSURE -> detector.onPressure(event.timestamp, v[0].toDouble())
            else -> null
        }
        handle(r)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onLocationChanged(location: Location) {
        LocationCache.update(location)
        if (!location.hasSpeed()) return
        val kmh = location.speed * 3.6
        _speedKmh.value = kmh
        handle(detector.onLocation(location.elapsedRealtimeNanos, kmh, if (location.hasBearing()) location.bearing.toDouble() else null))
    }

    override fun onProviderDisabled(provider: String) = Unit
    override fun onProviderEnabled(provider: String) = Unit

    private fun handle(result: CandidateResult?) {
        result ?: return
        val record = EventRecord.from(result, System.currentTimeMillis())
        logWriter.execute { CrashGuardApp.instance.events.append(record) }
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

    override fun onDestroy() {
        scope.cancel()
        stopSound()
        try { getSystemService(SensorManager::class.java).unregisterListener(this) } catch (_: Exception) {}
        try { getSystemService(LocationManager::class.java).removeUpdates(this) } catch (_: Exception) {}
        fusedCallback?.let { cb -> try { LocationServices.getFusedLocationProviderClient(this).removeLocationUpdates(cb) } catch (_: Throwable) {} }
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
        logWriter.shutdown()
        wakeLock?.let { if (it.isHeld) it.release() }
        val app = applicationContext
        CoroutineScope(Dispatchers.Default).launch {
            if (!CrashGuardApp.instance.settings.current().autoStart) AutoStart.unregister(app)
        }
        _running.value = false
        _autoStarted.value = false
        _speedKmh.value = 0.0
        super.onDestroy()
    }

    private fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun toast(text: String) {
        Handler(mainLooper).post { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
    }

    companion object {
        const val ACTION_STOP = "dev.sahilkashid.crashguard.STOP_DRIVING"
        const val EXTRA_AUTO = "auto"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running
        private val _autoStarted = MutableStateFlow(false)
        val autoStarted: StateFlow<Boolean> = _autoStarted
        private val _speedKmh = MutableStateFlow(0.0)
        val speedKmh: StateFlow<Double> = _speedKmh
        private val _sensors = MutableStateFlow<List<String>>(emptyList())
        val sensors: StateFlow<List<String>> = _sensors

        fun start(context: Context, auto: Boolean) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DrivingService::class.java).putExtra(EXTRA_AUTO, auto),
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, DrivingService::class.java))
        }
    }
}
