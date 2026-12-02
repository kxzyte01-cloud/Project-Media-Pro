package com.projectmediapro.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class TrackType {
    VIDEO,
    AUDIO,
    OVERLAY,
    TEXT,
}

/** Semantic lane for multi-track positioned audio. */
@Serializable
enum class AudioLane {
    MUSIC,
    VOICEOVER,
    SFX,
    EXTRACTED,
}

@Serializable
data class Track(
    val id: String,
    val type: TrackType,
    val clips: List<Clip> = emptyList(),
    val audioLane: AudioLane = AudioLane.MUSIC,
)
