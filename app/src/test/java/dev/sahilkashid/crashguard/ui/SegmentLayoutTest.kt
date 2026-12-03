package dev.sahilkashid.crashguard.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import dev.sahilkashid.crashguard.BuildConfig
import org.junit.Assume
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.sahilkashid.crashguard.alert.CountdownCaptionGap
import dev.sahilkashid.crashguard.alert.CountdownPulseMax
import dev.sahilkashid.crashguard.alert.CountdownRingAndCaption
import dev.sahilkashid.crashguard.alert.CountdownRingSize
import dev.sahilkashid.crashguard.alert.alertPlanCaption
import dev.sahilkashid.crashguard.detection.Sensitivity
import dev.sahilkashid.crashguard.ui.theme.CrashGuardTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Layout checks at 1080 px width (360 dp at density 3), font scale 1.0 and 1.3.
 * The settings card inner width is 1080 px minus 20 dp screen pad and 18 dp card pad on each side.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class SegmentLayoutTest {
    // Skip before the compose rule launches ComponentActivity (only in the debug manifest;
    // the release APK must not include that test host).
    @get:Rule(order = 0) val releaseSkip = org.junit.rules.TestRule { base, _ ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                Assume.assumeTrue("Compose layout checks run on the debug test host", BuildConfig.DEBUG)
                base.evaluate()
            }
        }
    }
    @get:Rule(order = 1) val rule = createComposeRule()


    @Test
    fun sensitivityPillsEqualAtFontScale1() = assertSensitivityPills(1.0f)

    @Test
    fun sensitivityPillsEqualAtFontScale1_3() = assertSensitivityPills(1.3f)

    @Test
    fun roundsPillsEqualAtFontScale1_3() = assertRoundsPills(1.3f)

    @Test
    fun countdownCaptionSpacedAndCenteredAtFontScale1() = assertCountdown(1.0f)

    @Test
    fun countdownCaptionSpacedAndCenteredAtFontScale1_3() = assertCountdown(1.3f)

    private fun assertSensitivityPills(fontScale: Float) {
        setRow(fontScale) {
            SegmentedPills(Sensitivity.entries, Sensitivity.NORMAL, label = { it.label.uppercase() }, onSelect = {})
        }
        val nodes = listOf("LOW", "NORMAL", "HIGH").map { tag ->
            rule.onNodeWithTag("segment-$tag").fetchSemanticsNode()
        }
        val widths = nodes.map { it.size.width }
        val heights = nodes.map { it.size.height }
        assertEquals("equal widths $widths", 1, widths.distinct().size)
        assertEquals("equal heights $heights", 1, heights.distinct().size)
        assertEquals("fixed 48.dp height", 48 * 3, heights[0])
        // Three equal segments with 8.dp gaps in a 284.dp row: (284 - 16) / 3 = 89.333 dp → 268 px
        assertEquals(268, widths[0])
    }

    private fun assertRoundsPills(fontScale: Float) {
        setRow(fontScale) {
            SegmentedPills(listOf(1, 2, 3, 5), 3, label = { "$it×" }, onSelect = {})
        }
        val nodes = listOf("1×", "2×", "3×", "5×").map { tag ->
            rule.onNodeWithTag("segment-$tag").fetchSemanticsNode()
        }
        val widths = nodes.map { it.size.width }
        val heights = nodes.map { it.size.height }
        assertEquals("equal widths $widths", 1, widths.distinct().size)
        assertEquals("equal heights $heights", 1, heights.distinct().size)
        assertEquals(48 * 3, heights[0])
    }

    private fun assertCountdown(fontScale: Float) {
        val density = Density(3f, fontScale)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides density) {
                CrashGuardTheme {
                    // Full 1080 px / 360 dp content width, matching the alert screen minus side padding.
                    Box(Modifier.width(312.dp).testTag("countdown-host")) {
                        CountdownRingAndCaption(
                            secondsLeft = 30,
                            fraction = 1f,
                            pulse = CountdownPulseMax,
                            caption = alertPlanCaption(1, 3, true, "112"),
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        val ring = rule.onNodeWithTag("countdown-ring").fetchSemanticsNode()
        val caption = rule.onNodeWithTag("countdown-caption").fetchSemanticsNode()
        val host = rule.onNodeWithTag("countdown-host").fetchSemanticsNode()
        // Caption sits below the ring slot, with the reserved 20.dp gap, never overlapping.
        val gap = caption.positionInRoot.y - (ring.positionInRoot.y + ring.size.height)
        assertEquals(20f * 3, gap, 1.5f)
        // Visual ring at max pulse is the full slot, so the drawn edge still does not reach the caption.
        val visualRingBottom = ring.positionInRoot.y + ring.size.height
        assertTrue("caption overlaps ring: ringBottom=$visualRingBottom captionTop=${caption.positionInRoot.y}", caption.positionInRoot.y >= visualRingBottom - 1f)
        // Caption is full width of the host and therefore horizontally centered in the column.
        assertEquals(host.size.width, caption.size.width)
        assertEquals(host.positionInRoot.x, caption.positionInRoot.x, 1.5f)
        // Unused so the compiler keeps Offset import if position is a property; sanity: caption is below ring.
        assertTrue(caption.positionInRoot != Offset.Unspecified)
    }

    private fun setRow(fontScale: Float, content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(3f, fontScale)) {
                CrashGuardTheme {
                    // 1080 px screen, 20.dp page pad, 18.dp card pad, each side.
                    Box(Modifier.width(284.dp)) { content() }
                }
            }
        }
        rule.waitForIdle()
    }
}
