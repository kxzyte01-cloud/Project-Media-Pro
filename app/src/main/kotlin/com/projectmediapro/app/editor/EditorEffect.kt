package com.projectmediapro.app.editor


/**
 * One-shot side effects delivered over a channel so SAF launchers and navigation live in
 * the Compose layer while all decision logic stays in testable coordinators.
 */
sealed interface EditorEffect {
    /** Pre-Q export: ask the user for an MP4 destination document. */
    data class RequestExportDocument(val suggestedName: String) : EditorEffect


    /** Pre-Q snapshot: ask the user for a PNG destination document at [timelinePositionMs]. */
    data class RequestSnapshotDocument(val suggestedName: String, val timelinePositionMs: Long) : EditorEffect


    data object RequestCustomFontImport : EditorEffect
    data object RequestMotionPackImport : EditorEffect
    data class RequestTemplatePackExportDocument(val templateId: String, val suggestedName: String) : EditorEffect
    data class ShowMessage(val message: String) : EditorEffect
}
