package com.projectmediapro.app.editor


import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.app.data.media.copyStreamAtomically
import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test


class EditorUiStateTest {


    private fun loaded(): EditorUiState.Loaded =
        EditorUiState.Loaded(project = Project(id = "p1", title = "Test"))


    @Test
    fun `idle state is not busy`() {
        val state = loaded()
        assertFalse(state.isBusy)
        assertFalse(state.isImporting)
        assertFalse(state.isBackgroundProcessing)
    }


    @Test
    fun `import on any track marks the editor busy`() {
        for (track in listOf(TrackType.VIDEO, TrackType.AUDIO, TrackType.OVERLAY, TrackType.TEXT)) {
            val state = loaded().copy(importingTrack = track)
            assertTrue(state.isBusy)
            assertTrue(state.isImporting)
        }
        assertTrue(loaded().copy(importingTrack = TrackType.AUDIO).isImportingAudio)
        assertTrue(loaded().copy(importingTrack = TrackType.OVERLAY).isImportingOverlay)
        assertFalse(loaded().copy(importingTrack = TrackType.VIDEO).isImportingAudio)
    }


    @Test
    fun `running export marks the editor busy but done does not`() {
        assertTrue(loaded().copy(export = ExportUiState.Running(42)).isBusy)
        assertFalse(loaded().copy(export = ExportUiState.Done(savedToGallery = true)).isBusy)
        assertFalse(loaded().copy(export = ExportUiState.Idle).isBusy)
    }


    @Test
    fun `transcription and beat detection block destructive edits`() {
        val transcribing = loaded().copy(isTranscribingCaptions = true)
        assertTrue(transcribing.isBackgroundProcessing)
        assertTrue(transcribing.isBusy)


        val detecting = loaded().copy(isDetectingBeats = true)
        assertTrue(detecting.isBackgroundProcessing)
        assertTrue(detecting.isBusy)
    }


    @Test
    fun `import progress percent tracks determinate and indeterminate states`() {
        assertNull(loaded().importProgressPercent)
        val importing = loaded().copy(importingTrack = TrackType.VIDEO, importProgressPercent = 64)
        assertTrue(importing.isImporting)
        assertEquals(64, importing.importProgressPercent)
    }


    @Test
    fun `copyStreamAtomically reports monotonic byte progress`() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "pmp_import_prog_${System.nanoTime()}")
        val partFile = File(tempDir, "clip.mp4.part")
        val finalFile = File(tempDir, "clip.mp4")
        val payload = ByteArray(150_000) { (it % 251).toByte() }
        val reported = mutableListOf<Long>()
        try {
            copyStreamAtomically(
                input = ByteArrayInputStream(payload),
                partFile = partFile,
                finalFile = finalFile,
                onBytesCopied = { reported.add(it) },
            )
            assertTrue(finalFile.exists())
            assertEquals(payload.size.toLong(), finalFile.length())
            assertTrue(reported.isNotEmpty())
            assertEquals(payload.size.toLong(), reported.last())
            assertTrue(reported.zipWithNext().all { (a, b) -> b > a })
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
