package dev.sahilkashid.crashguard.ui

import android.content.Context
import android.content.Intent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.sahilkashid.crashguard.data.EventRecord
import dev.sahilkashid.crashguard.trip.TripLogEntry
import dev.sahilkashid.crashguard.ui.theme.Palette
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val timeFmt = DateTimeFormatter.ofPattern("d MMM, h:mm:ss a", Locale.US)

private enum class EventsTab(val label: String) { CRASHES("CRASHES"), TRIPS("TRIP LOG") }

@Composable
fun EventsScreen(
    events: List<EventRecord>,
    onBack: () -> Unit,
    onExport: () -> Unit,
    onClear: () -> Unit,
    tripLog: List<TripLogEntry> = emptyList(),
    onShareTripLog: () -> Unit = {},
    onClearTripLog: () -> Unit = {},
) {
    var tab by rememberSaveable { mutableStateOf(EventsTab.CRASHES) }
    AuroraBackground(colors = listOf(Palette.Indigo, Palette.Plum, Palette.Abyss)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill("‹", onClick = onBack)
                Spacer(Modifier.width(14.dp))
                Text("Events", style = MaterialTheme.typography.headlineLarge)
                Spacer(Modifier.weight(1f))
                Text(
                    "${if (tab == EventsTab.CRASHES) events.size else tripLog.size}",
                    style = MaterialTheme.typography.titleLarge, color = Palette.Lavender,
                )
            }
            Spacer(Modifier.height(12.dp))
            SegmentedPills(EventsTab.entries, tab, label = { it.label }, onSelect = { tab = it })
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (tab == EventsTab.CRASHES) {
                    Pill("EXPORT", Modifier.weight(1f), color = Palette.Mint, textColor = Palette.Night, onClick = onExport)
                    Pill("CLEAR", Modifier.weight(1f), onClick = onClear)
                } else {
                    Pill("SHARE", Modifier.weight(1f), color = Palette.Mint, textColor = Palette.Night, onClick = onShareTripLog)
                    Pill("CLEAR", Modifier.weight(1f), onClick = onClearTripLog)
                }
            }
            if (tab == EventsTab.TRIPS) {
                TripLogList(tripLog)
            } else if (events.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No candidates yet", style = MaterialTheme.typography.titleMedium, color = Palette.Muted)
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(events, key = { it.atMs.toString() + it.verdict }) { EventCard(it) }
                }
            }
        }
    }
}

private val logTimeFmt = DateTimeFormatter.ofPattern("d MMM HH:mm:ss", Locale.US)

private fun kindColor(kind: String) = when (kind) {
    "ERR" -> Palette.Coral
    "START", "STOP", "TRIP" -> Palette.Mint
    "REG", "SYS", "PROBE" -> Palette.Lavender
    else -> Palette.Sky
}

/** Newest first. Every signal the trip detector received, and what it did. */
@Composable
private fun TripLogList(entries: List<TripLogEntry>) {
    if (entries.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Nothing logged yet", style = MaterialTheme.typography.titleMedium, color = Palette.Muted)
        }
        return
    }
    LazyColumn(contentPadding = PaddingValues(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(entries) { e ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Palette.Glass).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(Modifier.width(78.dp)) {
                    Text(e.kind, style = MaterialTheme.typography.labelSmall, color = kindColor(e.kind))
                    Text(
                        logTimeFmt.format(Instant.ofEpochMilli(e.atMs).atZone(ZoneId.systemDefault())),
                        style = MaterialTheme.typography.labelSmall, color = Palette.Muted,
                    )
                }
                Text(e.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun EventCard(e: EventRecord) {
    var open by rememberSaveable(e.atMs) { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val bar by animateFloatAsState(if (shown) e.probability.toFloat() else 0f, tween(900), label = "bar")
    val press by animateFloatAsState(if (open) 1f else 0f, spring(Spring.DampingRatioMediumBouncy), label = "open")
    val accent = if (e.fired) Palette.Siren else Palette.Lavender
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(if (e.fired) Palette.Crimson.copy(alpha = 0.55f) else Palette.Glass)
            .clickable { open = !open }
            .animateContentSize(spring(Spring.DampingRatioLowBouncy))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(e.verdict.uppercase(), style = MaterialTheme.typography.labelSmall, color = accent)
                Text(timeFmt.format(Instant.ofEpochMilli(e.atMs).atZone(ZoneId.systemDefault())), style = MaterialTheme.typography.titleMedium)
            }
            Text("${(e.probability * 100).toInt()}%", style = MaterialTheme.typography.headlineLarge, color = if (e.fired) Palette.Coral else Palette.Text)
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)).background(Palette.Glass)) {
            Box(Modifier.fillMaxWidth(bar).fillMaxHeight().clip(RoundedCornerShape(50)).background(if (e.fired) Palette.Coral else Palette.Mint))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            e.topReasons().joinToString("  ·  ") { (k, v) -> "$k ${if (v >= 0) "+" else ""}${"%.1f".format(Locale.US, v)}" },
            style = MaterialTheme.typography.bodyMedium, color = Palette.Muted,
        )
        if (open) {
            Spacer(Modifier.height(10.dp))
            Text("FEATURES", style = MaterialTheme.typography.labelSmall, color = Palette.Lavender, modifier = Modifier.padding(top = (4 * press).dp))
            e.features.forEach { (k, v) -> KeyValue(k, fmt(v)) }
            Spacer(Modifier.height(8.dp))
            Text("SCORE TERMS  (z = ${"%.2f".format(Locale.US, e.z)})", style = MaterialTheme.typography.labelSmall, color = Palette.Lavender)
            e.contributions.forEach { (k, v) -> KeyValue(k, "%+.2f".format(Locale.US, v)) }
        }
    }
}

@Composable
private fun KeyValue(k: String, v: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(k, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
        Text(v, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun fmt(v: Any?): String = when (v) {
    null -> "—"
    is Double -> "%.2f".format(Locale.US, v)
    is Float -> "%.2f".format(Locale.US, v)
    else -> v.toString()
}

/** Shares the log as a JSON file through the system share sheet. */
fun shareEvents(context: Context, json: String) {
    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    val file = File(dir, "crash-guard-events.json").apply { writeText(json) }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("application/json")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Export events").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
