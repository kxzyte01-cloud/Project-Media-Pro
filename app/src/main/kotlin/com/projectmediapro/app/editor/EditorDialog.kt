package com.projectmediapro.app.editor


/**
 * Descriptor of the single active editor dialog/sheet. Only one dialog can be open at a
 * time; the owning coordinator resolves the target clip from the committed project when
 * the sheet renders, so a stale clip snapshot can never be edited.
 */
sealed interface EditorDialog {
    data class Trim(val clipId: String) : EditorDialog
    data class Speed(val clipId: String) : EditorDialog
    data class Volume(val clipId: String) : EditorDialog
    data class Transform(val clipId: String) : EditorDialog
    data class Crop(val clipId: String) : EditorDialog
    data class FreezeFrame(val clipId: String) : EditorDialog
    data class ClipEffects(val clipId: String) : EditorDialog
    data class OverlayPosition(val clipId: String) : EditorDialog
    data class OverlayTiming(val clipId: String) : EditorDialog
    data class TextEdit(val clipId: String?) : EditorDialog
    data class MorphShapeEdit(val clipId: String?) : EditorDialog
    data class BrushStrokeEdit(val clipId: String?) : EditorDialog
    data class TextPosition(val clipId: String) : EditorDialog
    data class TextTiming(val clipId: String) : EditorDialog
    data class Keyframes(val clipId: String) : EditorDialog
    data class ClipAnimation(val clipId: String) : EditorDialog
    data class ClipMask(val clipId: String) : EditorDialog
    data class SilenceCut(val clipId: String) : EditorDialog
    data class ChromaKey(val clipId: String) : EditorDialog
    data object Captions : EditorDialog
    data object NewsStudio : EditorDialog
    data object Beats : EditorDialog
    data object Canvas : EditorDialog
    data object Voiceover : EditorDialog
    data object ExportQuality : EditorDialog
}
