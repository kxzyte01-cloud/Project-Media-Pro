package com.projectmediapro.app.editor


import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.TrackType
import org.junit.Assert.assertFalse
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
}
