package com.projectmediapro.app.editor


import com.projectmediapro.app.data.export.VideoExportException
import com.projectmediapro.app.data.media.VideoImportException
import com.projectmediapro.core.model.TrackType


/** Maps a media-import failure onto the track-specific error the user should see. */
internal fun mapImportError(
    reason: VideoImportException.Reason,
    trackType: TrackType,
): EditorError = when (reason) {
    VideoImportException.Reason.NOT_A_VIDEO -> when (trackType) {
        TrackType.AUDIO -> EditorError.IMPORT_NOT_AUDIO
        TrackType.OVERLAY -> EditorError.IMPORT_NOT_IMAGE
        else -> EditorError.IMPORT_NOT_A_VIDEO
    }
    VideoImportException.Reason.NO_SPACE -> EditorError.IMPORT_NO_SPACE
    VideoImportException.Reason.UNREADABLE,
    VideoImportException.Reason.FAILED,
    -> EditorError.IMPORT_FAILED
}


/** Maps an export failure reason onto its user-facing error category. */
internal fun mapExportError(reason: VideoExportException.Reason): EditorError = when (reason) {
    VideoExportException.Reason.UNSUPPORTED -> EditorError.EXPORT_UNSUPPORTED
    VideoExportException.Reason.NO_SPACE -> EditorError.EXPORT_NO_SPACE
    VideoExportException.Reason.FAILED -> EditorError.EXPORT_FAILED
}
