package dev.sahilkashid.crashguard.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.sahilkashid.crashguard.ui.theme.Palette
import kotlin.math.cos
import kotlin.math.sin

/** Slowly drifting aurora of rich darks behind every screen. */
@Composable
fun AuroraBackground(
    colors: List<Color> = listOf(Palette.Indigo, Palette.Abyss, Palette.Plum),
    base: Color = Palette.Night,
    speedMs: Int = 14_000,
    content: @Composable BoxScope.() -> Unit,
) {
    val t = rememberInfiniteTransition(label = "aurora")
    val phase by t.animateFloat(0f, (2 * Math.PI).toFloat(), infiniteRepeatable(tween(speedMs, easing = LinearEasing)), label = "phase")
    Box(Modifier.fillMaxSize().background(base)) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            colors.forEachIndexed { i, c ->
                val a = phase + i * 2.1f
                val center = Offset(w * (0.5f + 0.35f * cos(a)), h * (0.45f + 0.3f * sin(a * 0.8f)))
                drawCircle(
                    Brush.radialGradient(listOf(c, Color.Transparent), center, radius = w * 0.9f),
                    radius = w * 0.9f,
                    center = center,
                )
            }
        }
        content()
    }
}

@Composable
fun Pill(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Palette.Glass,
    textColor: Color = Palette.Text,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(color)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = textColor)
    }
}
