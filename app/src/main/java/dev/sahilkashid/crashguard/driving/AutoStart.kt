package dev.sahilkashid.crashguard.driving

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.UiModeManager
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityRecognitionResult
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import dev.sahilkashid.crashguard.CrashGuardApp
import dev.sahilkashid.crashguard.trip.Activity
import dev.sahilkashid.crashguard.trip.TripCoordinator
import dev.sahilkashid.crashguard.trip.TripEvent
import dev.sahilkashid.crashguard.trip.TripLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Latest Activity Recognition view, for the detector's context gate and the location plan. */
object VehicleContext {
    private val _inVehicle = MutableStateFlow(false)
    val inVehicle: StateFlow<Boolean> = _inVehicle
    /** Wall time AR started saying STILL, or -1. */
    private val _stillSinceMs = MutableStateFlow(-1L)
    val stillSinceMs: StateFlow<Long> = _stillSinceMs

    /** Wall time Activity Recognition last said walking, running or on foot, or -1. */
    private val _onFootAtMs = MutableStateFlow(-1L)
    val onFootAtMs: StateFlow<Long> = _onFootAtMs

    fun set(value: Boolean) { _inVehicle.value = value }

    fun activity(type: Activity, confidence: Int, atMs: Long) {
        if (type == Activity.IN_VEHICLE && confidence >= 50) _inVehicle.value = true
        // "In a vehicle" used to last until an EXIT transition, which can come minutes late (or never):
        // being on foot ends it at once.
        if ((type == Activity.WALKING || type == Activity.RUNNING || type == Activity.ON_FOOT) && confidence >= 50) {
            _inVehicle.value = false
            _onFootAtMs.value = atMs
        }
        if (type == Activity.STILL && confidence >= 60) {
            if (_stillSinceMs.value < 0) _stillSinceMs.value = atMs
        } else if (type != Activity.STILL && type != Activity.UNKNOWN && type != Activity.TILTING) {
            _stillSinceMs.value = -1
        }
    }
}

/**
 * Auto trip detection's low-power signals. None of these keep the CPU awake:
 * Activity Recognition transitions and 30 s activity updates (computed on the sensor hub),
 * passive location (fixes other apps already asked for), and a short GPS speed check
 * when Activity Recognition hints at a vehicle (it ends as soon as a trip starts). Car Bluetooth and car mode come as broadcasts.
 */
object AutoStart {
    private const val ACTIVITY_INTERVAL_MS = 30_000L
    private const val PROBE_INTERVAL_MS = 5_000L
    private const val PROBE_DURATION_MS = 180_000L
    private const val REARM_MS = 6 * 60 * 60_000L
    const val ACTION_REARM = "dev.sahilkashid.crashguard.REARM"

    fun playServicesAvailable(context: Context): Boolean = try {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    } catch (_: Throwable) {
        false
    }

