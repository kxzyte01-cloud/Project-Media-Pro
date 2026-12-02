package com.projectmediapro.app.editor


import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.AudioTrackEngine
import com.projectmediapro.core.model.OverlayTrackEngine
import com.projectmediapro.core.model.TextTrackEngine
import com.projectmediapro.core.model.VideoTrackEngine
import com.projectmediapro.core.model.TextOverlayStyle
import com.projectmediapro.core.model.audioClips
import com.projectmediapro.core.model.videoClips
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test


class EditorClipLocationTest {


    private fun videoClip(id: String, durationMs: Long = 10_000L): Clip = Clip(
        id = id,
        mediaUri = "media/$id.mp4",
        startTimeMs = 0L,
        durationMs = durationMs,
        trimStartMs = 0L,
        trimEndMs = durationMs,
        sourceDurationMs = durationMs,
    )


    private fun mixedProject(): Project {
        var project = Project(id = "p1", title = "Test")
        project = VideoTrackEngine.appendClip(project, videoClip("v1"), newTrackId = "tv")
        project = VideoTrackEngine.appendClip(project, videoClip("v2"), newTrackId = "tv")
        project = AudioTrackEngine.addPositionedClip(project, videoClip("a1"), newTrackId = "ta")
        project = OverlayTrackEngine.addImageClip(project, clipId = "o1", mediaUri = "media/o1.png", newTrackId = "to")
        project = TextTrackEngine.addClip(
            project = project,
            clipId = "t1",
            text = "Hello",
            style = TextOverlayStyle(),
            newTrackId = "tt",
        )
        return project
    }


    @Test
    fun `finds clips on every track with correct capabilities`() {
        val project = mixedProject()


        val v1 = requireNotNull(project.findClipLocation("v1"))
        assertTrue(v1.isVideo)
        assertFalse(v1.isFreeTimed)
        assertEquals(1, v1.clipNumber)
        assertFalse(v1.canMoveEarlier)
        assertTrue(v1.canMoveLater)


        val v2 = requireNotNull(project.findClipLocation("v2"))
        assertTrue(v2.canMoveEarlier)
        assertFalse(v2.canMoveLater)


        val a1 = requireNotNull(project.findClipLocation("a1"))
        assertTrue(a1.isAudio)
        assertFalse(a1.isFreeTimed)


        val o1 = requireNotNull(project.findClipLocation("o1"))
        assertTrue(o1.isOverlay)
        assertTrue(o1.isFreeTimed)
        assertFalse(o1.canMoveEarlier)
        assertFalse(o1.canMoveLater)


        val t1 = requireNotNull(project.findClipLocation("t1"))
        assertTrue(t1.isText)
        assertTrue(t1.isFreeTimed)
    }


    @Test
    fun `unknown and null ids resolve to null`() {
        val project = mixedProject()
        assertNull(project.findClipLocation("missing"))
        assertNull(project.findClipLocation(null))
    }


    @Test
    fun `selection survives when the selected id still exists`() {
        val project = mixedProject()
        val edited = VideoTrackEngine.trimClip(project, "v2", 1_000L, 5_000L)
        assertEquals("v2", resolveClipSelection(project, "v2", edited))
    }


    @Test
    fun `selection falls back to same track index when clip disappears`() {
        val project = mixedProject()
        val edited = VideoTrackEngine.removeClip(project, "v1")
        assertEquals("v2", resolveClipSelection(project, "v1", edited))
    }


    @Test
    fun `selection falls back to first video when previous selection is unknown`() {
        val project = mixedProject()
        assertEquals("v1", resolveClipSelection(project, "ghost", project))
        assertEquals("v1", resolveClipSelection(project, null, project))
    }


    @Test
    fun `selection is null when every track becomes empty`() {
        val project = VideoTrackEngine.appendClip(
            Project(id = "p1", title = "Test"),
            videoClip("v1"),
            newTrackId = "tv",
        )
        val emptied = VideoTrackEngine.removeClip(project, "v1")
        assertTrue(emptied.videoClips().isEmpty())
        assertTrue(emptied.audioClips().isEmpty())
        assertNull(resolveClipSelection(project, "v1", emptied))
    }
}
