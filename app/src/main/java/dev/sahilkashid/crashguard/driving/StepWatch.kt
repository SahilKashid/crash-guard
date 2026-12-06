package dev.sahilkashid.crashguard.driving

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.sahilkashid.crashguard.trip.TripCoordinator
import dev.sahilkashid.crashguard.trip.TripLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

/**
 * The phone's hardware step detector, as evidence of being on foot: it vetoes walking-speed trip starts
 * and ends a trip once you get out and walk. It runs on the sensor hub (a fraction of a milliamp), is a
 * non-wake-up sensor (it never wakes the phone; steps wait in the FIFO until something else does),
 * and reports in batches. Used by the trip watcher and by Driving mode while either is on.
 */
object StepWatch {
    enum class Owner { WATCHER, DRIVING }

    private const val MAX_LATENCY_US = 20_000_000
    /** Driving mode needs steps quickly: they veto a crash candidate within its few-second decision window. */
    private const val DRIVING_LATENCY_US = 2_000_000
    private val owners = mutableSetOf<Owner>()
    private var listener: SensorEventListener? = null
    private var latencyUs = 0

    private val _steps = MutableSharedFlow<Long>(extraBufferCapacity = 256)
    /** Each step's sensor timestamp (elapsed-realtime nanos). */
    val steps: SharedFlow<Long> = _steps

    fun available(context: Context): Boolean =
        context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null

    @Synchronized
    fun start(context: Context, owner: Owner) {
        val app = context.applicationContext
        owners += owner
        val wanted = if (Owner.DRIVING in owners) DRIVING_LATENCY_US else MAX_LATENCY_US
        if (listener != null && latencyUs == wanted) return
        listener?.let { l -> listener = null; try { app.getSystemService(SensorManager::class.java)?.unregisterListener(l) } catch (_: Exception) {} }
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) return
        val sm = app.getSystemService(SensorManager::class.java) ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        if (sensor == null) {
            TripLog.log(app, "REG", "No step detector on this phone: walking is seen by Activity Recognition only")
            return
        }
        val l = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                // Event time is elapsed-realtime nanos; batched steps can be older than now.
                _steps.tryEmit(event.timestamp)
                val wall = System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - event.timestamp) / 1_000_000
                CoroutineScope(Dispatchers.Default).launch { TripCoordinator.onSteps(app, 1, wall) }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_NORMAL, wanted)) {
            listener = l
            latencyUs = wanted
            TripLog.log(app, "REG", "Step detector on (${owner.name.lowercase()})")
        }
    }

    @Synchronized
    fun stop(context: Context, owner: Owner) {
        owners -= owner
        if (owners.isNotEmpty()) {
            if (owner == Owner.DRIVING) { listener?.let { l -> listener = null; try { context.applicationContext.getSystemService(SensorManager::class.java)?.unregisterListener(l) } catch (_: Exception) {} }; start(context, owners.first()) }
            return
        }
        val l = listener ?: return
        listener = null
        try { context.applicationContext.getSystemService(SensorManager::class.java)?.unregisterListener(l) } catch (_: Exception) {}
    }
}
