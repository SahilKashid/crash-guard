package dev.sahilkashid.crashguard.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sahilkashid.crashguard.ui.theme.Palette
import kotlin.math.cos
import kotlin.math.sin

/** Shared height for equal-size segmented pills, so the selected one never grows. */
val SegmentHeight = 48.dp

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
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(color)
            .clickable(onClick = onClick)
            .then(if (compact) Modifier.height(SegmentHeight) else Modifier)
            .padding(horizontal = if (compact) 8.dp else 20.dp, vertical = if (compact) 0.dp else 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(
                letterSpacing = if (compact) 0.3.sp else MaterialTheme.typography.labelLarge.letterSpacing,
            ),
            color = textColor,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center,
            overflow = TextOverflow.Clip,
            autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 15.sp, stepSize = 0.25.sp),
        )
    }
}

/** Equal-width, equal-height pill row. Selection animates colour and a slight scale, never size. */
@Composable
fun <T> SegmentedPills(
    options: List<T>,
    selected: T,
    modifier: Modifier = Modifier,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
    Row(
        modifier.fillMaxWidth().testTag("segment-row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { option ->
            val on = option == selected
            val bg by animateColorAsState(if (on) Palette.Mint else Palette.Glass, tween(350), label = "seg-bg")
            val fg by animateColorAsState(if (on) Palette.Night else Palette.Text, tween(350), label = "seg-fg")
            val pop by animateFloatAsState(if (on) 1.03f else 1f, tween(250), label = "seg-pop")
            val name = label(option)
            Pill(
                text = name,
                modifier = Modifier
                    .weight(1f)
                    .height(SegmentHeight)
                    .graphicsLayer {
                        scaleX = pop
                        scaleY = pop
                    }
                    .testTag("segment-$name")
                    .semantics {
                        role = Role.Button
                        this.selected = on
                    },
                color = bg,
                textColor = fg,
                compact = true,
                onClick = { onSelect(option) },
            )
        }
    }
}
