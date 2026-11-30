package com.projectmediapro.app.editor

import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ProjectTimeline
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression coverage for the linear timeline axis. The core invariant is that a block's dp
 * position equals the ruler's dp position for the same timestamp, at every zoom, for any clip
 * length — including clips far shorter than [TimelineScale.MIN_BLOCK_WIDTH_DP].
 */
class TimelineGeometryTest {

    private fun clip(id: String, durationMs: Long, startTimeMs: Long = 0L): Clip = Clip(
        id = id,
        mediaUri = "media/$id.mp4",
        startTimeMs = startTimeMs,
        durationMs = durationMs,
        trimStartMs = 0L,
        trimEndMs = durationMs,
        sourceDurationMs = durationMs,
        playbackSpeed = Clip.DEFAULT_PLAYBACK_SPEED,
    )

    @Test
    fun `dp and ms round trip at every supported zoom`() {
        val zooms = floatArrayOf(
            TimelineScale.MIN_DP_PER_SECOND,
            TimelineScale.DEFAULT_DP_PER_SECOND,
            TimelineScale.MAX_DP_PER_SECOND,
        )
        val timestamps = longArrayOf(0L, 250L, 1_000L, 7_500L, 60_000L, 600_000L)
        for (zoom in zooms) {
            val geometry = TimelineGeometry.build(
                dpPerSecond = zoom,
                videoClips = listOf(clip("v0", 900_000L)),
            )
            for (ms in timestamps) {
                val roundTrip = geometry.dpToMs(geometry.msToDp(ms))
                assertTrue(
                    "zoom=$zoom ms=$ms roundTrip=$roundTrip",
                    abs(roundTrip - ms) <= 1L,
                )
            }
        }
    }

    @Test
    fun `ten one second clips produce no phantom width`() {
        val clips = (0 until 10).map { clip("v$it", 1_000L) }
        val geometry = TimelineGeometry.build(
            dpPerSecond = TimelineScale.DEFAULT_DP_PER_SECOND,
            videoClips = clips,
        )
        assertEquals(10_000L, geometry.totalDurationMs)
        val last = geometry.videoSpans.last()
        assertEquals(9_000L, last.startMs)
        // 10 s at 32 dp/s is exactly 320 dp. The old clamped lane needed 500 dp.
        assertEquals(320f, last.endDp, 0.01f)
        assertEquals(geometry.msToDp(10_000L), last.endDp, 0.01f)
        assertEquals(
            geometry.timelineWidthDp + TimelineGeometry.TRAILING_PAD_DP,
            geometry.contentWidthDp,
            0.01f,
        )
    }

    @Test
    fun `sequential spans are contiguous and align with the ruler`() {
        val clips = listOf(
            clip("v0", 400L),
            clip("v1", 1_200L),
            clip("v2", 60L),
            clip("v3", 8_000L),
        )
        val geometry = TimelineGeometry.build(
            dpPerSecond = TimelineScale.MIN_DP_PER_SECOND,
            videoClips = clips,
        )
        var cursorMs = 0L
        for (span in geometry.videoSpans) {
            assertEquals(cursorMs, span.startMs)
            assertEquals(geometry.msToDp(span.startMs), span.startDp, 0.01f)
            assertEquals(geometry.msToDp(span.durationMs), span.widthDp, 0.01f)
            cursorMs = span.endMs
        }
        assertEquals(9_660L, cursorMs)
    }

    @Test
    fun `short clips keep their true width instead of the minimum block width`() {
        val geometry = TimelineGeometry.build(
            dpPerSecond = TimelineScale.MIN_DP_PER_SECOND,
            videoClips = listOf(clip("v0", 100L), clip("v1", 100L)),
        )
        val first = geometry.videoSpans.first()
        assertEquals(1.2f, first.widthDp, 0.01f)
        assertTrue(first.widthDp < TimelineScale.MIN_BLOCK_WIDTH_DP)
        // Second block starts exactly where the ruler says 100 ms is.
        assertEquals(geometry.msToDp(100L), geometry.videoSpans[1].startDp, 0.01f)
    }

    @Test
    fun `span lookup agrees with TimelineClock player to timeline mapping`() {
        val clips = listOf(clip("v0", 700L), clip("v1", 2_500L), clip("v2", 1_100L))
        val geometry = TimelineGeometry.build(
            dpPerSecond = TimelineScale.DEFAULT_DP_PER_SECOND,
            videoClips = clips,
        )
        val durations = geometry.videoSpans.map { it.durationMs }
        for (span in geometry.videoSpans) {
            val offsetMs = span.durationMs / 2L
            val timelineMs = TimelineClock.playerToTimelineMs(
                clipDurationsMs = durations,
                mediaItemIndex = span.index,
                positionInItemMs = offsetMs,
            )
            assertEquals(span.startMs + offsetMs, timelineMs)
            val resolved = geometry.videoSpanAtMs(timelineMs)
            assertNotNull(resolved)
            assertEquals(span.clipId, resolved?.clipId)
            // The playhead dp for that timestamp lands inside the block it belongs to.
            val playheadDp = geometry.msToDp(timelineMs)
            assertTrue(playheadDp >= span.startDp)
            assertTrue(playheadDp <= span.endDp)
        }
    }

