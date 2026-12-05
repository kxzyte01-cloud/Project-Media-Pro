package com.projectmediapro.app.playback


import com.projectmediapro.app.playback.dsp.AudioDspConfig
import com.projectmediapro.app.playback.effects.ChromaKeyParams
import com.projectmediapro.app.playback.effects.ColorGradeParams
import com.projectmediapro.app.playback.effects.RainGlassParams
import com.projectmediapro.app.playback.effects.StudioLook
import com.projectmediapro.core.model.SpeedRampPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test


class PlaybackModelsTest {


    private fun video(id: String) = PlaybackVideoSegment(
        clipId = id, path = "/m/$id.mp4", trimStartMs = 0L, trimEndMs = 5_000L,
        sourceDurationMs = 5_000L, isStillImage = false, stillDurationMs = 0L,
        playbackSpeed = 1f, speedRamp = SpeedRampPreset.NONE,
        audio = AudioDspConfig(), grade = ColorGradeParams(), rain = RainGlassParams(),
    )


    private fun audio(id: String, start: Long) = PlaybackAudioClip(
        clipId = id, path = "/m/$id.wav", startTimeMs = start, trimStartMs = 0L,
        trimEndMs = 2_000L, playbackSpeed = 1f, speedRamp = SpeedRampPreset.NONE,
        audio = AudioDspConfig(),
    )


    private fun pip(id: String) = PlaybackPipClip(
        clipId = id, path = "/m/$id.mp4", startTimeMs = 1_000L, durationMs = 3_000L,
        trimStartMs = 0L, trimEndMs = 3_000L, playbackSpeed = 1f,
        volume = 1f, muted = false, chroma = ChromaKeyParams(),
    )


    @Test
    fun `video param edits never change structural key`() {
        val base = video("a")
        val edited = base.copy(
            playbackSpeed = 2.5f,
            grade = ColorGradeParams(look = StudioLook.CINEMA, brightness = 0.4f),
            rain = RainGlassParams(enabled = true),
            audio = AudioDspConfig(volume = 0.2f, boost = 3f),
        )
        assertEquals(base.structuralKey(), edited.structuralKey())
    }


    @Test
    fun `trim and uri edits do change structural key`() {
        val base = video("a")
        assertNotEquals(base.structuralKey(), base.copy(trimEndMs = 4_000L).structuralKey())
        assertNotEquals(base.structuralKey(), base.copy(path = "/other.mp4").structuralKey())
    }


    @Test
    fun `audio lane key includes position and speed but not mix`() {
        val lane = PlaybackLane(AudioLaneKind.MUSIC, listOf(audio("m", 5_000L)))
        val moved = PlaybackLane(AudioLaneKind.MUSIC, listOf(audio("m", 9_000L)))
        val remixed = PlaybackLane(
            AudioLaneKind.MUSIC,
            listOf(lane.clips[0].copy(audio = AudioDspConfig(volume = 0.1f))),
        )
        assertNotEquals(lane.structuralKey(20_000L), moved.structuralKey(20_000L))
        assertEquals(lane.structuralKey(20_000L), remixed.structuralKey(20_000L))
        val sped = PlaybackLane(
            AudioLaneKind.MUSIC,
            listOf(lane.clips[0].copy(playbackSpeed = 2f)),
        )
        assertNotEquals(lane.structuralKey(20_000L), sped.structuralKey(20_000L))
    }


    @Test
    fun `pip chroma edits never change structural key`() {
        val base = pip("p")
        val keyed = base.copy(chroma = ChromaKeyParams(enabled = true, similarity = 0.7f))
        assertEquals(base.structuralKey(), keyed.structuralKey())
        assertNotEquals(base.structuralKey(), base.copy(trimEndMs = 2_000L).structuralKey())
    }


    @Test
    fun `pip visibility window is start-inclusive end-exclusive`() {
        val p = pip("p")
        assertTrue(!p.isVisibleAt(999L))
        assertTrue(p.isVisibleAt(1_000L))
        assertTrue(p.isVisibleAt(3_999L))
        assertTrue(!p.isVisibleAt(4_000L))
    }


    @Test
    fun `sanitizers clamp and reject non-finite values`() {
        assertEquals(1f, PlaybackSanitize.volume(Float.NaN))
        assertEquals(0f, PlaybackSanitize.volume(-3f))
        assertEquals(1f, PlaybackSanitize.volume(9f))
        assertEquals(8f, PlaybackSanitize.speed(99f))
        assertEquals(0.1f, PlaybackSanitize.speed(0f))
        assertEquals(1f, PlaybackSanitize.speed(Float.POSITIVE_INFINITY))
        assertEquals(4f, PlaybackSanitize.boost(10f))
        assertEquals(270, PlaybackSanitize.rotationDegrees(-90))
        assertEquals(30f, PlaybackSanitize.frameRate(Float.NaN))
        assertEquals(Long.MAX_VALUE, PlaybackSanitize.saturatingAdd(Long.MAX_VALUE, 5L))
    }


    @Test
    fun `timeline playable-content detection covers audio-only projects`() {
        val audioOnly = PlaybackTimeline(
            audioLanes = listOf(PlaybackLane(AudioLaneKind.MUSIC, listOf(audio("m", 0L)))),
            totalDurationMs = 2_000L,
        )
        assertTrue(audioOnly.hasAnyPlayableContent)
        assertTrue(!PlaybackTimeline().hasAnyPlayableContent)
    }
}
