package dev.sahilkashid.crashguard.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sahilkashid.crashguard.ui.theme.Palette

@Composable
fun HomeScreen(
    running: Boolean,
    auto: Boolean,
    autoTrip: Boolean,
    speedKmh: Double,
    signals: String,
    setupDone: Int,
    setupTotal: Int,
    contacts: Int,
    onToggle: () -> Unit,
    onTest: () -> Unit,
    onLockTest: () -> Unit,
    onSetup: () -> Unit,
    onSettings: () -> Unit,
    onEvents: () -> Unit,
) {
    AuroraBackground(speedMs = if (running) 7_000 else 16_000) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("CRASH GUARD", style = MaterialTheme.typography.labelSmall, color = Palette.Muted, modifier = Modifier.weight(1f))
                val ready = setupDone == setupTotal
                Pill(
                    if (ready) "READY" else "SETUP $setupDone/$setupTotal",
                    color = if (ready) Palette.Mint.copy(alpha = 0.18f) else Palette.Coral.copy(alpha = 0.22f),
                    textColor = if (ready) Palette.Mint else Palette.Coral,
                    onClick = onSetup,
                )
            }
            Spacer(Modifier.weight(1f))
            DriveOrb(running, onToggle)
            Spacer(Modifier.height(28.dp))
            Text(
                when {
                    running && auto -> "Auto trip · ${speedKmh.toInt()} km/h"
                    running -> "Watching · ${speedKmh.toInt()} km/h"
                    autoTrip -> "Auto trip on · starts when you drive"
                    else -> "Tap to start driving mode"
                },
                style = MaterialTheme.typography.titleMedium,
                color = if (running) Palette.Mint else Palette.Muted,
            )
            if (running && signals.isNotEmpty()) {
                Text(signals, style = MaterialTheme.typography.labelSmall, color = Palette.Lavender)
            }
            Text(
                if (contacts == 0) "No emergency contacts yet" else "$contacts contact${if (contacts == 1) "" else "s"} on alert",
                style = MaterialTheme.typography.bodyMedium,
                color = if (contacts == 0) Palette.Coral else Palette.Muted,
            )
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("TEST CRASH", Modifier.weight(1f), color = Palette.Coral, textColor = Palette.Wine, onClick = onTest)
                Pill("LOCK TEST", Modifier.weight(1f), color = Palette.Lavender.copy(alpha = 0.2f), textColor = Palette.Lavender, onClick = onLockTest)
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("SETTINGS", Modifier.weight(1f), onClick = onSettings)
                Pill("EVENTS", Modifier.weight(1f), onClick = onEvents)
            }
        }
    }
}

@Composable
private fun DriveOrb(running: Boolean, onToggle: () -> Unit) {
    val t = rememberInfiniteTransition(label = "orb")
    val spin by t.animateFloat(0f, 360f, infiniteRepeatable(tween(if (running) 2_600 else 12_000, easing = LinearEasing)), label = "spin")
    val ripple by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2_200, easing = FastOutSlowInEasing)), label = "ripple")
    val breathe by t.animateFloat(0.96f, 1.04f, infiniteRepeatable(tween(1_600), RepeatMode.Reverse), label = "breathe")
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) 0.9f else 1f, spring(Spring.DampingRatioMediumBouncy), label = "press")
    val glow by animateFloatAsState(if (running) 1f else 0f, tween(700), label = "glow")
    val core by animateColorAsState(if (running) Palette.Abyss else Palette.Indigo, tween(700), label = "core")

    Box(Modifier.size(300.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2
            if (glow > 0f) {
                for (i in 0 until 3) {
                    val p = (ripple + i / 3f) % 1f
                    drawCircle(Palette.Mint.copy(alpha = (1f - p) * 0.35f * glow), radius = r * (0.62f + 0.38f * p), style = Stroke(width = 3.dp.toPx()))
                }
                drawCircle(Brush.radialGradient(listOf(Palette.Mint.copy(alpha = 0.28f * glow), Color.Transparent), radius = r), radius = r)
            }
            rotate(spin) {
                drawCircle(
                    Brush.sweepGradient(
                        if (running) listOf(Palette.Mint, Palette.Sky, Palette.Lavender, Palette.Mint)
                        else listOf(Palette.Lavender.copy(alpha = 0.6f), Color.Transparent, Palette.Lavender.copy(alpha = 0.6f)),
                    ),
                    radius = r * 0.62f,
                    style = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
        Box(
            Modifier
                .size(170.dp)
                .scale(press * if (running) breathe else 1f)
                .clip(CircleShape)
                .clickable(interactionSource = interaction, indication = null, onClick = onToggle),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(Brush.radialGradient(listOf(core.copy(alpha = 1f), Palette.Night), center = Offset(size.width * 0.4f, size.height * 0.35f)))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("DRIVE", style = MaterialTheme.typography.labelSmall, color = Palette.Muted)
                Text(
                    if (running) "ON" else "OFF",
                    fontSize = 52.sp,
                    fontWeight = FontWeight.Black,
                    color = if (running) Palette.Mint else Palette.Text,
                )
            }
        }
    }
}
