package dev.sahilkashid.crashguard.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import dev.sahilkashid.crashguard.alert.Notifications
import dev.sahilkashid.crashguard.data.Settings as AppSettings

enum class CheckKind { RUNTIME, FULL_SCREEN, OVERLAY, BATTERY, SAMSUNG_SLEEP, RESTRICTED, CONTACTS }

data class Check(
    val id: String,
    val title: String,
    val hint: String,
    val ok: Boolean?,
    val required: Boolean,
    val kind: CheckKind,
    val permissions: List<String> = emptyList(),
)

object Checks {
    fun granted(context: Context, p: String) =
        ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    fun all(context: Context, settings: AppSettings): List<Check> = buildList {
        if (Build.VERSION.SDK_INT >= 33) {
            add(Check("notif", "Notifications", "Alert + driving notice", granted(context, Manifest.permission.POST_NOTIFICATIONS), true, CheckKind.RUNTIME, listOf(Manifest.permission.POST_NOTIFICATIONS)))
        }
        add(Check("fsi", "Full-screen alerts", "Countdown over the lock screen", Notifications.canUseFullScreenIntent(context), true, CheckKind.FULL_SCREEN))
        add(Check("loc", "Precise location", "Speed + map link", granted(context, Manifest.permission.ACCESS_FINE_LOCATION), true, CheckKind.RUNTIME, listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)))
        add(Check("bgloc", "Location · all the time", "Pick \"Allow all the time\"", granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION), true, CheckKind.RUNTIME, listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)))
        add(Check("sms", "SMS", "Texts your contacts", granted(context, Manifest.permission.SEND_SMS), true, CheckKind.RUNTIME, listOf(Manifest.permission.SEND_SMS)))
        add(Check("call", "Phone", "Places the call", granted(context, Manifest.permission.CALL_PHONE), true, CheckKind.RUNTIME, listOf(Manifest.permission.CALL_PHONE)))
        add(Check("phonestate", "Call status", "Knows when a call ends, to move on", granted(context, Manifest.permission.READ_PHONE_STATE), true, CheckKind.RUNTIME, listOf(Manifest.permission.READ_PHONE_STATE)))
        add(Check("calllog", "Call log", "Optional · tells answered from unanswered", granted(context, Manifest.permission.READ_CALL_LOG), false, CheckKind.RUNTIME, listOf(Manifest.permission.READ_CALL_LOG)))
        add(Check("contacts", "Emergency contacts", "${settings.contacts.size} chosen", settings.contacts.isNotEmpty(), true, CheckKind.CONTACTS))
        add(Check("battery", "Unrestricted battery", "Stops Android pausing detection", ignoringBattery(context), true, CheckKind.BATTERY))
        add(Check("samsung", "Never sleeping apps", "Samsung: Battery › Background usage limits", null, true, CheckKind.SAMSUNG_SLEEP))
        add(Check("restricted", "Restricted settings", "If SMS or Call log is greyed out: App info › ⋮ › Allow restricted settings", null, false, CheckKind.RESTRICTED))
        add(Check("overlay", "Appear on top", "Optional · alert opens even while you use another app", Settings.canDrawOverlays(context), false, CheckKind.OVERLAY))
        add(Check("mic", "Microphone", "Optional · loud-bang cue", granted(context, Manifest.permission.RECORD_AUDIO), false, CheckKind.RUNTIME, listOf(Manifest.permission.RECORD_AUDIO)))
        // Granting it here also turns auto trip detection on; before 0.3.0 fix builds it only granted the permission.
        add(Check("activity", "Auto trip detection", "Physical activity · starts Driving mode when you drive", granted(context, Manifest.permission.ACTIVITY_RECOGNITION) && settings.autoStart, false, CheckKind.RUNTIME, listOf(Manifest.permission.ACTIVITY_RECOGNITION)))
        if (Build.VERSION.SDK_INT >= 31 && settings.carBtAddress.isNotBlank()) {
            add(Check("bt", "Nearby devices", "Optional · your car's Bluetooth starts trips", granted(context, Manifest.permission.BLUETOOTH_CONNECT), false, CheckKind.RUNTIME, listOf(Manifest.permission.BLUETOOTH_CONNECT)))
        }
    }

    fun ignoringBattery(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    fun overlayIntent(context: Context) =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", context.packageName, null))

    fun appInfo(context: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

    @SuppressLint("BatteryLife")
    fun batteryIntent(context: Context) =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", context.packageName, null))

    fun fullScreenIntent(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= 34) {
            Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", context.packageName, null))
        } else {
            appInfo(context)
        }

    /** Samsung Device care battery screen, falling back to App info. */
    fun samsungBatteryIntents(context: Context): List<Intent> = listOf(
        Intent().setClassName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
        Intent().setClassName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
        appInfo(context),
    )

    fun launchFirst(context: Context, intents: List<Intent>) {
        for (i in intents) {
            try {
                context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {}
        }
    }
}
