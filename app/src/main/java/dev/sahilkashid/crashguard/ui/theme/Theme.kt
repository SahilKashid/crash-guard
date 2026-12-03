package dev.sahilkashid.crashguard.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object Palette {
    // Rich darks, used boldly.
    val Night = Color(0xFF05061A)
    val Indigo = Color(0xFF15124A)
    val Abyss = Color(0xFF031F33)
    val Plum = Color(0xFF2A0B4A)
    val Glass = Color(0x1FFFFFFF)
    val GlassStrong = Color(0x33FFFFFF)

    // Pastel accents only.
    val Mint = Color(0xFF9CF6D6)
    val Lavender = Color(0xFFC8B8FF)
    val Sky = Color(0xFF9ED8FF)
    val Coral = Color(0xFFFF9EAA)

    // Alert.
    val Wine = Color(0xFF2B0216)
    val Crimson = Color(0xFF7A0A30)
    val Siren = Color(0xFFFF4D6D)

    val Text = Color(0xFFF4F3FF)
    val Muted = Color(0x99F4F3FF)
}

private val scheme = darkColorScheme(
    primary = Palette.Mint,
    onPrimary = Palette.Night,
    secondary = Palette.Lavender,
    onSecondary = Palette.Night,
    tertiary = Palette.Coral,
    background = Palette.Night,
    surface = Palette.Indigo,
    onBackground = Palette.Text,
    onSurface = Palette.Text,
    surfaceVariant = Palette.Plum,
    onSurfaceVariant = Palette.Muted,
    error = Palette.Siren,
)

private val type = Typography(
    displayLarge = TextStyle(fontWeight = FontWeight.Black, fontSize = 96.sp, letterSpacing = (-2).sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.Black, fontSize = 34.sp, letterSpacing = (-0.5).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 20.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 15.sp, letterSpacing = 1.2.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 11.sp, letterSpacing = 2.sp),
)

@Composable
fun CrashGuardTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = type, content = content)
}
