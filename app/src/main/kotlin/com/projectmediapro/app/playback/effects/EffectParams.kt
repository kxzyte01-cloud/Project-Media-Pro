package com.projectmediapro.app.playback.effects

import com.projectmediapro.core.model.RainGlassPreset


/** Clean, timeless studio look names (app-wide naming rule — no gimmicks). */
enum class StudioLook { NONE, CINEMA, VINTAGE, NOIR, CYBER_NEON, MOODY, WARM, COOL, VIVID, MATTE }


/** Per-frame sound-reactive FX snapshot (flash / glitch / glow) fed by the beat evaluator. */
data class BeatFxSnapshot(
    val flashAlpha: Float = 0f,
    val glitchAmount: Float = 0f,
    val reactiveGlow: Float = 0f,
) {
    fun sanitized(): BeatFxSnapshot = BeatFxSnapshot(
        flashAlpha = clamp01(flashAlpha),
        glitchAmount = clamp01(glitchAmount),
        reactiveGlow = clamp01(reactiveGlow),
    )
}


/**
 * Immutable live-grade snapshot: ONE persistent shader consumes this via @Volatile — slider
 * drags never call setVideoEffects, so preview stays locked at 60 FPS and matches export 1:1.
 */
data class ColorGradeParams(
    val look: StudioLook = StudioLook.NONE,
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val warmth: Float = 0f,
    val motionBlurIntensity: Float = 0f,
    val motionBlurAngleDegrees: Float = 0f,
    val fadeScrimAlpha: Float = 0f,
    val fadeScrimWhite: Boolean = false,
) {
    fun sanitized(): ColorGradeParams = copy(
        brightness = clampSigned(brightness),
        contrast = clampSigned(contrast),
        saturation = clampSigned(saturation),
        warmth = clampSigned(warmth),
        motionBlurIntensity = clamp01(motionBlurIntensity),
        motionBlurAngleDegrees = if (motionBlurAngleDegrees.isFinite()) {
            ((motionBlurAngleDegrees % 360f) + 360f) % 360f
        } else {
            0f
        },
        fadeScrimAlpha = clamp01(fadeScrimAlpha),
    )


    val isIdentity: Boolean
        get() = look == StudioLook.NONE &&
            sanitized().let {
                it.brightness == 0f && it.contrast == 0f && it.saturation == 0f &&
                    it.warmth == 0f && it.motionBlurIntensity == 0f && it.fadeScrimAlpha == 0f
            }


    fun lookLift(): FloatArray = when (look) {
        StudioLook.NONE -> floatArrayOf(0f, 0f, 0f)
        StudioLook.CINEMA -> floatArrayOf(0.010f, 0.012f, 0.030f)
        StudioLook.VINTAGE -> floatArrayOf(0.045f, 0.030f, 0.010f)
        StudioLook.NOIR -> floatArrayOf(0.020f, 0.020f, 0.020f)
        StudioLook.CYBER_NEON -> floatArrayOf(0.015f, 0.000f, 0.045f)
        StudioLook.MOODY -> floatArrayOf(0.005f, 0.010f, 0.025f)
        StudioLook.WARM -> floatArrayOf(0.030f, 0.015f, 0.000f)
        StudioLook.COOL -> floatArrayOf(0.000f, 0.012f, 0.035f)
        StudioLook.VIVID -> floatArrayOf(0.005f, 0.005f, 0.005f)
        StudioLook.MATTE -> floatArrayOf(0.060f, 0.060f, 0.065f)
    }


    fun lookGain(): FloatArray = when (look) {
        StudioLook.NONE -> floatArrayOf(1f, 1f, 1f)
        StudioLook.CINEMA -> floatArrayOf(1.02f, 1.00f, 0.96f)
        StudioLook.VINTAGE -> floatArrayOf(1.06f, 0.98f, 0.86f)
        StudioLook.NOIR -> floatArrayOf(1.05f, 1.05f, 1.05f)
        StudioLook.CYBER_NEON -> floatArrayOf(0.98f, 1.02f, 1.12f)
        StudioLook.MOODY -> floatArrayOf(0.94f, 0.97f, 1.05f)
        StudioLook.WARM -> floatArrayOf(1.08f, 1.00f, 0.90f)
        StudioLook.COOL -> floatArrayOf(0.92f, 1.00f, 1.10f)
        StudioLook.VIVID -> floatArrayOf(1.04f, 1.04f, 1.04f)
        StudioLook.MATTE -> floatArrayOf(0.92f, 0.92f, 0.92f)
    }


    fun lookSaturation(): Float = when (look) {
        StudioLook.NONE -> 1f
        StudioLook.CINEMA -> 0.92f
        StudioLook.VINTAGE -> 0.80f
        StudioLook.NOIR -> 0f
        StudioLook.CYBER_NEON -> 1.25f
        StudioLook.MOODY -> 0.85f
        StudioLook.WARM -> 1.05f
        StudioLook.COOL -> 0.95f
        StudioLook.VIVID -> 1.35f
        StudioLook.MATTE -> 0.88f
    }


    fun lookContrast(): Float = when (look) {
        StudioLook.NOIR -> 1.22f
        StudioLook.CINEMA -> 1.10f
        StudioLook.MOODY -> 1.08f
        StudioLook.MATTE -> 0.88f
        StudioLook.VIVID -> 1.06f
        else -> 1f
    }
}