    fun hasPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    private fun hasBackgroundLocation(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Registers the trip signals, logging why not or what Play services said. Safe to repeat. */
    @SuppressLint("MissingPermission")
    fun register(context: Context, why: String = "app"): Boolean {
        val app = context.applicationContext
        if (!playServicesAvailable(app)) {
            TripLog.log(app, "REG", "Not registered ($why): Google Play services unavailable")
            TripLog.registered(app, false, "No Google Play services")
            return false
        }
        if (!hasPermission(app)) {
            TripLog.log(app, "REG", "Not registered ($why): Physical activity permission missing")
            TripLog.registered(app, false, "Physical activity not allowed")
            return false
        }
        val transitions = listOf(ActivityTransition.ACTIVITY_TRANSITION_ENTER, ActivityTransition.ACTIVITY_TRANSITION_EXIT).map {
            ActivityTransition.Builder()
                .setActivityType(DetectedActivity.IN_VEHICLE)
                .setActivityTransition(it)
                .build()
        }
        val ok = try {
            val client = ActivityRecognition.getClient(app)
            // The calls are asynchronous: failures arrive on the task, not as exceptions here.
            client.requestActivityTransitionUpdates(ActivityTransitionRequest(transitions), transitionIntent(app))
                .addOnSuccessListener {
                    TripLog.log(app, "REG", "AR transitions registered ($why)")
                    TripLog.registered(app, true, null)
                }
                .addOnFailureListener {
                    TripLog.error(app, "AR transitions not registered ($why)", it)
                    TripLog.registered(app, false, it.message ?: it.javaClass.simpleName)
                }
            client.requestActivityUpdates(ACTIVITY_INTERVAL_MS, activityIntent(app))
                .addOnFailureListener { TripLog.error(app, "AR activity updates not registered ($why)", it) }
            true
        } catch (t: Throwable) {
            TripLog.error(app, "AR registration threw ($why)", t)
            TripLog.registered(app, false, t.message ?: t.javaClass.simpleName)
            false
        }
        if (ok) {
            if (hasBackgroundLocation(app)) {
                try {
                    app.getSystemService(LocationManager::class.java)
                        .requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 5_000L, 0f, locationIntent(app, PASSIVE))
                } catch (t: Exception) {
                    TripLog.error(app, "Passive location not registered", t)
                }
            } else {
                TripLog.log(app, "REG", "No passive location or speed check: Location · all the time not allowed")
            }
            scheduleRearm(app)
        }
        return ok
    }

    /**
     * Re-registers every few hours from an inexact alarm, in case Play services or the phone dropped
     * the registrations (a Play services update, a Samsung clean-up). Inexact: batched with other wake-ups.
     */
    private fun scheduleRearm(context: Context) {
        try {
            val am = context.getSystemService(android.app.AlarmManager::class.java) ?: return
            am.setInexactRepeating(
                android.app.AlarmManager.ELAPSED_REALTIME,
                android.os.SystemClock.elapsedRealtime() + REARM_MS, REARM_MS, rearmIntent(context),
            )
        } catch (_: Exception) {}
    }

    private fun rearmIntent(context: Context) = PendingIntent.getBroadcast(
        context, 20, Intent(context, BootReceiver::class.java).setAction(ACTION_REARM),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    @SuppressLint("MissingPermission")
    fun unregister(context: Context) {
        stopProbe(context)
        try { context.getSystemService(android.app.AlarmManager::class.java)?.cancel(rearmIntent(context)) } catch (_: Exception) {}
        TripLog.unregistered(context)
        try { context.getSystemService(LocationManager::class.java).removeUpdates(locationIntent(context, PASSIVE)) } catch (_: Exception) {}
        if (!playServicesAvailable(context)) return
        try {
            val client = ActivityRecognition.getClient(context)
            client.removeActivityTransitionUpdates(transitionIntent(context))
            client.removeActivityUpdates(activityIntent(context))
        } catch (_: Throwable) {}
    }

    /** A few minutes of balanced-power location to check the speed. Ends by itself. */
    @SuppressLint("MissingPermission")
    fun startProbe(context: Context) {
        if (!playServicesAvailable(context) || !hasBackgroundLocation(context)) {
            TripLog.log(context, "PROBE", "Speed check skipped: needs Location · all the time and Play services")
            return
        }
        try {
            // GPS accuracy: a start needs fixes within ±20 m (Wi-Fi/cell fixes wander enough to fake a drive).
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, PROBE_INTERVAL_MS)
                .setDurationMillis(PROBE_DURATION_MS)
                .build()
            LocationServices.getFusedLocationProviderClient(context).requestLocationUpdates(request, locationIntent(context, PROBE))
                .addOnFailureListener { TripLog.error(context, "Speed check refused", it) }
            TripLog.log(context, "PROBE", "Speed check: GPS every 5 s for up to 3 min")
        } catch (t: Throwable) {
            TripLog.error(context, "Speed check refused", t)
        }
    }

    fun stopProbe(context: Context) {
        if (!playServicesAvailable(context)) return
        try { LocationServices.getFusedLocationProviderClient(context).removeLocationUpdates(locationIntent(context, PROBE)) } catch (_: Throwable) {}
    }

    fun inCarMode(context: Context): Boolean =
        context.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_CAR

