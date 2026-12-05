package com.projectmediapro.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class VideoFilterPreset {
    NONE,
    VIVID,
    WARM,
    COOL,
    CINEMA,
    VINTAGE,
    BW,
    FADE_FILM,
    DREAMY_GLOW,
    RETRO_FILM,
    CYBER_NEON,
    NOIR_PUNCH,
    MISTY_MOSS,
    GOLDEN_SUNSET,
    CRIMSON_MOOD,
    MOODY,
    MATTE,
}

@Serializable
enum class ClipTransition {
    NONE,
    FADE_BLACK,
    FADE_WHITE,
    ZOOM_IN,
    ZOOM_OUT,
    WHIP_LEFT,
    WHIP_RIGHT,
    SLIDE_UP,
}

@Serializable
enum class RainGlassPreset {
    SOFT_MIST,
    MIDNIGHT_RAIN,
    HEAVY_STORM,
    CLEAR_DROPS,
}

@Serializable
enum class RainGlassLayer {
    BEHIND_LYRICS,
    OVER_LYRICS,
}

/**
 * Node-Video-style native GPU Raindrop Glass Refraction configuration.
 * All fields have schema-v1 safe defaults.
 */
@Serializable
data class RainGlassConfig(
    val enabled: Boolean = false,
    val preset: RainGlassPreset = RainGlassPreset.MIDNIGHT_RAIN,
    val density: Float = 0.62f,
    val dropSize: Float = 1.05f,
    val fallSpeed: Float = 0.85f,
    val refraction: Float = 0.80f,
    val fogBlur: Float = 0.45f,
    val gloss: Float = 0.95f,
    val layer: RainGlassLayer = RainGlassLayer.BEHIND_LYRICS,
) {
    val isIdentity: Boolean
        get() = !enabled

    fun sanitized(): RainGlassConfig = copy(
        density = cleanFinite(density, 0.62f).coerceIn(0f, 1f),
        dropSize = cleanFinite(dropSize, 1.05f).coerceIn(0.5f, 2.0f),
        fallSpeed = cleanFinite(fallSpeed, 0.85f).coerceIn(0f, 2.5f),
        refraction = cleanFinite(refraction, 0.80f).coerceIn(0f, 1.5f),
        fogBlur = cleanFinite(fogBlur, 0.45f).coerceIn(0f, 1f),
        gloss = cleanFinite(gloss, 0.95f).coerceIn(0f, 1.5f),
    )

    companion object {
        fun forPreset(
            preset: RainGlassPreset,
            enabled: Boolean = true,
            layer: RainGlassLayer = RainGlassLayer.BEHIND_LYRICS,
        ): RainGlassConfig = when (preset) {
            RainGlassPreset.SOFT_MIST -> RainGlassConfig(
                enabled = enabled,
                preset = preset,
                density = 0.35f,
                dropSize = 0.75f,
                fallSpeed = 0.45f,
                refraction = 0.45f,
                fogBlur = 0.65f,
                gloss = 0.55f,
                layer = layer,
            )
            RainGlassPreset.MIDNIGHT_RAIN -> RainGlassConfig(
                enabled = enabled,
                preset = preset,
                density = 0.62f,
                dropSize = 1.05f,
                fallSpeed = 0.85f,
                refraction = 0.80f,
                fogBlur = 0.45f,
                gloss = 0.95f,
                layer = layer,
            )
            RainGlassPreset.HEAVY_STORM -> RainGlassConfig(
                enabled = enabled,
                preset = preset,
                density = 0.92f,
                dropSize = 1.35f,
                fallSpeed = 1.45f,
                refraction = 1.00f,
                fogBlur = 0.55f,
                gloss = 1.15f,
                layer = layer,
            )
            RainGlassPreset.CLEAR_DROPS -> RainGlassConfig(
                enabled = enabled,
                preset = preset,
                density = 0.50f,
                dropSize = 1.10f,
                fallSpeed = 0.65f,
                refraction = 0.90f,
                fogBlur = 0.05f,
                gloss = 1.05f,
                layer = layer,
            )
        }

        private fun cleanFinite(value: Float, fallback: Float): Float =
            if (value.isNaN() || value.isInfinite()) fallback else value
    }
}

