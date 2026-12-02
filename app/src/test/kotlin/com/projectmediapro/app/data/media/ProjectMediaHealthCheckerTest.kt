package com.projectmediapro.app.data.media

import com.projectmediapro.core.model.AudioLane
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.Track
import com.projectmediapro.core.model.TrackType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectMediaHealthCheckerTest {
    @get:Rule val temp = TemporaryFolder()

    private fun project(): Project = Project(
        id = "p",
        title = "P",
        tracks = listOf(
            Track(
                id = "tv", type = TrackType.VIDEO,
                clips = listOf(
                    Clip(id = "v1", mediaUri = "p/v1.mp4", startTimeMs = 0L, durationMs = 4_000L, trimEndMs = 4_000L, sourceDurationMs = 4_000L),
                    Clip(id = "v2", mediaUri = "p/v2.mp4", startTimeMs = 4_000L, durationMs = 3_000L, trimEndMs = 3_000L, sourceDurationMs = 3_000L),
                ),
            ),
            Track(
                id = "ta", type = TrackType.AUDIO, audioLane = AudioLane.VOICEOVER,
                clips = listOf(Clip(id = "a1", mediaUri = "p/a1.wav", startTimeMs = 30_000L, durationMs = 5_000L, trimEndMs = 5_000L, sourceDurationMs = 5_000L)),
            ),
            Track(id = "tt", type = TrackType.TEXT, clips = listOf(Clip(id = "t1", mediaUri = "", startTimeMs = 0L, durationMs = 2_000L, textContent = "Hi"))),
        ),
    )

    @Test
    fun detectsMissingAndZeroByteFiles() {
        val storage = ProjectMediaStorage(temp.newFolder("media"))
        requireNotNull(storage.resolve("p/v1.mp4")).let { it.parentFile?.mkdirs(); it.writeText("ok") }
        requireNotNull(storage.resolve("p/v2.mp4")).let { it.parentFile?.mkdirs(); it.writeText("") }
        val issues = ProjectMediaHealthChecker.findMissingMedia(project(), storage)
        assertEquals(listOf("v2", "a1"), issues.map { it.clipId })
        assertTrue(ProjectMediaHealthChecker.hasIssues(project(), storage))
    }

    @Test
    fun textClipsWithoutMediaAreNeverFlagged() {
        val storage = ProjectMediaStorage(temp.newFolder("media"))
        val issues = ProjectMediaHealthChecker.findMissingMedia(project(), storage)
        assertFalse(issues.any { it.clipId == "t1" })
    }

    @Test
    fun removeMissingClips_repacksVideoButKeepsAudioPosition() {
        val cleaned = ProjectMediaHealthChecker.removeMissingClips(project(), setOf("v1"))
        val video = cleaned.tracks.first { it.type == TrackType.VIDEO }.clips
        assertEquals(1, video.size)
        assertEquals(0L, video[0].startTimeMs)
        val audio = cleaned.tracks.first { it.type == TrackType.AUDIO }.clips
        assertEquals(30_000L, audio[0].startTimeMs)
        assertEquals(35_000L, cleaned.durationMs)
    }

    @Test
    fun healthyFileCheck_rejectsDirectoriesAndEmptyFiles() {
        val dir = temp.newFolder("dir")
        val empty = temp.newFile("empty.mp4")
        val good = temp.newFile("good.mp4").apply { writeText("x") }
        assertFalse(ProjectMediaHealthChecker.isHealthyMediaFile(null))
        assertFalse(ProjectMediaHealthChecker.isHealthyMediaFile(dir))
        assertFalse(ProjectMediaHealthChecker.isHealthyMediaFile(empty))
        assertTrue(ProjectMediaHealthChecker.isHealthyMediaFile(good))
    }
}
