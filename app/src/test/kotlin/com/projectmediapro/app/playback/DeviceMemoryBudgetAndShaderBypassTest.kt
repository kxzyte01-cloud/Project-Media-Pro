package com.projectmediapro.app.playback

import com.projectmediapro.app.editor.EditorPlaybackMapper
import com.projectmediapro.app.playback.dsp.AudioDspConfig
import com.projectmediapro.app.playback.effects.ColorGradeParams
import com.projectmediapro.app.playback.effects.RainGlassParams
import com.projectmediapro.core.model.ClipTransition
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.SpeedRampPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceMemoryBudgetAndShaderBypassTest {

    @Test
    fun memoryBudget_constrainsFourGbAndLowRamDevices() {
        val fourGb = DeviceMemoryBudget.from(isLowRamDevice = false, totalRamBytes = 3_800_000_000L)
        assertTrue(fourGb.isConstrainedRam)
        assertEquals(DeviceMemoryBudget.CONSTRAINED_MAX_PIP_PLAYERS, fourGb.maxPipPlayers)
        assertEquals(DeviceMemoryBudget.CONSTRAINED_VIDEO_BUFFER_MAX_MS, fourGb.videoBufferMaxMs)

        val lowRamFlag = DeviceMemoryBudget.from(isLowRamDevice = true, totalRamBytes = 6_000_000_000L)
        assertTrue(lowRamFlag.isConstrainedRam)
        assertEquals(1, lowRamFlag.maxPipPlayers)

        val eightGb = DeviceMemoryBudget.from(isLowRamDevice = false, totalRamBytes = 8_000_000_000L)
        assertFalse(eightGb.isConstrainedRam)
        assertEquals(DeviceMemoryBudget.STANDARD_MAX_PIP_PLAYERS, eightGb.maxPipPlayers)
        assertEquals(DeviceMemoryBudget.STANDARD_VIDEO_BUFFER_MAX_MS, eightGb.videoBufferMaxMs)

        val exactThreshold = DeviceMemoryBudget.from(
            isLowRamDevice = false,
            totalRamBytes = DeviceMemoryBudget.CONSTRAINED_RAM_THRESHOLD_BYTES,
        )
        assertTrue(exactThreshold.isConstrainedRam)

        val aboveThreshold = DeviceMemoryBudget.from(
            isLowRamDevice = false,
            totalRamBytes = DeviceMemoryBudget.CONSTRAINED_RAM_THRESHOLD_BYTES + 1L,
        )
        assertFalse(aboveThreshold.isConstrainedRam)

        val unknownRam = DeviceMemoryBudget.from(isLowRamDevice = false, totalRamBytes = 0L)
        assertFalse(unknownRam.isConstrainedRam)
        val negativeRam = DeviceMemoryBudget.from(isLowRamDevice = false, totalRamBytes = -1L)
        assertFalse(negativeRam.isConstrainedRam)

        val twelveGb = DeviceMemoryBudget.from(isLowRamDevice = false, totalRamBytes = 12_000_000_000L)
        assertFalse(twelveGb.isConstrainedRam)
        assertEquals(DeviceRamTier.LOW, fourGb.ramTier)
        assertEquals(DeviceRamTier.MID, eightGb.ramTier)
        assertEquals(DeviceRamTier.HIGH, twelveGb.ramTier)
        assertEquals(DeviceMemoryBudget.HIGH_MAX_PIP_PLAYERS, twelveGb.maxPipPlayers)
        assertEquals(DeviceMemoryBudget.HIGH_AI_THREADS, twelveGb.aiIntraOpThreads)
        assertEquals(DeviceMemoryBudget.HIGH_MAX_WORKING_DIMENSION, twelveGb.maxWorkingDimension)

        // Verify Media3 DefaultLoadControl buffer invariants for all three tiers.
        for (budget in listOf(fourGb, eightGb, twelveGb)) {
            assertTrue(budget.videoBufferMinMs >= 500)
            assertTrue(budget.videoBufferMinMs >= 1_000)
            assertTrue(budget.videoBufferMaxMs >= budget.videoBufferMinMs)
        }
    }

    @Test
    fun morphCutOnlyClip_skipsGradeTransitionPassWhileKeepingMorphCutActive() {
        val morphOnly = ClipVisualEffects(
            transitionIn = ClipTransition.MORPH_CUT,
            fadeInMs = 200L,
            transitionOut = ClipTransition.MORPH_CUT,
            fadeOutMs = 180L,
        )
        assertTrue(morphOnly.hasFades)
        assertTrue(morphOnly.hasMorphCut)
        assertFalse(morphOnly.isIdentity)
        assertFalse(morphOnly.hasGradeTransitions)

        val segment = PlaybackVideoSegment(
            clipId = "c1",
            path = "/tmp/a.mp4",
            trimStartMs = 0L,
            trimEndMs = 3_000L,
            sourceDurationMs = 3_000L,
            isStillImage = false,
            stillDurationMs = 0L,
            playbackSpeed = 1f,
            speedRamp = SpeedRampPreset.NONE,
            audio = AudioDspConfig(),
            grade = ColorGradeParams(),
            rain = RainGlassParams(enabled = false),
            visualEffects = morphOnly,
        )
        assertTrue(segment.hasMorphCut)
        assertFalse(segment.hasTransitions)
        assertTrue(EditorPlaybackMapper.toColorGradeParamsAt(morphOnly, 100L, 3_000L).isIdentity)
    }

    @Test
    fun mixedMorphCutAndLumaBurn_keepsGradeTransitionPassEnabled() {
        val mixed = ClipVisualEffects(
            transitionIn = ClipTransition.MORPH_CUT,
            fadeInMs = 200L,
            transitionOut = ClipTransition.LUMA_BURN,
            fadeOutMs = 400L,
        )
        assertTrue(mixed.hasMorphCut)
        assertTrue(mixed.hasGradeTransitions)
        assertFalse(EditorPlaybackMapper.toColorGradeParamsAt(mixed, 2_800L, 3_000L).isIdentity)
    }
}