/** GPU chroma key snapshot; updated lock-free on the persistent per-player effect. */
data class ChromaKeyParams(
    val enabled: Boolean = false,
    val keyColorArgb: Int = STUDIO_GREEN,
    val similarity: Float = 0.40f,
    val smoothness: Float = 0.08f,
    val spillSuppression: Float = 0.50f,
) {
    fun sanitized(): ChromaKeyParams = copy(
        similarity = if (similarity.isFinite()) similarity.coerceIn(0.01f, 1f) else 0.40f,
        smoothness = if (smoothness.isFinite()) smoothness.coerceIn(0f, 0.5f) else 0.08f,
        spillSuppression = clamp01(spillSuppression),
    )


    fun keyRgb(): FloatArray {
        val r = ((keyColorArgb shr 16) and 0xFF) / 255f
        val g = ((keyColorArgb shr 8) and 0xFF) / 255f
        val b = (keyColorArgb and 0xFF) / 255f
        return floatArrayOf(r, g, b)
    }


    companion object {
        const val STUDIO_GREEN: Int = 0xFF00FF00.toInt()
        const val BROADCAST_BLUE: Int = 0xFF0000FF.toInt()
    }
}


enum class RainLayerOrder { BEHIND_LYRICS, OVER_LYRICS }


/** Clean 1-tap Raindrop Glass presets (Node-Video look, zero green-screen workarounds). */
// Uses canonical com.projectmediapro.core.model.RainGlassPreset (SOFT_MIST, MIDNIGHT_RAIN, HEAVY_STORM, CLEAR_DROPS)


/**
 * Immutable Raindrop-on-Glass snapshot. All animation is driven strictly from
 * presentationTimeUs (never wall clock) so scrubbing moves rain forward/backward deterministically
 * and preview matches the exported MP4 frame-for-frame.
 */
data class RainGlassParams(
    val enabled: Boolean = false,
    val density: Float = 0.6f,
    val dropSize: Float = 1.0f,
    val fallSpeed: Float = 1.0f,
    val refraction: Float = 0.7f,
    val fogBlur: Float = 0.5f,
    val gloss: Float = 0.7f,
    val layerOrder: RainLayerOrder = RainLayerOrder.BEHIND_LYRICS,
) {
    fun sanitized(): RainGlassParams = copy(
        density = clamp01(density),
        dropSize = if (dropSize.isFinite()) dropSize.coerceIn(0.5f, 2.0f) else 1f,
        fallSpeed = if (fallSpeed.isFinite()) fallSpeed.coerceIn(0f, 2.5f) else 1f,
        refraction = clamp01(refraction),
        fogBlur = clamp01(fogBlur),
        gloss = clamp01(gloss),
    )


    companion object {
        fun fromPreset(preset: RainGlassPreset): RainGlassParams = when (preset) {
            RainGlassPreset.SOFT_MIST -> RainGlassParams(
                enabled = true, density = 0.35f, dropSize = 0.8f, fallSpeed = 0.5f,
                refraction = 0.35f, fogBlur = 0.75f, gloss = 0.4f,
            )
            RainGlassPreset.MIDNIGHT_RAIN -> RainGlassParams(
                enabled = true, density = 0.6f, dropSize = 1.1f, fallSpeed = 1.0f,
                refraction = 0.7f, fogBlur = 0.5f, gloss = 0.75f,
            )
            RainGlassPreset.HEAVY_STORM -> RainGlassParams(
                enabled = true, density = 0.95f, dropSize = 1.35f, fallSpeed = 1.9f,
                refraction = 0.85f, fogBlur = 0.35f, gloss = 0.85f,
            )
            RainGlassPreset.CLEAR_DROPS -> RainGlassParams(
                enabled = true, density = 0.55f, dropSize = 1.2f, fallSpeed = 1.1f,
                refraction = 0.9f, fogBlur = 0f, gloss = 0.9f,
            )
        }
    }
}


/** Deterministic shader timebase helpers shared by preview and export. */
object RainGlassTimeline {
    private const val WRAP_US: Long = 3_600_000_000L // 1 h wrap keeps mediump float precision


    fun shaderTimeSeconds(presentationTimeUs: Long): Float {
        val wrapped = ((presentationTimeUs % WRAP_US) + WRAP_US) % WRAP_US
        return wrapped.toFloat() / 1_000_000f
    }
}


internal fun clamp01(value: Float): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else 0f


internal fun clampSigned(value: Float): Float =
    if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
