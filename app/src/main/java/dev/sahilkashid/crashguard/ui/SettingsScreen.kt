package dev.sahilkashid.crashguard.ui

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
import dev.sahilkashid.crashguard.detection.CrashThresholds
import dev.sahilkashid.crashguard.ui.theme.Palette
import java.util.Locale

@Composable
fun SettingsScreen(
    settings: Settings,
    playServices: Boolean,
    onBack: () -> Unit,
    onAddContact: () -> Unit,
    onRemoveContact: (EmergencyContact) -> Unit,
    onCallNumber: (String) -> Unit,
    onCountdown: (Int) -> Unit,
    onImpactG: (Double) -> Unit,
    onSound: (Boolean) -> Unit,
    onAutoStart: (Boolean) -> Unit,
    onReset: () -> Unit,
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

            Card("CONTACTS") {
                settings.contacts.forEach { c ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(c.name.ifBlank { c.number }, style = MaterialTheme.typography.titleMedium)
                            Text(c.number, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
                        }
                        Text("✕", color = Palette.Coral, style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.clip(RoundedCornerShape(50)).clickable { onRemoveContact(c) }.padding(10.dp))
                    }
                }
                Spacer(Modifier.height(6.dp))
                Pill("+ ADD CONTACT", Modifier.fillMaxWidth(), color = Palette.Mint, textColor = Palette.Night, onClick = onAddContact)
            }

            Card("CALL") {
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
                    valueRange = CrashThresholds.COUNTDOWN_MIN_S.toFloat()..CrashThresholds.COUNTDOWN_MAX_S.toFloat(),
                    colors = sliderColors(),
                )
            }

            Card("IMPACT THRESHOLD") {
                var v by remember(settings.impactG) { mutableFloatStateOf(settings.impactG.toFloat()) }
                Big(String.format(Locale.US, "%.1f g", v))
                Slider(
                    value = v,
                    onValueChange = { v = Math.round(it * 2) / 2f },
                    onValueChangeFinished = { onImpactG(v.toDouble()) },
                    valueRange = CrashThresholds.IMPACT_G_MIN.toFloat()..CrashThresholds.IMPACT_G_MAX.toFloat(),
                    colors = sliderColors(),
                )
                Text("Lower = more sensitive", style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
            }

            Card("SIGNALS") {
                Toggle("Loud-bang cue", "Mic level only, nothing recorded", settings.soundDetection, onSound)
                Toggle(
                    "Auto-start in a car",
                    if (playServices) "Activity recognition" else "Needs Google Play services",
                    settings.autoStart && playServices,
                    if (playServices) onAutoStart else { _ -> },
                )
            }

            Pill("RESET TUNING", Modifier.fillMaxWidth(), onClick = onReset)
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
