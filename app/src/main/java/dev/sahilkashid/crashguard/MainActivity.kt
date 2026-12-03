package dev.sahilkashid.crashguard

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.unit.dp
import dev.sahilkashid.crashguard.trip.TripCoordinator
import dev.sahilkashid.crashguard.trip.TripEvent
import dev.sahilkashid.crashguard.trip.TripLog
import dev.sahilkashid.crashguard.trip.TripLogEntry
import dev.sahilkashid.crashguard.trip.DetectorInputs
import dev.sahilkashid.crashguard.trip.DetectorStatus
import dev.sahilkashid.crashguard.driving.TripWatcher
import dev.sahilkashid.crashguard.driving.TripWatcherService
import dev.sahilkashid.crashguard.alert.AlertController
import dev.sahilkashid.crashguard.data.EmergencyContact
import dev.sahilkashid.crashguard.data.Settings
import dev.sahilkashid.crashguard.driving.AutoStart
import dev.sahilkashid.crashguard.driving.DrivingService
import dev.sahilkashid.crashguard.ui.Check
import dev.sahilkashid.crashguard.ui.CheckKind
import dev.sahilkashid.crashguard.ui.Checks
import dev.sahilkashid.crashguard.ui.HomeScreen
import dev.sahilkashid.crashguard.ui.SettingsScreen
import dev.sahilkashid.crashguard.ui.SetupScreen
import dev.sahilkashid.crashguard.ui.EventsScreen
import dev.sahilkashid.crashguard.ui.shareEvents
import dev.sahilkashid.crashguard.data.EventRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.LaunchedEffect
import dev.sahilkashid.crashguard.ui.theme.CrashGuardTheme
import dev.sahilkashid.crashguard.ui.theme.Palette
import kotlinx.coroutines.launch

private enum class Screen { Home, Setup, Settings, Events }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { CrashGuardTheme { App() } }
        handleStart(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleStart(intent)
    }

    /** "Trip detected · tap to start": we're in the foreground now, so Android allows the start. */
    private fun handleStart(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_START_DRIVING, false) != true) return
        intent.removeExtra(EXTRA_START_DRIVING)
        if (DrivingService.running.value) return
        TripLog.log(this, "START", "You tapped Trip detected")
        try { DrivingService.startByUser(this) } catch (t: Exception) { TripLog.error(this, "Start from tap failed", t) }
    }

    companion object {
        const val EXTRA_START_DRIVING = "start_driving"
    }
}

/** Phone-number picker: the returned row is readable without READ_CONTACTS. */
private class PickPhone : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit) =
        Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data
}