/** Directional / shutter motion blur configuration shared 1:1 between preview and export. */
@Serializable
data class MotionBlurConfig(
    val intensity: Float = 0f,
    val angleDegrees: Float = 0f,
    val adaptiveDirection: Boolean = true,
) {
    val isIdentity: Boolean
        get() = intensity <= 0.001f

    fun sanitized(): MotionBlurConfig {
        val safeIntensity = if (intensity.isNaN() || intensity.isInfinite()) 0f else intensity.coerceIn(0f, 1f)
        val safeAngle = if (angleDegrees.isNaN() || angleDegrees.isInfinite()) 0f else ((angleDegrees % 360f) + 360f) % 360f
        return copy(intensity = safeIntensity, angleDegrees = safeAngle)
    }
}

data class ClipTransitionTransform(
    val scale: Float = 1f,
    val translationXFraction: Float = 0f,
    val translationYFraction: Float = 0f,
    val scrimAlpha: Float = 0f,
    val scrimIsWhite: Boolean = false,
) {
    val isIdentity: Boolean
        get() = scale == 1f &&
            translationXFraction == 0f &&
            translationYFraction == 0f &&
            scrimAlpha <= 0.001f

    companion object {
        val IDENTITY = ClipTransitionTransform()
    }
}

data class FilterGradeSpec(
    val redScale: Float = 1f,
    val greenScale: Float = 1f,
    val blueScale: Float = 1f,
    val saturationDelta: Float = 0f,
    val contrastDelta: Float = 0f,
    val brightnessDelta: Float = 0f,
    val isGrayscale: Boolean = false,
    val isSepia: Boolean = false,
) {
    val hasRgbScale: Boolean
        get() = redScale != 1f || greenScale != 1f || blueScale != 1f

    companion object {
        const val SEPIA_RR = 0.393f
        const val SEPIA_RG = 0.769f
        const val SEPIA_RB = 0.189f
        const val SEPIA_GR = 0.349f
        const val SEPIA_GG = 0.686f
        const val SEPIA_GB = 0.168f
        const val SEPIA_BR = 0.272f
        const val SEPIA_BG = 0.534f
        const val SEPIA_BB = 0.131f
    }
}

fun VideoFilterPreset.gradeSpec(): FilterGradeSpec = when (this) {
    VideoFilterPreset.NONE -> FilterGradeSpec()
    VideoFilterPreset.VIVID -> FilterGradeSpec(saturationDelta = 32f, contrastDelta = 0.14f)
    VideoFilterPreset.WARM -> FilterGradeSpec(redScale = 1.12f, greenScale = 1.03f, blueScale = 0.88f, saturationDelta = 10f)
    VideoFilterPreset.COOL -> FilterGradeSpec(redScale = 0.88f, greenScale = 1.01f, blueScale = 1.14f, contrastDelta = 0.06f)
    VideoFilterPreset.CINEMA -> FilterGradeSpec(redScale = 1.06f, greenScale = 1.00f, blueScale = 0.92f, saturationDelta = -14f, contrastDelta = 0.20f)
    VideoFilterPreset.VINTAGE -> FilterGradeSpec(contrastDelta = -0.06f, isSepia = true)
    VideoFilterPreset.BW -> FilterGradeSpec(contrastDelta = 0.10f, isGrayscale = true)
    VideoFilterPreset.FADE_FILM, VideoFilterPreset.MATTE -> FilterGradeSpec(saturationDelta = -24f, contrastDelta = -0.14f, brightnessDelta = 0.06f)
    VideoFilterPreset.DREAMY_GLOW -> FilterGradeSpec(redScale = 1.08f, greenScale = 1.03f, blueScale = 1.06f, saturationDelta = 14f, contrastDelta = -0.10f, brightnessDelta = 0.10f)
    VideoFilterPreset.RETRO_FILM -> FilterGradeSpec(redScale = 1.10f, greenScale = 1.02f, blueScale = 0.84f, saturationDelta = -12f, contrastDelta = 0.12f, brightnessDelta = 0.03f)
    VideoFilterPreset.CYBER_NEON -> FilterGradeSpec(redScale = 1.12f, greenScale = 0.90f, blueScale = 1.22f, saturationDelta = 38f, contrastDelta = 0.22f)
    VideoFilterPreset.NOIR_PUNCH -> FilterGradeSpec(contrastDelta = 0.34f, brightnessDelta = -0.04f, isGrayscale = true)
    VideoFilterPreset.MISTY_MOSS, VideoFilterPreset.MOODY -> FilterGradeSpec(redScale = 0.88f, greenScale = 1.04f, blueScale = 0.96f, saturationDelta = -22f, contrastDelta = 0.10f, brightnessDelta = -0.04f)
    VideoFilterPreset.GOLDEN_SUNSET -> FilterGradeSpec(redScale = 1.14f, greenScale = 1.02f, blueScale = 0.84f, saturationDelta = 24f, contrastDelta = 0.08f, brightnessDelta = 0.03f)
    VideoFilterPreset.CRIMSON_MOOD -> FilterGradeSpec(redScale = 1.18f, greenScale = 0.84f, blueScale = 0.86f, saturationDelta = -18f, contrastDelta = 0.18f, brightnessDelta = -0.06f)
}

