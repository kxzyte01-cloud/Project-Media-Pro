package com.projectmediapro.app.data.project


import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.core.model.AudioLane
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.Track
import com.projectmediapro.core.model.TrackType
import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder


class FileProjectRepositoryTest {


    @get:Rule
    val temp = TemporaryFolder()


    private var counter = 0
    private var now = 1_000L


    private fun repo(
        media: ProjectMediaStorage? = null,
        onDuplicated: (suspend (String, String) -> Unit)? = null,
        onDeleted: (suspend (String) -> Unit)? = null,
    ) = FileProjectRepository(
        directory = temp.root.resolve("projects").also { it.mkdirs() },
        idProvider = { "id${counter++}" },
        clock = { now },
        mediaStorage = media,
        onProjectDeleted = onDeleted,
        onProjectDuplicated = onDuplicated,
    )


    private fun stageMedia(media: ProjectMediaStorage, relativePath: String, payload: String): File {
        val file = requireNotNull(media.resolve(relativePath))
        requireNotNull(file.parentFile).mkdirs()
        file.writeText(payload)
        return file
    }


    @Test
    fun createListGetSave_roundTrips() = runTest {
        val repo = repo()
        val created = repo.createProject("  My Project  ")
        assertEquals("My Project", created.title)
        assertEquals(1, repo.listProjects().size)
        now = 5_000L
        repo.saveProject(created.copy(title = "Renamed"))
        val loaded = requireNotNull(repo.getProject(created.id))
        assertEquals("Renamed", loaded.title)
        assertEquals(5_000L, loaded.updatedAt)
    }


    @Test
    fun saveProject_recomputesDurationFromPositionedAudio() = runTest {
        val repo = repo()
        val created = repo.createProject("P")
        val withAudio = created.copy(
            tracks = created.tracks + Track(
                id = "ta",
                type = TrackType.AUDIO,
                audioLane = AudioLane.VOICEOVER,
                clips = listOf(
                    Clip(id = "vo", mediaUri = "v.wav", startTimeMs = 30_000L, durationMs = 5_000L, trimEndMs = 5_000L, sourceDurationMs = 5_000L),
                ),
            ),
        )
        repo.saveProject(withAudio)
        val loaded = requireNotNull(repo.getProject(created.id))
        assertEquals(35_000L, loaded.durationMs)
        assertEquals(30_000L, loaded.tracks.last().clips[0].startTimeMs)
    }


    @Test
    fun rename_rejectsBlankAndUnknownId() = runTest {
        val repo = repo()
        val created = repo.createProject("P")
        assertNull(repo.renameProject(created.id, "   "))
        assertNull(repo.renameProject("nope", "X"))
        assertNotNull(repo.renameProject(created.id, "New"))
    }


    @Test
    fun duplicate_copiesMediaAndRewritesPaths() = runTest {
        val media = ProjectMediaStorage(temp.newFolder("media"))
        var clonedCaptions: Pair<String, String>? = null
        val repo = repo(media, onDuplicated = { s, t -> clonedCaptions = s to t })
        val created = repo.createProject("P")
        stageMedia(media, "${created.id}/clip.mp4", "bytes")
        repo.saveProject(
            created.copy(
                tracks = listOf(
                    Track(
                        id = "tv", type = TrackType.VIDEO,
                        clips = listOf(Clip(id = "c1", mediaUri = "${created.id}/clip.mp4", startTimeMs = 0L, durationMs = 2_000L)),
                    ),
                ),
            ),
        )
        val copy = requireNotNull(repo.duplicateProject(created.id))
        assertTrue(copy.title.endsWith("(Copy)"))
        assertEquals("${copy.id}/clip.mp4", copy.tracks[0].clips[0].mediaUri)
        assertTrue(requireNotNull(media.resolve("${copy.id}/clip.mp4")).isFile)
        assertEquals(created.id to copy.id, clonedCaptions)
    }


    /**
     * idProvider yields id0 = project, id1 = initial video track, id2 = duplicate project.
     * Rollback must remove the DUPLICATE's media folder (id2), never the source's.
     */
    @Test
    fun duplicate_rollsBackWhenCaptionCloneFails() = runTest {
        val media = ProjectMediaStorage(temp.newFolder("media"))
        val repo = repo(media, onDuplicated = { _, _ -> throw IOException("caption clone failed") })
        val created = repo.createProject("P")
        assertEquals("id0", created.id)
        val sourceFile = stageMedia(media, "${created.id}/clip.mp4", "bytes")
        val before = repo.listProjects().size
        val failed = runCatching { repo.duplicateProject(created.id) }
        assertTrue(failed.isFailure)
        assertEquals(before, repo.listProjects().size)
        assertTrue(media.listMediaFiles("id2").isEmpty())
        assertNull(repo.getProject("id2"))
        assertTrue(sourceFile.isFile)
    }


    @Test
    fun delete_removesFileDraftAndMedia() = runTest {
        val media = ProjectMediaStorage(temp.newFolder("media"))
        var deletedId: String? = null
        val repo = repo(media, onDeleted = { deletedId = it })
        val created = repo.createProject("P")
        stageMedia(media, "${created.id}/c.mp4", "x")
        repo.saveDraft(created.copy(title = "draft"))
        repo.deleteProject(created.id)
        assertNull(repo.getProject(created.id))
        assertNull(repo.loadDraft(created.id))
        assertTrue(media.listMediaFiles(created.id).isEmpty())
        assertEquals(created.id, deletedId)
    }


    @Test
    fun crashRecovery_draftNewerThanCommitIsOffered() = runTest {
        val repo = repo()
        val created = repo.createProject("P")
        now = 2_000L
        repo.saveProject(created)
        assertNull(repo.recoveryCandidate(created.id))
        now = 9_000L
        repo.saveDraft(created.copy(title = "Unsaved edits"))
        val candidate = requireNotNull(repo.recoveryCandidate(created.id))
        assertEquals("Unsaved edits", candidate.title)
        assertEquals(9_000L, candidate.updatedAt)
        assertEquals(1, repo.listRecoverableDrafts().size)
        now = 12_000L
        repo.saveProject(candidate)
        assertNull(repo.loadDraft(created.id))
        assertNull(repo.recoveryCandidate(created.id))
        assertTrue(repo.listRecoverableDrafts().isEmpty())
    }


    @Test
    fun corruptProjectFile_isSkippedNotCrashing() = runTest {
        val repo = repo()
        val created = repo.createProject("Good")
        temp.root.resolve("projects/bad.pmp.json").writeText("{ not json")
        val list = repo.listProjects()
        assertEquals(1, list.size)
        assertEquals(created.id, list[0].id)
    }


    @Test
    fun delete_surfacesCaptionCleanupFailureInsteadOfSwallowing() = runTest {
        val media = ProjectMediaStorage(temp.newFolder("media"))
        val repo = repo(media, onDeleted = { throw IOException("caption delete failed") })
        val created = repo.createProject("P")
        val result = runCatching { repo.deleteProject(created.id) }
        assertTrue("Expected IOException when cleanup callback fails", result.isFailure)
        assertTrue(result.exceptionOrNull() is IOException)
    }


    @Test
    fun invalidIds_areRejected() = runTest {
        val repo = repo()
        assertNull(repo.getProject("../evil"))
        assertFalse(FileProjectRepository.isValidId("has space"))
        assertTrue(FileProjectRepository.isValidId("ok_id-1"))
    }
}
