package dev.sahilkashid.crashguard.alert

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sahilkashid.crashguard.ui.AuroraBackground
import dev.sahilkashid.crashguard.ui.Pill
import dev.sahilkashid.crashguard.ui.theme.CrashGuardTheme
import dev.sahilkashid.crashguard.ui.theme.Palette
import kotlinx.coroutines.delay

/** Full-screen countdown shown over the lock screen. */
class AlertActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            CrashGuardTheme {
                val state by AlertController.state.collectAsState()
                LaunchedEffect(state) { if (state is AlertState.Idle) finish() }
                BackHandler { /* stay up until I'm OK or done */ }
                AnimatedContent(
                    targetState = state,
                    contentKey = { it::class },
                    transitionSpec = { (fadeIn(tween(400)) + scaleIn(tween(500), initialScale = 0.85f)) togetherWith fadeOut(tween(250)) },
                    label = "alert",
                ) { st ->
                    when (st) {
                        is AlertState.Counting -> Countdown(st, onOk = { AlertController.cancel(this@AlertActivity) }, onSkip = AlertController::skipCountdown)
                        is AlertState.Sending -> Sending(st.dryRun)
                        is AlertState.Done -> {
                            val chain by CallChainRunner.progress.collectAsState()
                            Result(st.report, chain, onStop = AlertController::stopCalls) { AlertController.dismissResult() }
                        }
                        is AlertState.Armed -> Sending(true, "Test fires shortly")
                        AlertState.Idle -> Box(Modifier.fillMaxSize().background(Palette.Wine))
                    }
                }
            }
        }
    }

    companion object {
        fun intent(context: Context) = Intent(context, AlertActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
    }
}

@Composable
private fun Countdown(st: AlertState.Counting, onOk: () -> Unit, onSkip: () -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(st.endsAtEpochMs) { while (true) { now = System.currentTimeMillis(); delay(50) } }
    val leftMs = (st.endsAtEpochMs - now).coerceAtLeast(0)
    val fraction = leftMs / (st.totalSeconds * 1000f)
    val t = rememberInfiniteTransition(label = "siren")
    val pulse by t.animateFloat(0.92f, 1.06f, infiniteRepeatable(tween(480), RepeatMode.Reverse), label = "pulse")
    val flash by t.animateFloat(0.25f, 0.7f, infiniteRepeatable(tween(480), RepeatMode.Reverse), label = "flash")

    AuroraBackground(colors = listOf(Palette.Crimson, Palette.Plum, Palette.Crimson), base = Palette.Wine, speedMs = 5_000) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Brush.radialGradient(listOf(Palette.Siren.copy(alpha = flash * 0.45f), Color.Transparent)), radius = size.maxDimension * 0.6f)
        }
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(if (st.dryRun) "TEST · DRY RUN" else "CRASH DETECTED", style = MaterialTheme.typography.labelSmall, color = Palette.Coral)
            Text(st.reason, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
            Spacer(Modifier.weight(1f))
            CountdownRingAndCaption(
                secondsLeft = ((leftMs + 999) / 1000).toInt(),
                fraction = fraction,
                pulse = pulse,
                caption = alertPlanCaption(
                    st.settings.contacts.size,
                    st.settings.callRounds,
                    st.settings.finalCall,
                    st.settings.callNumber,
                ),
            )
            Spacer(Modifier.weight(1f))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .scale(1f + (pulse - 1f) * 0.4f)
                    .clip(RoundedCornerShape(44.dp))
                    .background(Brush.linearGradient(listOf(Palette.Mint, Palette.Sky)))
                    .clickable(onClick = onOk),
                contentAlignment = Alignment.Center,
            ) {
                Text("I'M OK", fontSize = 52.sp, fontWeight = FontWeight.Black, color = Palette.Night)
            }
            if (st.dryRun) {
                Spacer(Modifier.height(12.dp))
                Pill("SKIP TO PREVIEW ›", Modifier.fillMaxWidth(), onClick = onSkip)
            }
        }
    }
}

@Composable
private fun Sending(dryRun: Boolean, label: String = if (dryRun) "Building preview" else "Alerting contacts") {
    AuroraBackground(colors = listOf(Palette.Crimson, Palette.Plum), base = Palette.Wine, speedMs = 4_000) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.headlineLarge, color = Palette.Text)
        }
    }
}