    private fun transitionIntent(context: Context) = broadcast(context, 10, TransitionReceiver::class.java, ACTION_TRANSITION)
    private fun activityIntent(context: Context) = broadcast(context, 11, TransitionReceiver::class.java, ACTION_ACTIVITY)
    private fun locationIntent(context: Context, kind: Int) =
        broadcast(context, 12 + kind, TripLocationReceiver::class.java, if (kind == PROBE) ACTION_PROBE else ACTION_PASSIVE)

    private fun broadcast(context: Context, code: Int, cls: Class<*>, action: String): PendingIntent = PendingIntent.getBroadcast(
        context, code, Intent(context, cls).setAction(action),
        // Play services and LocationManager fill in the result extras, so these must be mutable. They are explicit.
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    private const val PASSIVE = 0
    private const val PROBE = 1
    const val ACTION_TRANSITION = "dev.sahilkashid.crashguard.ACTIVITY_TRANSITION"
    const val ACTION_ACTIVITY = "dev.sahilkashid.crashguard.ACTIVITY_UPDATE"
    const val ACTION_PASSIVE = "dev.sahilkashid.crashguard.PASSIVE_FIX"
    const val ACTION_PROBE = "dev.sahilkashid.crashguard.PROBE_FIX"
}

private fun activityOf(type: Int): Activity = when (type) {
    DetectedActivity.IN_VEHICLE -> Activity.IN_VEHICLE
    DetectedActivity.ON_BICYCLE -> Activity.ON_BICYCLE
    DetectedActivity.ON_FOOT -> Activity.ON_FOOT
    DetectedActivity.WALKING -> Activity.WALKING
    DetectedActivity.RUNNING -> Activity.RUNNING
    DetectedActivity.STILL -> Activity.STILL
    DetectedActivity.TILTING -> Activity.TILTING
    else -> Activity.UNKNOWN
}

/** Activity Recognition transitions (IN_VEHICLE enter/exit) and periodic activity updates. */
class TransitionReceiver : BroadcastReceiver() {
    private companion object {
        @Volatile var lastTop: Int = -1
        @Volatile var lastLogMs = 0L
    }

    /** Updates come every 30 s: log changes, any vehicle hint, and otherwise one line per 10 min. */
    private fun logActivity(context: Context, result: ActivityRecognitionResult, now: Long) {
        val top = result.mostProbableActivity.type
        val vehicle = result.getActivityConfidence(DetectedActivity.IN_VEHICLE)
        val text = result.probableActivities.take(3).joinToString { "${activityOf(it.type).name.lowercase()} ${it.confidence}%" }
        if (top == lastTop && vehicle < 30 && now - lastLogMs < 600_000) {
            TripLog.noteSignal(context, "ACT $text", now)
            return
        }
        lastTop = top
        lastLogMs = now
        TripLog.log(context, "ACT", text)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val now = System.currentTimeMillis()
        val events = mutableListOf<TripEvent>()
        if (ActivityTransitionResult.hasResult(intent)) {
            val last = ActivityTransitionResult.extractResult(intent)?.transitionEvents
                ?.lastOrNull { it.activityType == DetectedActivity.IN_VEHICLE }
            TripLog.log(context, "AR", "Transitions: " + (ActivityTransitionResult.extractResult(intent)?.transitionEvents.orEmpty()
                .joinToString { "${activityOf(it.activityType).name.lowercase()} ${if (it.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER) "enter" else "exit"}" }
                .ifEmpty { "none" }))
            if (last != null) {
                val entered = last.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER
                VehicleContext.set(entered)
                events += if (entered) TripEvent.ArEnter(now) else TripEvent.ArExit(now)
            }
        }
        if (ActivityRecognitionResult.hasResult(intent)) {
            val result = ActivityRecognitionResult.extractResult(intent)
            if (result != null) {
                val top = result.mostProbableActivity
                val topType = activityOf(top.type)
                logActivity(context, result, now)
                VehicleContext.activity(topType, top.confidence, now)
                events += TripEvent.ArActivity(now, topType, top.confidence)
                // A vehicle hint below the top activity still counts towards a probe.
                result.probableActivities.firstOrNull { it.type == DetectedActivity.IN_VEHICLE && it !== top }?.let {
                    events += TripEvent.ArActivity(now, Activity.IN_VEHICLE, it.confidence)
                }
                // Car mode (Android Auto) has no reliable manifest broadcast; check it on each update.
                val car = AutoStart.inCarMode(context)
                if (car != TripCoordinator.current(context).carMode) {
                    TripLog.log(context, "CAR", "Car mode ${if (car) "on" else "off"} (seen on an AR update)")
                    events += TripEvent.CarMode(now, car)
                }
            }
        }
        if (!ActivityTransitionResult.hasResult(intent) && !ActivityRecognitionResult.hasResult(intent)) {
            TripLog.log(context, "ERR", "AR broadcast with no result (${intent.action})")
        }
        if (events.isEmpty()) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                events.forEach { TripCoordinator.send(context, it) }
            } finally {
                pending.finish()
            }
        }
    }
}

