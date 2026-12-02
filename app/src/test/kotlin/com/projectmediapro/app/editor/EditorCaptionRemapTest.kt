package com.projectmediapro.app.editor

import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.VideoTrackEngine
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionStyle
import com.projectmediapro.feature.captions.SrtCaptionCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorCaptionRemapTest {

    private fun projectWithVideo(): Project = VideoTrackEngine.appendClip(
        Project(id = "p1", title = "Test"),
        Clip(
            id = "v1",
            mediaUri = "media/v1.mp4",
            startTimeMs = 0L,
            durationMs = 10_000L,
            trimStartMs = 0L,
            trimEndMs = 10_000L,
            sourceDurationMs = 10_000L,
        ),
        newTrackId = "tv",
    )

    private fun document(): CaptionDocument =
        SrtCaptionCodec.decode(
            projectId = "p1",
            srtText = "1\n00:00:01,000 --> 00:00:02,000\nhello world\n",
            style = CaptionStyle(),
        )

    @Test
    fun `unchanged timeline returns null`() {
        val project = projectWithVideo()
        val doc = document()
        assertTrue(doc.rawWords.isNotEmpty())
        assertNull(remapCaptionDocumentForTimelineChange(project, project, doc))
    }

    @Test
    fun `empty raw words returns null`() {
        val project = projectWithVideo()
        val doc = document().copy(rawWords = emptyList(), lines = emptyList())
        assertNull(remapCaptionDocumentForTimelineChange(project, project, doc))
    }

    @Test
    fun `trim start shift moves word timestamps earlier on the timeline`() {
        val previous = projectWithVideo()
        val doc = document()
        val firstWord = requireNotNull(doc.rawWords.firstOrNull())
        assertEquals(1_000_000L, firstWord.startUs)

        val target = VideoTrackEngine.trimClip(previous, "v1", 500L, 10_000L)
        val remapped = requireNotNull(remapCaptionDocumentForTimelineChange(previous, target, doc))
        val remappedFirst = requireNotNull(remapped.rawWords.firstOrNull())
        assertEquals(doc.rawWords.size, remapped.rawWords.size)
        assertEquals(500_000L, remappedFirst.startUs)
        assertTrue(remappedFirst.endUs >= remappedFirst.startUs + 40_000L)
    }

    @Test
    fun `removing every video clip clears words and lines`() {
        val previous = projectWithVideo()
        val doc = document()
        val emptied = VideoTrackEngine.removeClip(previous, "v1")
        val remapped = requireNotNull(remapCaptionDocumentForTimelineChange(previous, emptied, doc))
        assertTrue(remapped.rawWords.isEmpty())
        assertTrue(remapped.lines.isEmpty())
    }

    @Test
    fun `words outside the surviving trim window are dropped`() {
        val previous = projectWithVideo()
        val doc = document()
        val target = VideoTrackEngine.trimClip(previous, "v1", 5_000L, 10_000L)
        val remapped = requireNotNull(remapCaptionDocumentForTimelineChange(previous, target, doc))
        assertTrue(remapped.rawWords.isEmpty())
    }
}
