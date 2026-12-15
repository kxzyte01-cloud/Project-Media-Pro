package com.projectmediapro.app.editor


import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ExportQuality
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.VideoTrackEngine
import com.projectmediapro.core.model.videoClips
import com.projectmediapro.feature.captions.CaptionDocument
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test


@OptIn(ExperimentalCoroutinesApi::class)
class EditorProjectStoreTest {


    private class FakePersistence(initial: Project?) : EditorProjectPersistence {
        var stored: Project? = initial
        var failNextSave: Boolean = false
        var loadThrows: Boolean = false


        override suspend fun load(projectId: String): Project? {
            if (loadThrows) throw IOException("unreadable")
            return stored?.takeIf { it.id == projectId }
        }


        override suspend fun save(project: Project) {
            if (failNextSave) {
                failNextSave = false
                throw IOException("disk full")
            }
            stored = project
        }
    }


    private object FakeMedia : EditorMediaIndexPort {
        override fun index(project: Project): EditorMediaIndex = EditorMediaIndex()
    }


    private class FakeCaptions : EditorCaptionStore {
        var document: CaptionDocument? = null
        var failNextWrite: Boolean = false
        override suspend fun load(projectId: String): CaptionDocument? = document
        override suspend fun save(document: CaptionDocument) {
            if (failNextWrite) {
                failNextWrite = false
                throw IOException("caption save failed")
            }
            this.document = document
        }
        override suspend fun delete(projectId: String) {
            if (failNextWrite) {
                failNextWrite = false
                throw IOException("caption delete failed")
            }
            document = null
        }
    }


    private fun videoClip(id: String, durationMs: Long = 10_000L): Clip = Clip(
        id = id,
        mediaUri = "media/$id.mp4",
        startTimeMs = 0L,
        durationMs = durationMs,
        trimStartMs = 0L,
        trimEndMs = durationMs,
        sourceDurationMs = durationMs,
    )


    private fun projectWithVideo(): Project = VideoTrackEngine.appendClip(
        Project(id = "p1", title = "Test"),
        videoClip("v1"),
        newTrackId = "tv",
    )


    private fun store(
        persistence: FakePersistence,
        captions: FakeCaptions = FakeCaptions(),
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): EditorProjectStore = EditorProjectStore(persistence, FakeMedia, captions, dispatcher)


    @Test
    fun `load populates loaded state with first video selected`() = runTest {
        val persistence = FakePersistence(projectWithVideo())
        val store = store(persistence, dispatcher = UnconfinedTestDispatcher(testScheduler))
        store.load("p1")
        val loaded = requireNotNull(store.loadedOrNull)
        assertEquals("p1", loaded.project.id)
        assertEquals("v1", loaded.selectedClipId)
        assertFalse(loaded.canUndo)
        assertFalse(loaded.canRedo)
        assertNull(loaded.error)
    }


    @Test
    fun `missing project resolves to NotFound and read failure to Error`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val missing = store(FakePersistence(null), dispatcher = dispatcher)
        missing.load("nope")
        assertEquals(EditorUiState.NotFound, missing.uiState.value)


