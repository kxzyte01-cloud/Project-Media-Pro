package com.projectmediapro.core.model

import kotlinx.serialization.Serializable

@Serializable
data class Template(
    val id: String,
    val name: String,
    val description: String = "",
    val slots: List<Slot> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis(),
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val canvasAspect: CanvasAspect = CanvasAspect.ORIGINAL,
    val canvasBackground: CanvasBackground = CanvasBackground.BLACK,
    val canvasBackgroundColorArgb: Long = Project.DEFAULT_CANVAS_COLOR_ARGB,
    val textClips: List<TemplateTextClip> = emptyList(),
    val soundReactiveEnabled: Boolean = false,
    val captionStyleJson: String? = null,
    val variables: List<TemplateVariable> = emptyList(),
    val newsOverlays: List<NewsOverlayItem> = emptyList(),
    val beatMarkers: List<BeatMarker> = emptyList(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}
