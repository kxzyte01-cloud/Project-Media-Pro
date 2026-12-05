package com.projectmediapro.app.editor


import com.projectmediapro.app.data.export.VideoExportException
import com.projectmediapro.app.data.media.VideoImportException
import com.projectmediapro.core.model.TrackType
import org.junit.Assert.assertEquals
import org.junit.Test


class EditorErrorMappingTest {


    @Test
    fun `wrong media type maps per target track`() {
        assertEquals(
            EditorError.IMPORT_NOT_A_VIDEO,
            mapImportError(VideoImportException.Reason.NOT_A_VIDEO, TrackType.VIDEO),
        )
        assertEquals(
            EditorError.IMPORT_NOT_AUDIO,
            mapImportError(VideoImportException.Reason.NOT_A_VIDEO, TrackType.AUDIO),
        )
        assertEquals(
            EditorError.IMPORT_NOT_IMAGE,
            mapImportError(VideoImportException.Reason.NOT_A_VIDEO, TrackType.OVERLAY),
        )
    }


    @Test
    fun `no space and generic import failures map cleanly`() {
        assertEquals(
            EditorError.IMPORT_NO_SPACE,
            mapImportError(VideoImportException.Reason.NO_SPACE, TrackType.VIDEO),
        )
        assertEquals(
            EditorError.IMPORT_FAILED,
            mapImportError(VideoImportException.Reason.UNREADABLE, TrackType.AUDIO),
        )
        assertEquals(
            EditorError.IMPORT_FAILED,
            mapImportError(VideoImportException.Reason.FAILED, TrackType.OVERLAY),
        )
    }


    @Test
    fun `export reasons map to distinct user-facing errors`() {
        assertEquals(
            EditorError.EXPORT_UNSUPPORTED,
            mapExportError(VideoExportException.Reason.UNSUPPORTED),
        )
        assertEquals(
            EditorError.EXPORT_NO_SPACE,
            mapExportError(VideoExportException.Reason.NO_SPACE),
        )
        assertEquals(
            EditorError.EXPORT_FAILED,
            mapExportError(VideoExportException.Reason.FAILED),
        )
    }
}