        val broken = store(FakePersistence(projectWithVideo()).apply { loadThrows = true }, dispatcher = dispatcher)
        broken.load("p1")
        assertEquals(EditorUiState.Error, broken.uiState.value)
    }


    @Test
    fun `undoable transition commits, pushes history, and syncs selection`() = runTest {
        val persistence = FakePersistence(projectWithVideo())
        val store = store(persistence, dispatcher = UnconfinedTestDispatcher(testScheduler))
        store.load("p1")


        val outcome = store.transition(preferredSelectedClipId = "v1", undoable = true) { project ->
            VideoTrackEngine.trimClip(project, "v1", 1_000L, 5_000L)
        }
        assertEquals(EditorEditOutcome.APPLIED, outcome)
        val loaded = requireNotNull(store.loadedOrNull)
        val clip = requireNotNull(loaded.project.videoClips().firstOrNull())
        assertEquals(4_000L, TimelineSanitizer.effectiveDurationMs(clip))
        assertTrue(loaded.canUndo)
        assertFalse(loaded.canRedo)
        assertEquals("v1", loaded.selectedClipId)
        assertEquals(loaded.project, persistence.stored)
    }


    @Test
    fun `no-op transition clears the active dialog unless kept`() = runTest {
        val store = store(FakePersistence(projectWithVideo()), dispatcher = UnconfinedTestDispatcher(testScheduler))
        store.load("p1")
        store.updateLoaded { it.copy(activeDialog = EditorDialog.Canvas) }


        val outcome = store.transition { null }
        assertEquals(EditorEditOutcome.NO_CHANGE, outcome)
        assertNull(requireNotNull(store.loadedOrNull).activeDialog)


        store.updateLoaded { it.copy(activeDialog = EditorDialog.Beats) }
        store.transition(keepActiveDialog = true) { null }
        assertEquals(EditorDialog.Beats, requireNotNull(store.loadedOrNull).activeDialog)
    }


    @Test
    fun `save failure rolls back project and surfaces SAVE_FAILED`() = runTest {
        val original = projectWithVideo()
        val persistence = FakePersistence(original)
        val store = store(persistence, dispatcher = UnconfinedTestDispatcher(testScheduler))
        store.load("p1")
        persistence.failNextSave = true


        val outcome = store.transition(undoable = true) { project ->
            VideoTrackEngine.trimClip(project, "v1", 1_000L, 5_000L)
        }
        assertEquals(EditorEditOutcome.FAILED, outcome)
        val loaded = requireNotNull(store.loadedOrNull)
        assertEquals(original, loaded.project)
        assertEquals(EditorError.SAVE_FAILED, loaded.error)
        assertFalse(loaded.canUndo)
        assertEquals(original, persistence.stored)
    }


    @Test
    fun `undo and redo restore timeline while preserving export preferences`() = runTest {
        val store = store(FakePersistence(projectWithVideo()), dispatcher = UnconfinedTestDispatcher(testScheduler))
        store.load("p1")


        store.transition(undoable = true) { project ->
            VideoTrackEngine.trimClip(project, "v1", 1_000L, 5_000L)
        }
        store.transition { it.copy(exportQuality = ExportQuality.UHD_4K) }


        assertEquals(EditorEditOutcome.APPLIED, store.stepHistory(forward = false))
        val undone = requireNotNull(store.loadedOrNull)
        val restored = requireNotNull(undone.project.videoClips().firstOrNull())
        assertEquals(10_000L, TimelineSanitizer.effectiveDurationMs(restored))
        assertEquals(ExportQuality.UHD_4K, undone.project.exportQuality)
        assertTrue(undone.canRedo)


        assertEquals(EditorEditOutcome.APPLIED, store.stepHistory(forward = true))
        val redone = requireNotNull(store.loadedOrNull)
        val trimmed = requireNotNull(redone.project.videoClips().firstOrNull())
        assertEquals(4_000L, TimelineSanitizer.effectiveDurationMs(trimmed))
        assertEquals(ExportQuality.UHD_4K, redone.project.exportQuality)
    }


    @Test
    fun `busy state rejects transitions`() = runTest {
        val store = store(FakePersistence(projectWithVideo()), dispatcher = UnconfinedTestDispatcher(testScheduler))
        store.load("p1")
        store.updateLoaded { it.copy(importingTrack = TrackType.AUDIO) }


        val outcome = store.transition(undoable = true) { project ->
            VideoTrackEngine.trimClip(project, "v1", 1_000L, 5_000L)
        }
        assertEquals(EditorEditOutcome.FAILED, outcome)
        assertEquals(10_000L, TimelineSanitizer.effectiveDurationMs(
            requireNotNull(requireNotNull(store.loadedOrNull).project.videoClips().firstOrNull()),
        ))
    }


    @Test
    fun `resetHistoryOnSave clears undo stack for structural imports`() = runTest {
        val store = store(FakePersistence(projectWithVideo()), dispatcher = UnconfinedTestDispatcher(testScheduler))
        store.load("p1")
        store.transition(undoable = true) { project ->
            VideoTrackEngine.trimClip(project, "v1", 1_000L, 5_000L)
        }
        assertTrue(requireNotNull(store.loadedOrNull).canUndo)


        val outcome = store.transition(resetHistoryOnSave = true) { project ->
            VideoTrackEngine.appendClip(project, videoClip("v2"), newTrackId = "tv")
        }
        assertEquals(EditorEditOutcome.APPLIED, outcome)
        val loaded = requireNotNull(store.loadedOrNull)
        assertFalse(loaded.canUndo)
        assertFalse(loaded.canRedo)
        assertEquals(2, loaded.project.videoClips().size)
    }


    @Test
    fun `caption commits participate in undo and redo including clear and rollback`() = runTest {
        val persistence = FakePersistence(projectWithVideo())
        val captions = FakeCaptions()
        val store = store(persistence, captions, UnconfinedTestDispatcher(testScheduler))
        store.load("p1")

        val doc1 = CaptionDocument(
            projectId = "p1",
            rawWords = emptyList(),
            lines = emptyList(),
            globalOffsetUs = 0L,
        )
        val doc2 = doc1.copy(globalOffsetUs = 500_000L)

        assertEquals(EditorEditOutcome.APPLIED, store.commitCaptions(doc1))
        assertEquals(doc1, captions.document)
        assertTrue(requireNotNull(store.loadedOrNull).canUndo)

        assertEquals(EditorEditOutcome.APPLIED, store.commitCaptions(doc2))
        assertEquals(doc2, captions.document)

        // Undo doc2 -> doc1
        assertEquals(EditorEditOutcome.APPLIED, store.stepHistory(forward = false))
        assertEquals(doc1, requireNotNull(store.loadedOrNull).captionDocument)
        assertEquals(doc1, captions.document)
        assertTrue(requireNotNull(store.loadedOrNull).canRedo)

        // Undo doc1 -> null (deletes caption file)
        assertEquals(EditorEditOutcome.APPLIED, store.stepHistory(forward = false))
        assertNull(requireNotNull(store.loadedOrNull).captionDocument)
        assertNull(captions.document)
        assertFalse(requireNotNull(store.loadedOrNull).canUndo)

        // Redo failure rolls back history without diverging from disk
        captions.failNextWrite = true
        assertEquals(EditorEditOutcome.FAILED, store.stepHistory(forward = true))
        assertNull(requireNotNull(store.loadedOrNull).captionDocument)
        assertEquals(EditorError.SAVE_FAILED, requireNotNull(store.loadedOrNull).error)
        assertTrue(requireNotNull(store.loadedOrNull).canRedo)

        // Retry redo succeeds -> restores doc1
        assertEquals(EditorEditOutcome.APPLIED, store.stepHistory(forward = true))
        assertEquals(doc1, requireNotNull(store.loadedOrNull).captionDocument)
        assertEquals(doc1, captions.document)
    }
}