@Serializable
data class ClipVisualEffects(
    val filter: VideoFilterPreset = VideoFilterPreset.NONE,
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val warmth: Float = 0f,
    val exposure: Float = 0f,
    val vignette: Float = 0f,
    val transitionIn: ClipTransition = ClipTransition.NONE,
    val fadeInMs: Long = 0L,
    val transitionOut: ClipTransition = ClipTransition.NONE,
    val fadeOutMs: Long = 0L,
    val rainGlass: RainGlassConfig? = null,
    val motionBlur: MotionBlurConfig? = null,
) {
    val hasFades: Boolean
        get() = (transitionIn != ClipTransition.NONE && fadeInMs > 0L) ||
            (transitionOut != ClipTransition.NONE && fadeOutMs > 0L)

    val hasRainGlass: Boolean
        get() = rainGlass?.enabled == true

    val hasMotionBlur: Boolean
        get() = motionBlur != null && !motionBlur.sanitized().isIdentity

    val isIdentity: Boolean
        get() = filter == VideoFilterPreset.NONE &&
            brightness == 0f &&
            contrast == 0f &&
            saturation == 0f &&
            warmth == 0f &&
            exposure == 0f &&
            vignette == 0f &&
            !hasFades &&
            !hasRainGlass &&
            !hasMotionBlur

    fun warmthRgbScales(): Pair<Float, Float> {
        val safeWarmth = clampFloat(warmth, MIN_WARMTH, MAX_WARMTH)
        val redScale = (1f + safeWarmth * WARMTH_CHANNEL_FACTOR).coerceIn(0.5f, 1.5f)
        val blueScale = (1f - safeWarmth * WARMTH_CHANNEL_FACTOR).coerceIn(0.5f, 1.5f)
        return redScale to blueScale
    }

    fun sanitized(maxClipDurationMs: Long? = null): ClipVisualEffects {
        val maxFadeMs = if (maxClipDurationMs != null && maxClipDurationMs > 0L) {
            minOf(MAX_FADE_MS, maxClipDurationMs / 2L)
        } else {
            MAX_FADE_MS
        }
        val cleanInMs = if (transitionIn == ClipTransition.NONE) 0L else fadeInMs.coerceIn(0L, maxFadeMs)
        val cleanOutMs = if (transitionOut == ClipTransition.NONE) 0L else fadeOutMs.coerceIn(0L, maxFadeMs)
        val cleanRain = rainGlass?.sanitized()?.takeUnless { it.isIdentity }
        val cleanBlur = motionBlur?.sanitized()?.takeUnless { it.isIdentity }
        return copy(
            brightness = clampFloat(brightness, MIN_BRIGHTNESS, MAX_BRIGHTNESS),
            contrast = clampFloat(contrast, MIN_CONTRAST, MAX_CONTRAST),
            saturation = clampFloat(saturation, MIN_SATURATION, MAX_SATURATION),
            warmth = clampFloat(warmth, MIN_WARMTH, MAX_WARMTH),
            exposure = clampFloat(exposure, -1f, 1f),
            vignette = clampFloat(vignette, 0f, 1f),
            transitionIn = if (cleanInMs > 0L) transitionIn else ClipTransition.NONE,
            fadeInMs = cleanInMs,
            transitionOut = if (cleanOutMs > 0L) transitionOut else ClipTransition.NONE,
            fadeOutMs = cleanOutMs,
            rainGlass = cleanRain,
            motionBlur = cleanBlur,
        )
    }

    fun fadeOverlayAt(
        positionInClipMs: Long,
        clipDurationMs: Long,
    ): Pair<ClipTransition, Float>? {
        if (clipDurationMs <= 0L) return null
        val safe = sanitized(clipDurationMs)
        val posMs = positionInClipMs.coerceIn(0L, clipDurationMs)
        if (safe.transitionIn != ClipTransition.NONE && safe.fadeInMs > 0L && posMs < safe.fadeInMs) {
            val progress = (posMs.toFloat() / safe.fadeInMs.toFloat()).coerceIn(0f, 1f)
            return safe.transitionIn to (1f - progress)
        }
        if (safe.transitionOut != ClipTransition.NONE && safe.fadeOutMs > 0L) {
            val fadeOutStartMs = clipDurationMs - safe.fadeOutMs
            if (posMs >= fadeOutStartMs) {
                val progress = ((posMs - fadeOutStartMs).toFloat() / safe.fadeOutMs.toFloat()).coerceIn(0f, 1f)
                return safe.transitionOut to progress
            }
        }
        return null
    }

    fun transitionTransformAt(
        positionInClipMs: Long,
        clipDurationMs: Long,
    ): ClipTransitionTransform {
        if (clipDurationMs <= 0L) return ClipTransitionTransform.IDENTITY
        val safe = sanitized(clipDurationMs)
        val posMs = positionInClipMs.coerceIn(0L, clipDurationMs)
        if (safe.transitionIn != ClipTransition.NONE && safe.fadeInMs > 0L && posMs < safe.fadeInMs) {
            val raw = (1f - posMs.toFloat() / safe.fadeInMs.toFloat()).coerceIn(0f, 1f)
            return evalTransitionTransform(safe.transitionIn, raw, isExiting = false)
        }
        if (safe.transitionOut != ClipTransition.NONE && safe.fadeOutMs > 0L) {
            val outStart = clipDurationMs - safe.fadeOutMs
            if (posMs >= outStart) {
                val raw = ((posMs - outStart).toFloat() / safe.fadeOutMs.toFloat()).coerceIn(0f, 1f)
                return evalTransitionTransform(safe.transitionOut, raw, isExiting = true)
            }
        }
        return ClipTransitionTransform.IDENTITY
    }

    private fun evalTransitionTransform(
        transition: ClipTransition,
        rawAmount: Float,
        isExiting: Boolean,
    ): ClipTransitionTransform {
        val eased = MotionCurves.smoothstep(rawAmount)
        val dir = if (isExiting) -1f else 1f
        return when (transition) {
            ClipTransition.NONE -> ClipTransitionTransform.IDENTITY
            ClipTransition.FADE_BLACK -> ClipTransitionTransform(scrimAlpha = eased, scrimIsWhite = false)
            ClipTransition.FADE_WHITE -> ClipTransitionTransform(scrimAlpha = eased, scrimIsWhite = true)
            ClipTransition.ZOOM_IN -> ClipTransitionTransform(
                scale = 1f + 0.36f * eased,
                scrimAlpha = (eased * 0.45f).coerceIn(0f, 0.5f),
            )
            ClipTransition.ZOOM_OUT -> ClipTransitionTransform(
                scale = (1f - 0.24f * eased).coerceAtLeast(0.72f),
                scrimAlpha = (eased * 0.50f).coerceIn(0f, 0.55f),
            )
            ClipTransition.WHIP_LEFT -> ClipTransitionTransform(
                scale = 1f + 0.14f * eased,
                translationXFraction = -0.35f * eased * dir,
                scrimAlpha = (eased * 0.35f).coerceIn(0f, 0.4f),
            )
            ClipTransition.WHIP_RIGHT -> ClipTransitionTransform(
                scale = 1f + 0.14f * eased,
                translationXFraction = 0.35f * eased * dir,
                scrimAlpha = (eased * 0.35f).coerceIn(0f, 0.4f),
            )
            ClipTransition.SLIDE_UP -> ClipTransitionTransform(
                scale = 1f + 0.10f * eased,
                translationYFraction = -0.32f * eased * dir,
                scrimAlpha = (eased * 0.35f).coerceIn(0f, 0.4f),
            )
        }
    }

    companion object {
        const val MIN_BRIGHTNESS: Float = -0.5f
        const val MAX_BRIGHTNESS: Float = 0.5f
        const val MIN_CONTRAST: Float = -0.5f
        const val MAX_CONTRAST: Float = 0.5f
        const val MIN_SATURATION: Float = -100f
        const val MAX_SATURATION: Float = 100f
        const val MIN_WARMTH: Float = -0.5f
        const val MAX_WARMTH: Float = 0.5f
        const val WARMTH_CHANNEL_FACTOR: Float = 0.30f

        const val MIN_FADE_MS: Long = 100L
        const val DEFAULT_FADE_MS: Long = 600L
        const val MAX_FADE_MS: Long = 3_000L

        private fun clampFloat(value: Float, min: Float, max: Float): Float =
            if (value.isNaN() || value.isInfinite()) 0f else value.coerceIn(min, max)
    }
}
