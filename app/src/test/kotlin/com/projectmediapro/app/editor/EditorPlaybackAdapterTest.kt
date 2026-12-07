package com.projectmediapro.app.editor

import com.projectmediapro.app.playback.AudioLaneKind
import com.projectmediapro.app.playback.dsp.DspSweepMode
import com.projectmediapro.app.playback.effects.BeatFxSnapshot
import com.projectmediapro.app.playback.effects.RainGlassParams
import com.projectmediapro.app.playback.effects.StudioLook
import com.projectmediapro.core.model.AudioEnhanceConfig
import com.projectmediapro.core.model.AudioLane
import com.projectmediapro.core.model.BeatEffectKind
import com.projectmediapro.core.model.BeatMarker
import com.projectmediapro.core.model.ChromaKeyConfig
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.MotionBlurConfig
import com.projectmediapro.core.model.MuffledSweepConfig
import com.projectmediapro.core.model.MuffledSweepMode
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.RainGlassConfig
import com.projectmediapro.core.model.RainGlassPreset
import com.projectmediapro.core.model.Track
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.VideoFilterPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorPlaybackAdapterTest {

    @Test
    fun buildPlaybackTimeline_preservesRainGlassChromaKeyAudioSweepAndPositionedVoiceover() {
        val videoClip = Clip(
            id = "v1",
            mediaUri = "media/v1.mp4",
            startTimeMs = 0L,
            durationMs = 8_000L,
            trimStartMs = 0L,
            trimEndMs = 8_000L,
            sourceDurationMs = 8_000L,
            volume = 0.9f,
            audioBoost = 3.5f,
            audioEnhance = AudioEnhanceConfig(
                muffledSweep = MuffledSweepConfig(
                    mode = MuffledSweepMode.CUSTOM,
                    startMs = 1_500L,
                    endMs = 4_500L,
                    cutoffHz = 720f,
                ),
            ),
            visualEffects = ClipVisualEffects(
                filter = VideoFilterPreset.CINEMA,
                brightness = 0.2f,
                contrast = 0.25f,
                saturation = 25f,
                warmth = 0.1f,
                rainGlass = RainGlassConfig(enabled = true, density = 0.7f, dropSize = 1.1f),
                motionBlur = MotionBlurConfig(intensity = 0.55f),
            ),
        )
        val voiceoverClip = Clip(
            id = "vo1",
            mediaUri = "media/vo1.wav",
            startTimeMs = 4_500L,
            durationMs = 2_500L,
            trimStartMs = 0L,
            trimEndMs = 2_500L,
            sourceDurationMs = 2_500L,
        )
        val pipOverlay = Clip(
            id = "ov1",
            mediaUri = "media/ov1.mp4",
            startTimeMs = 1_000L,
            durationMs = 3_000L,
            trimStartMs = 0L,
            trimEndMs = 3_000L,
            sourceDurationMs = 3_000L,
            isVideo = true,
            chromaKey = ChromaKeyConfig(
                enabled = true,
                keyColorHex = "#00FF00",
                similarity = 0.32f,
                smoothness = 0.14f,
                spillSuppression = 0.5f,
            ),
        )
        val project = Project(
            id = "p1",
            title = "Studio Cut",
            durationMs = 8_000L,
            tracks = listOf(
                Track(id = "t-video", type = TrackType.VIDEO, clips = listOf(videoClip)),
                Track(
                    id = "t-audio",
                    type = TrackType.AUDIO,
                    audioLane = AudioLane.VOICEOVER,
                    clips = listOf(voiceoverClip),
                ),
                Track(id = "t-overlay", type = TrackType.OVERLAY, clips = listOf(pipOverlay)),
            ),
        )

        val timeline = EditorPlaybackMapper.buildPlaybackTimeline(
            project = project,
            clipFilePaths = mapOf("v1" to "/tmp/v1.mp4", "vo1" to "/tmp/vo1.wav"),
            overlayFilePaths = mapOf("ov1" to "/tmp/ov1.mp4"),
            captionDocument = null,
        )

        assertEquals(1, timeline.videoSegments.size)
        val mappedVideo = timeline.videoSegments.first()
        assertEquals(StudioLook.CINEMA, mappedVideo.grade.look)
        assertEquals(0.4f, mappedVideo.grade.brightness, 0.001f)
        assertTrue(mappedVideo.rain.enabled)
        assertEquals(0.7f, mappedVideo.rain.density, 0.001f)
        assertEquals(3.5f, mappedVideo.audio.boost, 0.001f)
        val sweep = requireNotNull(mappedVideo.audio.sweep)
        assertEquals(DspSweepMode.CUSTOM, sweep.mode)
        assertEquals(720f, sweep.cutoffHz, 0.1f)
        assertEquals(1_500L, sweep.customStartMs)
        assertEquals(4_500L, sweep.customEndMs)

        // Positioned voiceover must keep its exact 4,500ms offset (never re-packed to 0ms).
        assertEquals(1, timeline.audioLanes.size)
        val voiceoverLane = timeline.audioLanes.first()
        assertEquals(AudioLaneKind.VOICEOVER, voiceoverLane.kind)
        assertEquals(4_500L, voiceoverLane.clips.first().startTimeMs)

        // Video PiP overlay preserves chroma key settings.
        assertEquals(1, timeline.pips.size)
        val mappedPip = timeline.pips.first()
        assertTrue(mappedPip.chroma.enabled)
        assertEquals(0.32f, mappedPip.chroma.similarity, 0.001f)
    }

    @Test
    fun toRainGlassParams_returnsDisabledWhenNullOrOff() {
        assertEquals(RainGlassParams(enabled = false), EditorPlaybackMapper.toRainGlassParams(null))
        assertEquals(
            RainGlassParams(enabled = false),
            EditorPlaybackMapper.toRainGlassParams(RainGlassConfig(enabled = false, density = 0.8f)),
        )
        val storm = EditorPlaybackMapper.toRainGlassParams(
            RainGlassConfig.forPreset(RainGlassPreset.HEAVY_STORM),
        )
        assertTrue(storm.enabled)
        assertEquals(RainGlassPreset.HEAVY_STORM, storm.preset)
        assertTrue(storm.windSlant() > 0.2f)
    }

    @Test
    fun evaluateBeatFx_returnsPulseOnlyWhenSoundReactiveEnabled() {
        val marker = BeatMarker(
            id = "b1",
            timeMs = 2_000L,
            strength = 1.0f,
            effect = BeatEffectKind.NONE,
        )
        val disabledProject = Project(
            id = "p-off",
            title = "Off",
            beatMarkers = listOf(marker),
            soundReactiveEnabled = false,
        )
        val enabledProject = disabledProject.copy(id = "p-on", soundReactiveEnabled = true)

        assertEquals(BeatFxSnapshot(), EditorPlaybackMapper.evaluateBeatFx(disabledProject, 2_010L))

        val pulse = EditorPlaybackMapper.evaluateBeatFx(enabledProject, 2_010L)
        assertTrue(pulse.reactiveGlow > 0f)
        assertFalse(pulse == BeatFxSnapshot())
    }
}
