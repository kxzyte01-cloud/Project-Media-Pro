package com.projectmediapro.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.projectmediapro.core.designsystem.theme.DarkBackground
import com.projectmediapro.core.designsystem.theme.DarkOnBackground
import com.projectmediapro.core.designsystem.theme.DarkOnSurface
import com.projectmediapro.core.designsystem.theme.DarkSurface
import com.projectmediapro.core.designsystem.theme.LightBackground
import com.projectmediapro.core.designsystem.theme.LightOnBackground
import com.projectmediapro.core.designsystem.theme.LightOnSecondary
import com.projectmediapro.core.designsystem.theme.LightSecondary
import com.projectmediapro.core.designsystem.theme.MediaProLaneColors
import com.projectmediapro.core.designsystem.theme.MediaProSpacing
import com.projectmediapro.core.designsystem.theme.MediaProTimecodeStyle
import com.projectmediapro.core.designsystem.theme.MediaProTypography
import com.projectmediapro.core.designsystem.theme.StudioLane
import com.projectmediapro.core.designsystem.theme.TABULAR_NUMERALS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesignTokensTest {
    private fun contrastRatio(a: Color, b: Color): Double {
        val la = a.luminance() + 0.05
        val lb = b.luminance() + 0.05
        return if (la > lb) la / lb else lb / la
    }

    @Test
    fun touchTarget_isAtLeast48dp() {
        assertTrue(MediaProSpacing.MinTouchTarget.value >= 48f)
        assertTrue(MediaProSpacing.TrimHandleWidth.value > 0f)
        assertTrue(MediaProSpacing.BottomDockHeight >= MediaProSpacing.MinTouchTarget)
    }

    @Test
    fun darkStudio_isTrueOledBlackWithReadableText() {
        assertTrue("OLED background must be near-black", DarkBackground.luminance() < 0.01f)
        assertTrue(contrastRatio(DarkOnBackground, DarkBackground) >= 4.5)
        assertTrue(contrastRatio(DarkOnSurface, DarkSurface) >= 4.5)
        assertTrue(contrastRatio(LightOnBackground, LightBackground) >= 4.5)
        assertTrue(contrastRatio(LightOnSecondary, LightSecondary) >= 4.5)
    }

    @Test
    fun typography_enablesTabularNumeralsEverywhere() {
        val styles = listOf(
            MediaProTypography.headlineMedium, MediaProTypography.headlineSmall,
            MediaProTypography.titleLarge, MediaProTypography.titleMedium, MediaProTypography.titleSmall,
            MediaProTypography.bodyLarge, MediaProTypography.bodyMedium, MediaProTypography.bodySmall,
            MediaProTypography.labelLarge, MediaProTypography.labelMedium, MediaProTypography.labelSmall,
            MediaProTimecodeStyle,
        )
        styles.forEach { assertEquals(TABULAR_NUMERALS, it.fontFeatureSettings) }
    }

    @Test
    fun timelineLanes_areVisuallyDistinctInBothThemes() {
        for (dark in listOf(true, false)) {
            val colors = StudioLane.entries.map { MediaProLaneColors.forLane(it, dark) }
            assertEquals("lane colors must be unique", colors.size, colors.distinct().size)
            assertTrue(MediaProLaneColors.beatMarker(dark) !in colors)
        }
    }
}
