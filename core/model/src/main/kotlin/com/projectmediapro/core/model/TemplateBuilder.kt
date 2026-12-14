package com.projectmediapro.core.model

fun Template.introSlot(): Slot? = slots.firstOrNull { it.role == SlotRole.INTRO }
fun Template.mainVideoSlots(): List<Slot> = slots.filter { it.role == SlotRole.MAIN_VIDEO }
fun Template.outroSlot(): Slot? = slots.firstOrNull { it.role == SlotRole.OUTRO }
fun Template.overlaySlots(): List<Slot> = slots.filter { it.role == SlotRole.OVERLAY }
fun Template.audioSlots(): List<Slot> = slots.filter { it.role == SlotRole.AUDIO }

object TemplateBuilder {
    const val DEFAULT_OVERLAY_DURATION_MS: Long = TimelineSanitizer.DEFAULT_OVERLAY_DURATION_MS

    fun createDefaultSlots(introId: String, mainVideoId: String, outroId: String, introLabel: String = "Intro", videoLabel: String = "Video 1", outroLabel: String = "Outro"): List<Slot> = listOf(
        Slot(id = introId, label = introLabel, requiredType = TrackType.VIDEO, role = SlotRole.INTRO, isReplaceable = false),
        Slot(id = mainVideoId, label = videoLabel, requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true),
        Slot(id = outroId, label = outroLabel, requiredType = TrackType.VIDEO, role = SlotRole.OUTRO, isReplaceable = false),
    )
}