@Composable
private fun App() {
    val context = LocalContext.current
    val repo = CrashGuardApp.instance.settings
    val scope = rememberCoroutineScope()
    val settings by repo.settings.collectAsStateWithLifecycle(initialValue = null)
    // Lifecycle-aware: nothing is collected or recomposed while the app is in the background or the screen is off.
    val running by DrivingService.running.collectAsStateWithLifecycle()
    val auto by DrivingService.autoStarted.collectAsStateWithLifecycle()
    val speed by DrivingService.speedKmh.collectAsStateWithLifecycle()
    val sensors by DrivingService.sensors.collectAsStateWithLifecycle()
    val power by DrivingService.power.collectAsStateWithLifecycle()
    var carChoices by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var screen by rememberSaveable { mutableStateOf(Screen.Home) }
    val eventLog = CrashGuardApp.instance.events
    val eventVersion by eventLog.version.collectAsStateWithLifecycle()
    var events by remember { mutableStateOf<List<EventRecord>>(emptyList()) }
    LaunchedEffect(eventVersion, screen) {
        if (screen == Screen.Events) events = withContext(Dispatchers.IO) { eventLog.read() }
    }
    var refresh by remember { mutableIntStateOf(0) }
    val asked = remember { mutableSetOf<String>() }
    var pendingAfterGrant by remember { mutableStateOf<(() -> Unit)?>(null) }

    LifecycleResumeEffect(Unit) {
        refresh++
        // Opening the app re-arms trip detection in case the phone dropped it.
        scope.launch(Dispatchers.Default) {
            val now = repo.current()
            if (now.autoStart) AutoStart.register(context, "app opened")
            TripWatcher.sync(context, now, "app opened")
        }
        onPauseOrDispose { }
    }
    val tripVersion by TripLog.version.collectAsStateWithLifecycle()
    var tripLog by remember { mutableStateOf<List<TripLogEntry>>(emptyList()) }
    LaunchedEffect(tripVersion, screen) {
        if (screen == Screen.Events) tripLog = withContext(Dispatchers.IO) { TripLog.entries(context).asReversed() }
    }
    val tripState by TripCoordinator.state.collectAsStateWithLifecycle()

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        refresh++
        if (result.values.all { it }) pendingAfterGrant?.invoke()
        pendingAfterGrant = null
    }
    val pickContact = rememberLauncherForActivityResult(PickPhone()) { uri ->
        if (uri != null) readContact(context, uri)?.let { scope.launch { repo.addContact(it) } }
    }

    fun request(perms: List<String>, then: (() -> Unit)? = null) {
        val key = perms.joinToString()
        val missing = perms.filterNot { Checks.granted(context, it) }
        when {
            missing.isEmpty() -> then?.invoke()
            key in asked && perms.none { (context as? ComponentActivity)?.shouldShowRequestPermissionRationale(it) == true } ->
                context.startActivity(Checks.appInfo(context)) // denied for good or restricted: App info
            else -> {
                asked += key
                pendingAfterGrant = then
                permissions.launch(missing.toTypedArray())
            }
        }
    }

    fun act(check: Check) {
        when (check.kind) {
            CheckKind.RUNTIME -> {
                if (check.id == "activity") {
                    request(check.permissions) { scope.launch { repo.setAutoStart(true) } }
                } else if (check.id == "bgloc" && !Checks.granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) {
                    request(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                } else {
                    request(check.permissions)
                }
            }
            CheckKind.FULL_SCREEN -> Checks.launchFirst(context, listOf(Checks.fullScreenIntent(context), Checks.appInfo(context)))
            CheckKind.OVERLAY -> Checks.launchFirst(context, listOf(Checks.overlayIntent(context), Checks.appInfo(context)))
            CheckKind.BATTERY -> Checks.launchFirst(context, listOf(Checks.batteryIntent(context), Checks.appInfo(context)))
            CheckKind.SAMSUNG_SLEEP -> {
                Toast.makeText(context, "Add Crash Guard to Never sleeping apps", Toast.LENGTH_LONG).show()
                Checks.launchFirst(context, Checks.samsungBatteryIntents(context))
            }
            CheckKind.RESTRICTED -> context.startActivity(Checks.appInfo(context))
            CheckKind.CONTACTS -> screen = Screen.Settings
        }
    }

    val s = settings ?: run {
        Box(Modifier.fillMaxSize().background(Palette.Night))
        return
    }
    val checks = remember(refresh, s) { Checks.all(context, s) }
    val required = checks.filter { it.required && it.ok != null }

    BackHandler(enabled = screen != Screen.Home) { screen = Screen.Home }

    AnimatedContent(
        targetState = screen,
        transitionSpec = {
            if (targetState == Screen.Home) {
                (fadeIn(tween(350)) + scaleIn(tween(450), initialScale = 0.9f)) togetherWith
                    (slideOutHorizontally(tween(400)) { it } + fadeOut(tween(300)))
            } else {
                (slideInHorizontally(tween(450)) { it } + fadeIn(tween(300))) togetherWith
                    (fadeOut(tween(300)) + scaleOut(tween(450), targetScale = 0.9f))
            }
        },
        label = "nav",
    ) { target ->
        when (target) {
            Screen.Home -> HomeScreen(
                running = running,
                auto = auto,
                autoTrip = s.autoStart,
                speedKmh = speed,
                signals = sensors.mapNotNull {
                    when {
                        it.endsWith("accelerometer") -> "ACCEL"
                        it.endsWith("gyroscope") -> "GYRO"
                        it.endsWith("pressure") -> "BARO"
                        else -> null
                    }
                }.let { if (s.soundDetection && it.isNotEmpty()) it + "MIC" else it }.joinToString(" · "),
                setupDone = required.count { it.ok == true },
                setupTotal = required.size,
                contacts = s.contacts.size,
                onToggle = {
                    if (running) {
                        DrivingService.stopByUser(context)
                    } else {
                        request(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) {
                            DrivingService.startByUser(context)
                        }
                    }
                },
                onTest = { AlertController.trigger(context, dryRun = true, reason = "Test") },
                onLockTest = {
                    AlertController.armTest(context, 10_000)
                    Toast.makeText(context, "Lock your phone now · alert in 10 s", Toast.LENGTH_LONG).show()
                },
                onSetup = { screen = Screen.Setup },
                onSettings = { screen = Screen.Settings },
                onEvents = { screen = Screen.Events },
            )
            Screen.Events -> EventsScreen(
                events = events,
                onBack = { screen = Screen.Home },
                onExport = {
                    scope.launch {
                        val json = withContext(Dispatchers.IO) { eventLog.exportJson() }
                        try { shareEvents(context, json) } catch (_: Exception) {
                            Toast.makeText(context, "Couldn't export", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onClear = { scope.launch(Dispatchers.IO) { eventLog.clear() } },
                tripLog = tripLog,
                onShareTripLog = {
                    scope.launch {
                        val text = withContext(Dispatchers.IO) { TripLog.exportText(context) }
                        try { shareText(context, "Crash Guard trip detector log", text) } catch (_: Exception) {
                            Toast.makeText(context, "Couldn't share", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onClearTripLog = { scope.launch(Dispatchers.IO) { TripLog.clear(context) } },
            )
            Screen.Setup -> SetupScreen(checks, ::act) { screen = Screen.Home }
            Screen.Settings -> SettingsScreen(
                settings = s,
                playServices = remember { AutoStart.playServicesAvailable(context) },
                onBack = { screen = Screen.Home },
                onAddContact = {
                    try { pickContact.launch(Unit) } catch (_: Exception) {
                        Toast.makeText(context, "No contacts app found", Toast.LENGTH_SHORT).show()
                    }
                },
                onRemoveContact = { scope.launch { repo.removeContact(it) } },
                onMoveContact = { from, to -> scope.launch { repo.moveContact(from, to) } },
                onRounds = { scope.launch { repo.setRounds(it) } },
                onFinalCall = { scope.launch { repo.setFinalCall(it) } },
                onCallNumber = { scope.launch { repo.setCallNumber(it) } },
                onCountdown = { scope.launch { repo.setCountdown(it) } },
                onSensitivity = { scope.launch { repo.setSensitivity(it) } },
                onSound = { on ->
                    if (on) {
                        request(listOf(Manifest.permission.RECORD_AUDIO)) { scope.launch { repo.setSound(true) } }
                    } else {
                        scope.launch { repo.setSound(false) }
                    }
                },
                onAutoStart = { on ->
                    if (on) {
                        request(listOf(Manifest.permission.ACTIVITY_RECOGNITION)) {
                            scope.launch {
                                if (AutoStart.register(context)) {
                                    repo.setAutoStart(true)
                                    TripCoordinator.send(context, TripEvent.AutoTrip(System.currentTimeMillis(), true))
                                } else {
                                    Toast.makeText(context, "Couldn't register with Play services", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    } else {
                        AutoStart.unregister(context)
                        TripCoordinator.send(context, TripEvent.AutoTrip(System.currentTimeMillis(), false))
                        scope.launch { repo.setAutoStart(false) }
                    }
                },
                onPickCar = {
                    val perms = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyList()
                    request(perms) {
                        val paired = bondedDevices(context)
                        if (paired.isEmpty()) {
                            Toast.makeText(context, "No paired Bluetooth devices", Toast.LENGTH_SHORT).show()
                        } else {
                            carChoices = paired
                        }
                    }
                },
                onClearCar = { scope.launch { repo.setCarBluetooth("", "") } },
                power = power,
                detectorStatus = remember(refresh, tripVersion, tripState, s, running) { detectorStatus(context, s, tripState.snoozed, running) },
                onTripWatcher = { on -> scope.launch { repo.setTripWatcher(on) } },
                onReset = { scope.launch { repo.resetTuning() } },
            )
        }
    }

    carChoices?.let { list ->
        CarPicker(list, onDismiss = { carChoices = null }) { picked ->
            carChoices = null
            scope.launch { repo.setCarBluetooth(picked.first, picked.second) }
        }
    }
}

@Composable
private fun CarPicker(devices: List<Pair<String, String>>, onDismiss: () -> Unit, onPick: (Pair<String, String>) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Indigo,
        title = { Text("Your car", color = Palette.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                devices.forEach { d ->
                    Text(
                        d.first,
                        style = MaterialTheme.typography.titleMedium,
                        color = Palette.Text,
                        modifier = Modifier.fillMaxWidth().clickable { onPick(d) }.padding(vertical = 12.dp),
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("CANCEL", color = Palette.Lavender) } },
    )
}

private fun detectorStatus(context: Context, s: Settings, snoozed: Boolean, driving: Boolean): List<String> {
    val d = TripLog.diag(context)
    val inputs = DetectorInputs(
        autoOn = s.autoStart,
        playServices = AutoStart.playServicesAvailable(context),
        activityPermission = Checks.granted(context, Manifest.permission.ACTIVITY_RECOGNITION),
        fineLocation = Checks.granted(context, Manifest.permission.ACCESS_FINE_LOCATION),
        backgroundLocation = Checks.granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION),
        notifications = Build.VERSION.SDK_INT < 33 || Checks.granted(context, Manifest.permission.POST_NOTIFICATIONS),
        batteryUnrestricted = Checks.ignoringBattery(context),
        carChosen = s.carBtAddress.isNotBlank(),
        bluetoothPermission = Build.VERSION.SDK_INT < 31 || Checks.granted(context, Manifest.permission.BLUETOOTH_CONNECT),
        registeredAtMs = d.registeredAtMs,
        registerOk = d.registerOk,
        registerError = d.registerError,
        lastEventAtMs = d.lastEventAtMs,
        lastEventText = d.lastEventText,
        snoozed = snoozed,
        driving = driving,
        nowMs = System.currentTimeMillis(),
    )
    val lines = DetectorStatus.lines(inputs)
    return if (s.autoStart) lines + (if (TripWatcherService.running.value) "Trip watcher running" else "Trip watcher not running") else lines
}

private fun shareText(context: Context, subject: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, subject)
        .putExtra(Intent.EXTRA_TEXT, text.ifBlank { "(empty)" })
    context.startActivity(Intent.createChooser(send, "Share trip log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@SuppressLint("MissingPermission")
private fun bondedDevices(context: Context): List<Pair<String, String>> = try {
    context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
        .map { (it.name ?: it.address) to it.address }
        .sortedBy { it.first.lowercase() }
} catch (_: SecurityException) {
    emptyList()
}

private fun readContact(context: Context, uri: Uri): EmergencyContact? = try {
    context.contentResolver.query(
        uri,
        arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
        null, null, null,
    )?.use { c ->
        if (!c.moveToFirst()) null else EmergencyContact(c.getString(0) ?: "", c.getString(1) ?: "").takeIf { it.number.isNotBlank() }
    }
} catch (_: Exception) {
    null
}
