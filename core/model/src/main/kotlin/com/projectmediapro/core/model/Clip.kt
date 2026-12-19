package com.projectmediapro.core.model

import kotlinx.serialization.Serializable

@Serializable
data class Clip(
    val id: String,
    val mediaUri: String,
    val startTimeMs: Long,
    val durationMs: Long,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val playbackSpeed: Float = DEFAULT_PLAYBACK_SPEED,
    val volume: Float = 1.0f,
    val sourceDurationMs: Long = 0L,
    val overlayCenterX: Float = DEFAULT_OVERLAY_CENTER_X,
    val overlayCenterY: Float = DEFAULT_OVERLAY_CENTER_Y,
    val overlayWidthFraction: Float = DEFAULT_OVERLAY_WIDTH_FRACTION,
    val textContent: String = "",
    val textStyle: TextOverlayStyle? = null,
    val visualEffects: ClipVisualEffects? = null,
    val rotationDegrees: Int = 0,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val crop: ClipCrop? = null,
    val isStillImage: Boolean = false,
    val keyframes: List<OverlayKeyframe> = emptyList(),
    val audioBoost: Float = DEFAULT_AUDIO_BOOST,
    val audioFadeInMs: Long = 0L,
    val audioFadeOutMs: Long = 0L,
    val speedRamp: SpeedRampPreset = SpeedRampPreset.NONE,
    val overlayStyle: OverlayVisualStyle? = null,
    val audioEnhance: AudioEnhanceConfig? = null,
    val muted: Boolean = false,
    val volumeBeforeMute: Float = 1.0f,
    val isVideo: Boolean = false,
    val chromaKey: ChromaKeyConfig = ChromaKeyConfig(),
    val animation: ClipAnimationConfig? = null,
    val mask: ClipMaskStack? = null,
    val displayName: String = "",
    val morphShape: MorphShapeConfig? = null,
    val preservePitch: Boolean = true,
    val brushStroke: BrushStrokeConfig? = null,
) {
    val hasActiveTransform: Boolean get() = (rotationDegrees % 360) != 0 || flipHorizontal || flipVertical
    val hasActiveAnimation: Boolean get() = animation != null && !animation.isIdentity
    val hasActiveMask: Boolean get() = mask != null && !mask.isIdentity
    val hasActiveCrop: Boolean get() = crop != null && !crop.sanitized().isIdentity
    val hasKeyframes: Boolean get() = keyframes.isNotEmpty()
    val hasCustomAudioMix: Boolean
        get() = muted || volume < 1.0f || audioBoost > DEFAULT_AUDIO_BOOST ||
            audioFadeInMs > 0L || audioFadeOutMs > 0L ||
            (!preservePitch && (kotlin.math.abs(playbackSpeed - DEFAULT_PLAYBACK_SPEED) > 0.001f || speedRamp != SpeedRampPreset.NONE)) ||
            (audioEnhance != null && !audioEnhance.isIdentity)
    val hasCustomOverlayStyle: Boolean get() = overlayStyle != null && !overlayStyle.sanitized().isIdentity
    val hasActiveChromaKey: Boolean get() = chromaKey.enabled
    val isMorphShape: Boolean get() = morphShape != null
    val isBrushStroke: Boolean get() = brushStroke != null
    val effectiveVolume: Float get() = if (muted) 0f else TimelineSanitizer.sanitizeVolume(volume)

    companion object {
        const val MIN_PLAYBACK_SPEED: Float = 0.1f
        const val MAX_PLAYBACK_SPEED: Float = 8.0f
        const val DEFAULT_PLAYBACK_SPEED: Float = 1.0f
        const val DEFAULT_AUDIO_BOOST: Float = 1.0f
        const val MAX_AUDIO_BOOST: Float = 4.0f
        const val MAX_AUDIO_FADE_MS: Long = 5_000L
        const val DEFAULT_OVERLAY_CENTER_X: Float = 0.8f
        const val DEFAULT_OVERLAY_CENTER_Y: Float = 0.2f
        const val DEFAULT_OVERLAY_WIDTH_FRACTION: Float = 0.3f
        const val MIN_OVERLAY_WIDTH_FRACTION: Float = 0.1f
        const val MAX_OVERLAY_WIDTH_FRACTION: Float = 1.0f
        const val DEFAULT_TEXT_CENTER_X: Float = 0.5f
        const val DEFAULT_TEXT_CENTER_Y: Float = 0.8f
        const val DEFAULT_TEXT_WIDTH_FRACTION: Float = 0.85f
    }
}