    @Test
    fun `active clip resolution matches TimelineClock for every span`() {
        val clips = listOf(clip("v0", 900L), clip("v1", 300L), clip("v2", 4_000L))
        val geometry = TimelineGeometry.build(
            dpPerSecond = TimelineScale.MAX_DP_PER_SECOND,
            videoClips = clips,
        )
        for (span in geometry.videoSpans) {
            val probeMs = span.startMs + span.durationMs / 3L
            val active = TimelineClock.activeClipAt(clips, probeMs)
            val resolved = geometry.videoSpanAtMs(probeMs)
            assertEquals(active?.clip?.id, resolved?.clipId)
        }
    }

    @Test
    fun `scrub mapping clamps to the project extent`() {
        val geometry = TimelineGeometry.build(
            dpPerSecond = TimelineScale.DEFAULT_DP_PER_SECOND,
            videoClips = listOf(clip("v0", 3_000L)),
        )
        assertEquals(0L, geometry.dpToMs(-500f))
        assertEquals(3_000L, geometry.dpToMs(100_000f))
        assertEquals(3_000L, geometry.totalDurationMs)
        // Trailing padding is scrollable but never maps past the last frame.
        assertTrue(geometry.contentWidthDp > geometry.msToDp(geometry.totalDurationMs))
    }

    @Test
    fun `timed extent extends the timeline beyond the video track`() {
        val geometry = TimelineGeometry.build(
            dpPerSecond = TimelineScale.DEFAULT_DP_PER_SECOND,
            videoClips = listOf(clip("v0", 2_000L)),
            overlayClips = listOf(clip("o0", 3_000L, startTimeMs = 4_000L)),
            textClips = listOf(clip("t0", 1_000L, startTimeMs = 9_000L)),
        )
        assertEquals(10_000L, geometry.totalDurationMs)
    }

    @Test
    fun `timed rows pack by real overlap and keep ruler alignment`() {
        val overlays = listOf(
            clip("o0", 2_000L, startTimeMs = 0L),
            clip("o1", 2_000L, startTimeMs = 500L),
            clip("o2", 1_000L, startTimeMs = 2_500L),
        )
        val geometry = TimelineGeometry.build(
            dpPerSecond = TimelineScale.DEFAULT_DP_PER_SECOND,
            videoClips = listOf(clip("v0", 10_000L)),
            overlayClips = overlays,
        )
        val rows = geometry.packTimedRows(overlays)
        assertEquals(2, rows.size)
        assertEquals(2, rows[0].size)
        assertEquals(1, rows[1].size)
        for (row in rows) {
            for (span in row) {
                assertEquals(geometry.msToDp(span.startMs), span.startDp, 0.01f)
                assertEquals(geometry.msToDp(span.durationMs), span.widthDp, 0.01f)
            }
        }
        // Non-overlapping neighbours share a row.
        assertEquals("o0", rows[0][0].clipId)
        assertEquals("o2", rows[0][1].clipId)
        assertEquals("o1", rows[1][0].clipId)
    }

    @Test
    fun `empty project still yields a scrollable timeline`() {
        val geometry = TimelineGeometry.build(
            dpPerSecond = TimelineScale.DEFAULT_DP_PER_SECOND,
            videoClips = emptyList(),
        )
        assertEquals(TimelineGeometry.MIN_TOTAL_DURATION_MS, geometry.totalDurationMs)
        assertTrue(geometry.videoSpans.isEmpty())
        assertTrue(geometry.audioSpans.isEmpty())
        assertNull(geometry.videoSpanAtMs(0L))
        assertTrue(geometry.contentWidthDp >= TimelineGeometry.MIN_CONTENT_WIDTH_DP)
        assertTrue(geometry.packTimedRows(emptyList()).isEmpty())
    }

    @Test
    fun `zoom is clamped and NaN falls back to the default`() {
        val nanGeometry = TimelineGeometry.build(
            dpPerSecond = Float.NaN,
            videoClips = listOf(clip("v0", 5_000L)),
        )
        assertEquals(TimelineScale.DEFAULT_DP_PER_SECOND, nanGeometry.dpPerSecond, 0.001f)
        val extremeGeometry = TimelineGeometry.build(
            dpPerSecond = 10_000f,
            videoClips = listOf(clip("v0", 5_000L)),
        )
        assertEquals(TimelineScale.MAX_DP_PER_SECOND, extremeGeometry.dpPerSecond, 0.001f)
    }

    @Test
    fun `drag delta conversion is signed and zoom aware`() {
        val geometry = TimelineGeometry.build(
            dpPerSecond = TimelineScale.DEFAULT_DP_PER_SECOND,
            videoClips = listOf(clip("v0", 20_000L)),
        )
        assertEquals(1_000L, geometry.signedDpToMs(32f))
        assertEquals(-1_000L, geometry.signedDpToMs(-32f))
        assertEquals(0L, geometry.signedDpToMs(0f))
    }

    @Test
    fun `audio spans use the same axis as video spans`() {
        val geometry = TimelineGeometry.build(
            dpPerSecond = TimelineScale.DEFAULT_DP_PER_SECOND,
            videoClips = listOf(clip("v0", 1_000L), clip("v1", 1_000L)),
            audioClips = listOf(clip("a0", 2_000L)),
        )
        val videoEnd = geometry.videoSpans.last().endDp
        val audioEnd = geometry.audioSpans.last().endDp
        // Two 1 s video clips and one 2 s audio clip must end at the same dp.
        assertEquals(videoEnd, audioEnd, 0.01f)
        assertEquals(
            ProjectTimeline.effectiveDurationMs(geometry.audioSpans.first().clip),
            geometry.audioSpans.first().durationMs,
        )
    }
}
