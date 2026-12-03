package dev.sahilkashid.crashguard.driving

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import dev.sahilkashid.crashguard.CrashGuardApp
import dev.sahilkashid.crashguard.alert.AlertController
import dev.sahilkashid.crashguard.alert.AlertState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Latest Activity Recognition verdict: is the phone in a vehicle? Feeds the detector's context gate. */
object VehicleContext {
    private val _inVehicle = MutableStateFlow(false)
    val inVehicle: StateFlow<Boolean> = _inVehicle
    fun set(value: Boolean) { _inVehicle.value = value }
}

/** Optional: start Driving mode on IN_VEHICLE enter, stop on exit. Needs Play services. */
object AutoStart {
    fun playServicesAvailable(context: Context): Boolean = try {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    } catch (_: Throwable) {
        false
    }

    fun hasPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun register(context: Context): Boolean {
        if (!playServicesAvailable(context) || !hasPermission(context)) return false
        val transitions = listOf(ActivityTransition.ACTIVITY_TRANSITION_ENTER, ActivityTransition.ACTIVITY_TRANSITION_EXIT).map {
            ActivityTransition.Builder()
                .setActivityType(DetectedActivity.IN_VEHICLE)
                .setActivityTransition(it)
                .build()
        }
        return try {
            ActivityRecognition.getClient(context)
                .requestActivityTransitionUpdates(ActivityTransitionRequest(transitions), pendingIntent(context))
            true
        } catch (_: Throwable) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun unregister(context: Context) {
        if (!playServicesAvailable(context)) return
        try {
            ActivityRecognition.getClient(context).removeActivityTransitionUpdates(pendingIntent(context))
        } catch (_: Throwable) {}
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 10, Intent(context, TransitionReceiver::class.java).setAction(ACTION_TRANSITION),
        // Play services fills in the result extras, so this one must be mutable. It is explicit.
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    const val ACTION_TRANSITION = "dev.sahilkashid.crashguard.ACTIVITY_TRANSITION"
}

class TransitionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return
        val last = ActivityTransitionResult.extractResult(intent)?.transitionEvents
            ?.lastOrNull { it.activityType == DetectedActivity.IN_VEHICLE } ?: return
        val entered = last.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER
        VehicleContext.set(entered)
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                if (!CrashGuardApp.instance.settings.current().autoStart) return@launch
                if (entered && !DrivingService.running.value) {
                    try { DrivingService.start(context, auto = true) } catch (_: Exception) {}
                } else if (!entered && DrivingService.running.value && DrivingService.autoStarted.value &&
                    AlertController.state.value is AlertState.Idle
                ) {
                    DrivingService.stop(context)
                }
            } finally {
                pending.finish()
            }
        }
    }
}

/** Re-registers auto-start after a reboot or an app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                if (CrashGuardApp.instance.settings.current().autoStart) AutoStart.register(context)
            } finally {
                pending.finish()
            }
        }
    }
}