@Composable
private fun Result(report: DispatchReport, chain: ChainProgress?, onStop: () -> Unit, onClose: () -> Unit) {
    val running = chain != null && chain.end == null
    AuroraBackground(
        colors = if (report.dryRun) listOf(Palette.Indigo, Palette.Abyss, Palette.Plum) else listOf(Palette.Crimson, Palette.Plum),
        base = if (report.dryRun) Palette.Night else Palette.Wine,
    ) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(if (report.dryRun) "DRY RUN · NOTHING SENT" else "ALERT SENT", style = MaterialTheme.typography.labelSmall, color = Palette.Lavender)
            val (title, sub) = when {
                report.dryRun -> "Would send" to null
                chain == null -> "Starting calls" to null
                else -> ChainNotice.text(chain)
            }
            Text(title, style = MaterialTheme.typography.headlineLarge)
            sub?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = Palette.Muted) }
            if (running) {
                Pill("STOP CALLS", Modifier.fillMaxWidth().height(72.dp), color = Palette.Coral, textColor = Palette.Wine, onClick = onStop)
            }
            Block(if (report.dryRun) "CALL CHAIN · WOULD CALL" else "CALL CHAIN") {
                if (report.plan.isEmpty()) Text("No one to call", color = Palette.Coral, style = MaterialTheme.typography.titleMedium)
                val attempts = chain?.attempts.orEmpty()
                report.plan.forEachIndexed { i, (target, round) ->
                    val a = attempts.getOrNull(i)
                    val calling = running && i == attempts.size - 1 && a?.outcome == null
                    val pulse = if (calling) rememberInfiniteTransition(label = "c").animateFloat(0.4f, 1f, infiniteRepeatable(tween(500), RepeatMode.Reverse), label = "a").value else 1f
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (round == 0) "END" else "R$round", style = MaterialTheme.typography.labelSmall, color = Palette.Lavender, modifier = Modifier.width(40.dp))
                        Text(target.name.ifBlank { target.number }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        val note = when {
                            report.dryRun -> if (target.emergency) "opens dialer" else "speaker"
                            calling -> "calling…"
                            a?.outcome != null -> a.outcome.label + (a.connectedS?.let { " ${it}s" } ?: "")
                            else -> ""
                        }
                        Text(
                            note,
                            style = MaterialTheme.typography.bodyMedium,
                            color = when {
                                calling -> Palette.Coral.copy(alpha = pulse)
                                a?.outcome == CallOutcome.CONNECTED -> Palette.Mint
                                else -> Palette.Muted
                            },
                        )
                    }
                }
            }
            Block("SMS · WRITTEN RECORD") {
                if (report.sms.isEmpty()) {
                    Text("No contacts chosen", color = Palette.Coral, style = MaterialTheme.typography.titleMedium)
                }
                report.sms.forEach {
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(it.contact.name.ifBlank { it.contact.number }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Text(it.note, color = if (it.ok) Palette.Mint else Palette.Coral, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Block("MESSAGE") { Text(report.message, style = MaterialTheme.typography.bodyMedium) }
            if (!running) Pill("CLOSE", Modifier.fillMaxWidth(), color = Palette.Mint, textColor = Palette.Night, onClick = onClose)
        }
    }
}

@Composable
private fun Block(label: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Palette.Glass).padding(18.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Palette.Lavender)
        Spacer(Modifier.height(8.dp))
        content()
    }
}

internal val CountdownRingSize = 260.dp
internal val CountdownPulseMax = 1.06f
internal val CountdownRingSlot = 276.dp // 260.dp × 1.06, so the pulse never draws over the caption
internal val CountdownCaptionGap = 20.dp

@Composable
internal fun CountdownRingAndCaption(secondsLeft: Int, fraction: Float, pulse: Float, caption: String) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    // Outer slot is sized to the maximum pulse so the visual ring never overlaps the caption.
    Box(Modifier.size(CountdownRingSlot).testTag("countdown-ring"), contentAlignment = Alignment.Center) {
        Box(Modifier.size(CountdownRingSize).scale(pulse), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 16.dp.toPx()
                drawCircle(Color.White.copy(alpha = 0.08f), style = Stroke(stroke))
                drawArc(
                    Brush.sweepGradient(listOf(Palette.Coral, Palette.Siren, Palette.Coral)),
                    startAngle = -90f, sweepAngle = 360f * fraction, useCenter = false,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
            Text("$secondsLeft", fontSize = 110.sp, fontWeight = FontWeight.Black, color = Palette.Text)
        }
    }
    Spacer(Modifier.height(CountdownCaptionGap))
    Text(
        caption,
        modifier = Modifier.fillMaxWidth().testTag("countdown-caption"),
        style = MaterialTheme.typography.titleMedium,
        color = Palette.Text,
        textAlign = TextAlign.Center,
        maxLines = 2,
        autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 16.sp, stepSize = 0.25.sp),
    )
    }
}

