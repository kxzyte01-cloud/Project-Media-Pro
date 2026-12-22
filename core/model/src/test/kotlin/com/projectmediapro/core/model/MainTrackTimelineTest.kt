package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MainTrackTimelineTest {

    private fun still(id: String, startTimeMs: Long, durationMs: Long) = Clip(
        id = id,
        mediaUri = "media/$id.jpg",
        startTimeMs = startTimeMs,
        durationMs = durationMs,
        isVideo = false,
        isStillImage = true,
    )

    @Test
    fun windowsPackBackToBackAndIgnoreStoredStartTime() {
        val windows = MainTrackTimeline.windows(
            listOf(still("a", 2_000L, 3_000L), still("b", 9_000L, 1_000L)),
        )
        assertEquals(listOf(0L, 3_000L), windows.map { it.startMs })
        assertEquals(listOf(3_000L, 4_000L), windows.map { it.endMs })
    }

    @Test
    fun boundaryBelongsToNextClipAndLastClipHoldsPastEnd() {
        val windows = MainTrackTimeline.windows(
            listOf(still("a", 0L, 3_000L), still("b", 3_000L, 1_000L)),
        )
        assertEquals("a", MainTrackTimeline.activeAt(windows, 2_999L)?.clip?.id)
        assertEquals("b", MainTrackTimeline.activeAt(windows, 3_000L)?.clip?.id)
        assertEquals("b", MainTrackTimeline.activeAt(windows, 8_000L)?.clip?.id)
    }

    @Test
    fun zeroDurationClipsAreSkippedAndEmptyTrackHasNoActiveClip() {
        val windows = MainTrackTimeline.windows(listOf(still("zero", 0L, 0L)))
        assertNull(MainTrackTimeline.activeAt(windows, 0L))
    }

    @Test
    fun negativePlayheadClampsToFirstWindowAndSaturatingOverflowSkipsTail() {
        val windows = MainTrackTimeline.windows(
            listOf(
                still("first", 0L, Long.MAX_VALUE),
                still("overflow", 0L, 5_000L),
            ),
        )
        assertEquals(1, windows.size)
        assertEquals("first", MainTrackTimeline.activeAt(windows, -500L)?.clip?.id)
    }
}