/** Passive and probe fixes while Driving mode is off. */
class TripLocationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (DrivingService.running.value) return // the service feeds its own, better fixes
        val source = if (intent.action == AutoStart.ACTION_PROBE) "Speed check" else "Passive"
        val fixes: List<Location> = when {
            LocationResult.hasResult(intent) -> LocationResult.extractResult(intent)?.locations.orEmpty()
            else -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(LocationManager.KEY_LOCATION_CHANGED, Location::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(LocationManager.KEY_LOCATION_CHANGED)
                },
            )
        }
        if (fixes.isEmpty()) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                fixes.sortedBy { it.time }.forEach { TripCoordinator.onIdleFix(context, it, source) }
            } finally {
                pending.finish()
            }
        }
    }
}

/** The chosen car's Bluetooth link, and car mode, as strong trip start/stop signals. */
class CarLinkReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val now = System.currentTimeMillis()
        val action = intent.action ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val settings = CrashGuardApp.instance.settings.current()
                when (action) {
                    BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                        val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        }
                        val connected = action == BluetoothDevice.ACTION_ACL_CONNECTED
                        val isCar = CarLink.isCar(settings.carBtAddress, device?.address)
                        TripLog.log(
                            context, "BT",
                            "${if (connected) "Connected" else "Disconnected"} ${if (isCar) "your car (${settings.carBtName.ifBlank { settings.carBtAddress }})" else "another device"}",
                        )
                        if (!isCar) return@launch
                        TripCoordinator.send(context, TripEvent.CarBluetooth(now, action == BluetoothDevice.ACTION_ACL_CONNECTED))
                    }
                    UiModeManager.ACTION_ENTER_CAR_MODE, UiModeManager.ACTION_EXIT_CAR_MODE -> {
                        val on = action == UiModeManager.ACTION_ENTER_CAR_MODE
                        TripLog.log(context, "CAR", "Car mode ${if (on) "on" else "off"}")
                        TripCoordinator.send(context, TripEvent.CarMode(now, on))
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}

/** Re-registers trip signals after a reboot, an app update, or from the rearm alarm, and restarts the trip watcher. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED && action != AutoStart.ACTION_REARM) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val settings = CrashGuardApp.instance.settings.current()
                val now = System.currentTimeMillis()
                val why = when (action) {
                    Intent.ACTION_BOOT_COMPLETED -> "boot"
                    Intent.ACTION_MY_PACKAGE_REPLACED -> "app update"
                    else -> "rearm"
                }
                if (action != AutoStart.ACTION_REARM) {
                    TripLog.log(context, "SYS", "Received $why")
                    // Nothing of ours runs after a reboot or update.
                    TripCoordinator.send(context, TripEvent.ServiceStopped(now))
                }
                TripCoordinator.send(context, TripEvent.AutoTrip(now, settings.autoStart))
                if (settings.autoStart) AutoStart.register(context, why)
                TripWatcher.sync(context, settings, why)
            } finally {
                pending.finish()
            }
        }
    }
}
