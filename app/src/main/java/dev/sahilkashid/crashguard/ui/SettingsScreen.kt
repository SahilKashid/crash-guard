package dev.sahilkashid.crashguard.ui

import dev.sahilkashid.crashguard.BuildConfig
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.sahilkashid.crashguard.alert.EmergencyNumbers
import dev.sahilkashid.crashguard.data.EmergencyContact
import dev.sahilkashid.crashguard.data.Settings
import dev.sahilkashid.crashguard.detection.AlertDefaults
import dev.sahilkashid.crashguard.detection.Sensitivity
import dev.sahilkashid.crashguard.power.PowerStatus
import dev.sahilkashid.crashguard.ui.theme.Palette

@Composable
fun SettingsScreen(
    settings: Settings,
    playServices: Boolean,
    onBack: () -> Unit,
    onAddContact: () -> Unit,
    onRemoveContact: (EmergencyContact) -> Unit,
    onMoveContact: (Int, Int) -> Unit,
    onRounds: (Int) -> Unit,
    onFinalCall: (Boolean) -> Unit,
    onCallNumber: (String) -> Unit,
    onCountdown: (Int) -> Unit,
    onSensitivity: (Sensitivity) -> Unit,
    onSound: (Boolean) -> Unit,
    onAutoStart: (Boolean) -> Unit,
    onPickCar: () -> Unit,
    onClearCar: () -> Unit,
    power: PowerStatus,
    onReset: () -> Unit,
    detectorStatus: List<String> = emptyList(),
    onTripWatcher: (Boolean) -> Unit = {},
) {
    AuroraBackground(colors = listOf(Palette.Abyss, Palette.Indigo, Palette.Plum)) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Spacer(Modifier.height(0.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill("‹", onClick = onBack)
                Spacer(Modifier.width(14.dp))
                Text("Settings", style = MaterialTheme.typography.headlineLarge)
            }

            Card("CALL ORDER") {
                settings.contacts.forEachIndexed { i, c ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}", style = MaterialTheme.typography.headlineLarge, color = Palette.Mint, modifier = Modifier.width(36.dp))
                        Column(Modifier.weight(1f)) {
                            Text(c.name.ifBlank { c.number }, style = MaterialTheme.typography.titleMedium)
                            Text(c.number, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
                        }
                        IconText("▲", enabled = i > 0) { onMoveContact(i, i - 1) }
                        IconText("▼", enabled = i < settings.contacts.size - 1) { onMoveContact(i, i + 1) }
                        IconText("✕", color = Palette.Coral) { onRemoveContact(c) }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Pill("+ ADD CONTACT", Modifier.fillMaxWidth(), color = Palette.Mint, textColor = Palette.Night, onClick = onAddContact)
            }

            Card("ROUNDS") {
                SegmentedPills(listOf(1, 2, 3, 5), settings.callRounds, label = { "$it×" }, onSelect = onRounds)
                Spacer(Modifier.height(8.dp))
                Text("Calls everyone in order, up to this many times, until someone stays on the line", style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
            }

            Card("FINALLY CALL") {
                Toggle("Last step", "After all rounds", settings.finalCall, onFinalCall)
                var number by remember { mutableStateOf(settings.callNumber) }
                OutlinedTextField(
                    value = number,
                    onValueChange = { number = it.filter { ch -> ch.isDigit() || ch in "+ -" }; onCallNumber(number) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.titleLarge,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Palette.Mint, unfocusedBorderColor = Palette.GlassStrong, cursorColor = Palette.Mint,
                    ),
                )
                if (EmergencyNumbers.isLikelyEmergency(number)) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Android opens the dialer for emergency numbers instead of auto-calling. Use a family number to auto-call on speaker.",
                        style = MaterialTheme.typography.bodyMedium, color = Palette.Lavender,
                    )
                }
            }

            Card("COUNTDOWN") {
                var v by remember(settings.countdownSeconds) { mutableFloatStateOf(settings.countdownSeconds.toFloat()) }
                Big("${v.toInt()} s")
                Slider(
                    value = v,
                    onValueChange = { v = (it / 5).toInt() * 5f },
                    onValueChangeFinished = { onCountdown(v.toInt()) },
                    valueRange = AlertDefaults.COUNTDOWN_MIN_S.toFloat()..AlertDefaults.COUNTDOWN_MAX_S.toFloat(),
                    colors = sliderColors(),
                )
            }

            Card("SENSITIVITY") {
                SegmentedPills(Sensitivity.entries, settings.sensitivity, label = { it.label.uppercase() }, onSelect = onSensitivity)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Fires at ${(settings.sensitivity.fireProbability * 100).toInt()}% crash score",
                    style = MaterialTheme.typography.bodyMedium, color = Palette.Muted,
                )
            }

            Card("TRIPS") {
                Toggle(
                    "Auto trip detection",
                    if (playServices) "Starts and stops Driving mode for you" else "Needs Google Play services",
                    settings.autoStart && playServices,
                    if (playServices) onAutoStart else { _ -> },
                )
                if (settings.autoStart) {
                    Toggle("Trip watcher", "Keeps detection alive · silent notification", settings.tripWatcher, onTripWatcher)
                }
                if (detectorStatus.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("Detector status", style = MaterialTheme.typography.labelSmall, color = Palette.Lavender)
                    detectorStatus.forEachIndexed { i, line ->
                        Text(
                            line,
                            style = if (i == 0) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                            color = when {
                                line.startsWith("Missing") || line.startsWith("Not registered") || line.endsWith("not running") -> Palette.Coral
                                i == 0 -> Palette.Mint
                                else -> Palette.Muted
                            },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Car Bluetooth", style = MaterialTheme.typography.titleMedium)
                        Text(
                            settings.carBtName.ifBlank { if (settings.carBtAddress.isBlank()) "Optional · instant start" else settings.carBtAddress },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (settings.carBtAddress.isBlank()) Palette.Muted else Palette.Mint,
                        )
                    }
                    if (settings.carBtAddress.isNotBlank()) IconText("✕", color = Palette.Coral, onClick = onClearCar)
                    Pill(if (settings.carBtAddress.isBlank()) "PICK" else "CHANGE", Modifier.width(104.dp), compact = true, onClick = onPickCar)
                }
            }

            Card("SIGNALS") {
                Toggle("Loud-bang cue", "Mic level only · uses more battery", settings.soundDetection, onSound)
            }

            Card("BATTERY") {
                power.lines().forEachIndexed { i, line ->
                    Text(
                        line,
                        style = if (i == 0) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                        color = if (i == 0) Palette.Mint else Palette.Muted,
                    )
                }
                if (power.mode == null) {
                    Text(
                        if (settings.autoStart && playServices) "Activity Recognition watches for trips" else "Nothing runs",
                        style = MaterialTheme.typography.bodyMedium, color = Palette.Muted,
                    )
                }
            }

            Card("QUICK SETTINGS") {
                Text("Driving mode tile", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Swipe down twice, tap the pencil, and drag Crash Guard into your Quick Settings to switch Driving mode on or off.",
                    style = MaterialTheme.typography.bodyMedium, color = Palette.Muted,
                )
            }

            Pill("RESET TUNING", Modifier.fillMaxWidth(), onClick = onReset)
            Text(
                "Crash Guard ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.Muted,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Card(label: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Palette.Glass).padding(18.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Palette.Lavender)
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun IconText(text: String, enabled: Boolean = true, color: androidx.compose.ui.graphics.Color = Palette.Lavender, onClick: () -> Unit) {
    Text(
        text,
        color = if (enabled) color else Palette.GlassStrong,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.clip(RoundedCornerShape(50)).clickable(enabled = enabled, onClick = onClick).padding(10.dp),
    )
}

@Composable
private fun Big(text: String) = Text(text, style = MaterialTheme.typography.headlineLarge, color = Palette.Mint)

@Composable
private fun sliderColors() = SliderDefaults.colors(
    thumbColor = Palette.Mint, activeTrackColor = Palette.Mint, inactiveTrackColor = Palette.GlassStrong,
)

@Composable
private fun Toggle(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(hint, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Palette.Night, checkedTrackColor = Palette.Mint,
                uncheckedThumbColor = Palette.Lavender, uncheckedTrackColor = Palette.Glass, uncheckedBorderColor = Palette.GlassStrong,
            ),
        )
    }
}
