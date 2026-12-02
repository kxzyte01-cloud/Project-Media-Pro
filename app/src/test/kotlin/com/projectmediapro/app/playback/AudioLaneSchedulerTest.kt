package com.projectmediapro.app.playback


import com.projectmediapro.app.playback.dsp.AudioDspConfig
import com.projectmediapro.core.model.SpeedRampPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test


class AudioLaneSchedulerTest {


    private fun clip(
        id: String,
        start: Long,
        trimEnd: Long = 2_000L,
        speed: Float = 1f,
        path: String = "/media/$id.wav",
    ) = PlaybackAudioClip(
        clipId = id,
        path = path,
        startTimeMs = start,
        trimStartMs = 0L,
        trimEndMs = trimEnd,
        playbackSpeed = speed,
        speedRamp = SpeedRampPreset.NONE,
        audio = AudioDspConfig(),
    )


    @Test
    fun `voiceover at 30s stays at 30s with leading silence`() {
        val slots = AudioLaneScheduler.build(listOf(clip("vo", start = 30_000L)), 40_000L)
        val first = slots.first()
        assertTrue(first is LaneSlot.Silence)
        assertEquals(30_000L, first.playerDurationMs)
        val second = slots[1]
        assertTrue(second is LaneSlot.ClipSlot)
        assertEquals("vo", (second as LaneSlot.ClipSlot).clip.clipId)
        val clock = LaneClock(slots)
        assertEquals(30_000L, clock.playerToTimeline(30_000L))
        assertEquals(31_000L, clock.timelineToPlayerPosition(31_000L))
    }


    @Test
    fun `gaps between clips become silence and trailing pad reaches project end`() {
        val slots = AudioLaneScheduler.build(
            listOf(clip("a", 0L), clip("b", 10_000L)),
            totalDurationMs = 20_000L,
        )
        val silences = slots.filterIsInstance<LaneSlot.Silence>()
        assertEquals(2, silences.size)
        assertEquals(8_000L, silences[0].playerDurationMs)
        assertEquals(8_000L, silences[1].playerDurationMs)
        assertEquals(20_000L, LaneClock(slots).totalTimelineMs)
    }


    @Test
    fun `same-lane overlap trims earlier clip to next start`() {
        val slots = AudioLaneScheduler.build(
            listOf(clip("a", 0L, trimEnd = 5_000L), clip("b", 3_000L)),
            totalDurationMs = 6_000L,
        )
        val clips = slots.filterIsInstance<LaneSlot.ClipSlot>()
        assertEquals(2, clips.size)
        assertEquals(3_000L, clips[0].timelineDurationMs)
        assertEquals(2_000L, clips[1].timelineDurationMs)
    }


    @Test
    fun `2x audio clip maps timeline and player domains correctly`() {
        val slots = AudioLaneScheduler.build(listOf(clip("fast", 1_000L, speed = 2f)), 5_000L)
        val clock = LaneClock(slots)
        assertEquals(1_000L + 1_000L + 3_000L, clock.totalTimelineMs)
        val slot = slots.filterIsInstance<LaneSlot.ClipSlot>().single()
        assertEquals(2_000L, slot.playerDurationMs)
        assertEquals(1_000L, slot.timelineDurationMs)
        assertEquals(1_500L, clock.playerToTimeline(1_500L + 1_000L) - 1_000L + 1_000L - 500L + 500L)
        for (t in longArrayOf(1_000L, 1_250L, 1_999L)) {
            val playerPos = clock.timelineToPlayerPosition(t)
            assertEquals(t, clock.playerToTimeline(playerPos))
        }
    }


    @Test
    fun `empty lane is pure silence padded to project duration`() {
        val slots = AudioLaneScheduler.build(emptyList(), 15_000L)
        assertEquals(1, slots.size)
        assertEquals(15_000L, slots.first().playerDurationMs)
    }


    @Test
    fun `unplayable clips are skipped`() {
        val slots = AudioLaneScheduler.build(listOf(clip("bad", 0L, path = "")), 5_000L)
        assertTrue(slots.all { it is LaneSlot.Silence })
    }


    @Test
    fun `drift resync respects threshold cooldown and buffering`() {
        assertTrue(AudioLaneScheduler.shouldResync(60L, 2_000L, isBuffering = false))
        assertFalse(AudioLaneScheduler.shouldResync(30L, 2_000L, isBuffering = false))
        assertFalse(AudioLaneScheduler.shouldResync(60L, 500L, isBuffering = false))
        assertFalse(AudioLaneScheduler.shouldResync(60L, 2_000L, isBuffering = true))
        assertTrue(AudioLaneScheduler.shouldResync(-60L, 2_000L, isBuffering = false))
    }
}
