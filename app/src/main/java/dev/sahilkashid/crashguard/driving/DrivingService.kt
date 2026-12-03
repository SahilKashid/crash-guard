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
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.sahilkashid.crashguard.CrashGuardApp
import dev.sahilkashid.crashguard.alert.AlertController
import dev.sahilkashid.crashguard.alert.AlertState
import dev.sahilkashid.crashguard.alert.LocationCache
import dev.sahilkashid.crashguard.alert.Notifications
import dev.sahilkashid.crashguard.detection.CrashDetector
import dev.sahilkashid.crashguard.detection.CrashEvent
import dev.sahilkashid.crashguard.detection.CrashThresholds
import dev.sahilkashid.crashguard.detection.DetectorConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.sqrt

/**
 * Driving mode. Foreground service that feeds the accelerometer, GPS speed and
 * (optionally) mic peaks into [CrashDetector] on one background thread.
 */
class DrivingService : Service(), SensorEventListener, LocationListener {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val detector = CrashDetector()
    private var wakeLock: PowerManager.WakeLock? = null
    private var sound: SoundMonitor? = null
    private var micInForeground = false
    private var started = false
    private var gravityFallback = false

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
        val withMic = has(Manifest.permission.RECORD_AUDIO) && android.os.Build.VERSION.SDK_INT >= 30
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
        val linear = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        val sensor = linear ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        gravityFallback = linear == null
        sensor?.let { sm.registerListener(this, it, SAMPLE_PERIOD_US, handler) }

        val lm = getSystemService(LocationManager::class.java)
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, thread.looper)
        } catch (_: Exception) {
            toast("GPS unavailable")
        }

        handler.post(ticker)

        scope.launch {
            CrashGuardApp.instance.settings.settings.collect { s ->
                handler.post { detector.updateConfig(DetectorConfig(impactG = s.impactG)) }
                if (s.soundDetection && micInForeground) startSound() else stopSound()
            }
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

    private val ticker = object : Runnable {
        override fun run() {
            detector.onTick(SystemClock.elapsedRealtime())?.let(::onCrash)
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val x = event.values[0].toDouble()
        val y = event.values[1].toDouble()
        val z = event.values[2].toDouble()
        var magnitude = sqrt(x * x + y * y + z * z)
        if (gravityFallback) magnitude = kotlin.math.abs(magnitude - CrashThresholds.STANDARD_GRAVITY)
        val g = magnitude / CrashThresholds.STANDARD_GRAVITY
        val atMs = event.timestamp / 1_000_000 // sensor timestamps share the elapsed-realtime base
        detector.onAcceleration(atMs, g)?.let(::onCrash)
        if (g > _peakG.value) _peakG.value = g
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onLocationChanged(location: Location) {
        LocationCache.update(location)
        if (!location.hasSpeed()) return
        val kmh = location.speed * 3.6
        _speedKmh.value = kmh
        detector.onSpeed(location.elapsedRealtimeNanos / 1_000_000, kmh)?.let(::onCrash)
    }

    override fun onProviderDisabled(provider: String) = Unit
    override fun onProviderEnabled(provider: String) = Unit

    private fun onCrash(event: CrashEvent) {
        val reason = String.format(
            Locale.US, "%.1f g at %.0f km/h%s", event.peakG, event.speedBeforeKmh,
            if (event.loudSound) " + loud bang" else "",
        )
        scope.launch { AlertController.trigger(this@DrivingService, dryRun = false, reason = reason) }
    }

    private fun startSound() {
        if (sound != null) return
        val monitor = SoundMonitor { at, db -> handler.post { detector.onSound(at, db)?.let(::onCrash) } }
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
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
        wakeLock?.let { if (it.isHeld) it.release() }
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
        private const val SAMPLE_PERIOD_US = 10_000 // 100 Hz

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running
        private val _autoStarted = MutableStateFlow(false)
        val autoStarted: StateFlow<Boolean> = _autoStarted
        private val _speedKmh = MutableStateFlow(0.0)
        val speedKmh: StateFlow<Double> = _speedKmh
        private val _peakG = MutableStateFlow(0.0)
        val peakG: StateFlow<Double> = _peakG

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
