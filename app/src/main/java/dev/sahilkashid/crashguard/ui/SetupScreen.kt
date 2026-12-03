package dev.sahilkashid.crashguard.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import dev.sahilkashid.crashguard.ui.theme.Palette
import kotlinx.coroutines.delay

@Composable
fun SetupScreen(
    checks: List<Check>,
    onAct: (Check) -> Unit,
    onBack: () -> Unit,
) {
    val required = checks.filter { it.required && it.ok != null }
    val done = required.count { it.ok == true }
    val progress by animateFloatAsState(if (required.isEmpty()) 1f else done / required.size.toFloat(), tween(900), label = "p")
    AuroraBackground(colors = listOf(Palette.Plum, Palette.Indigo, Palette.Abyss)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill("‹", onClick = onBack)
                Spacer(Modifier.width(14.dp))
                Text("Setup", style = MaterialTheme.typography.headlineLarge)
                Spacer(Modifier.weight(1f))
                Text("$done/${required.size}", style = MaterialTheme.typography.titleLarge, color = Palette.Mint)
            }
            Spacer(Modifier.height(14.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)),
                color = Palette.Mint,
                trackColor = Palette.Glass,
                drawStopIndicator = {},
            )
            Spacer(Modifier.height(10.dp))
            LazyColumn(contentPadding = PaddingValues(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(checks, key = { _, c -> c.id }) { i, c -> CheckRow(i, c) { onAct(c) } }
            }
        }
    }
}

@Composable
private fun CheckRow(index: Int, check: Check, onAct: () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(45L * index); shown = true }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(420), label = "a")
    val shift by animateFloatAsState(if (shown) 0f else 60f, tween(520), label = "s")
    val dot = when (check.ok) {
        true -> Palette.Mint
        false -> if (check.required) Palette.Coral else Palette.Lavender
        null -> Palette.Sky
    }
    Row(
        Modifier
            .graphicsLayer { this.alpha = alpha; translationX = shift }
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Palette.Glass)
            .clickable(enabled = check.ok != true, onClick = onAct)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(check.title, style = MaterialTheme.typography.titleMedium)
            Text(check.hint, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
        }
        Spacer(Modifier.width(10.dp))
        Text(
            when {
                check.ok == true -> "✓"
                check.ok == null -> "OPEN"
                else -> "GRANT"
            },
            style = MaterialTheme.typography.labelLarge,
            color = dot,
        )
    }
}
