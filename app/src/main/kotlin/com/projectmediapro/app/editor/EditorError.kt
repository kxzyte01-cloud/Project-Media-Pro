package com.projectmediapro.app.editor


/**
 * Stable, user-presentable editor failure categories. The UI layer maps each value to a
 * string resource; coordinators never surface raw exception text.
 */
enum class EditorError {
    IMPORT_FAILED,
    IMPORT_NOT_A_VIDEO,
    IMPORT_NOT_AUDIO,
    IMPORT_NOT_IMAGE,
    IMPORT_NO_SPACE,
    IMPORT_NOT_MEDIA,
    SAVE_FAILED,
    EXPORT_FAILED,
    EXPORT_UNSUPPORTED,
    EXPORT_NO_SPACE,
    EXPORT_SAVE_FAILED,
    EXPORT_NOTHING,
    CAPTIONS_FAILED,
    CAPTIONS_NON_ENGLISH_DRIFT,
    CAPTIONS_TRUNCATED,
    CAPTIONS_PLACEHOLDER_FALLBACK,
    FREEZE_FRAME_FAILED,
    EXTRACT_AUDIO_FAILED,
    BEATS_DETECT_FAILED,
    SNAPSHOT_FAILED,
    VOICEOVER_PERMISSION_DENIED,
    VOICEOVER_FAILED,
    CUSTOM_FONT_FAILED,
    TEMPLATE_SAVE_FAILED,
}
