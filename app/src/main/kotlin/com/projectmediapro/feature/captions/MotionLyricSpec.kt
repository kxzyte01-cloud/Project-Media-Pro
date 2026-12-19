package com.projectmediapro.feature.captions

import android.graphics.Color
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Declarative v1 schema for user-importable 2D Motion Lyric Packs (`motion.json` inside a `.zip`
 * pack or standalone `.json` file). Designed for 100% scrub-deterministic, zero-allocation
 * native Android [android.graphics.Canvas] playback at 60 fps (minSdk 26, no WebView).
 */
@Serializable
data class MotionLyricSpec(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val id: String = "custom-motion-pack",
    val name: String = "Custom Motion Lyric",
    val description: String = "",
    /** Granularity of kinetic animation: "WORD", "CHAR", or "LINE". */
    val unit: String = "WORD",
    /** Horizontal block alignment: "LEFT", "CENTER", or "RIGHT". */
    val alignment: String = "LEFT",
    val leftMargin: Float = 0.10f,
    val rightMargin: Float = 0.08f,
    val bottomY: Float = 0.82f,
    val maxLines: Int = 3,
    val balancedWrap: Boolean = true,
    val uppercase: Boolean = false,
    /** Number of previous lines rendered faded above the active block (0..3). */
    val contextLinesBefore: Int = 0,
    /** Built-in family: "SERIF", "SANS", "MONO", or "CONDENSED". */
    val fontFamily: String = "SERIF",
    /** Optional relative path inside the pack ZIP, e.g. "fonts/display.ttf". */
    val bundledFont: String? = null,
    val boldActive: Boolean = true,
    val boldSpoken: Boolean = true,
    val baseSizeU: Float = 34f,
    val letterSpacingEm: Float = 0.012f,
    val lineHeightMul: Float = 1.14f,
    val palette: MotionPaletteSpec = MotionPaletteSpec(),
    val reveal: MotionRevealSpec = MotionRevealSpec(),
    val loop: MotionLoopSpec = MotionLoopSpec(),
    val exit: MotionExitSpec = MotionExitSpec(),
    val fx: MotionFxSpec = MotionFxSpec(),
    val path: MotionPathSpec = MotionPathSpec(),
    val primitives: List<MotionPrimitiveSpec> = emptyList(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}

@Serializable
data class MotionPaletteSpec(
    val upcomingHex: String = "#9FB3C8",
    val activeHex: String = "#FFF6E5",
    val spokenHex: String = "#FFF6E5",
    val accentHex: String = "#FFB443",
    val secondaryAccentHex: String = "#E84838",
    val shadowHex: String = "#050A14",
    val upcomingAlpha: Float = 0.34f,
    val spokenAlpha: Float = 0.94f,
    val beatLift: Float = 0.28f,
)

@Serializable
data class MotionRevealSpec(
    /**
     * Reveal choreography (In phase):
     * "FLASH_SNAP", "KARAOKE_WIPE", "REDACT_SLIDE", "MATTE_WINDOW",
     * "TYPEWRITER", "WAVE_POP", "SPLIT_FLAP", "SLIDE_UP", "FADE",
     * "SPOTLIGHT_SWEEP", "SLOT_ROLL", or "SQUASH_STRETCH".
     */
    val mode: String = "FLASH_SNAP",
    val flashStart: Float = 0.18f,
    val flashEnd: Float = 0.28f,
    val popScale: Float = 0.045f,
    val beatScale: Float = 0.012f,
    val slideXU: Float = 0f,
    val slideYU: Float = 0f,
    val waveAmpU: Float = 0f,
    val waveFreq: Float = 3.5f,
    val tiltDeg: Float = 0f,
    /** Easing curve: "CUBIC", "QUART", "EXPO", "SMOOTHSTEP", "DAMPED", "SPRING", or "BACK_OUT". */
    val easing: String = "CUBIC",
    /** Damped spring stiffness when easing == "SPRING" (20..600). */
    val springStiffness: Float = 180f,
    /** Damped spring damping when easing == "SPRING" (2..60). */
    val springDamping: Float = 14f,
    /** Overshoot factor when easing == "BACK_OUT" (0.5..4.0). */
    val backOvershoot: Float = 1.70158f,
)

@Serializable
data class MotionLoopSpec(
    /**
     * Continuous mid-phase loop animation while active/held (Loop phase):
     * "NONE", "FLOAT", "PULSE", "HEARTBEAT", "SWAY", "BOUNCE",
     * "GLOW_BREATHE", "SHIMMER", or "JITTER".
     */
    val mode: String = MODE_NONE,
    /** Loop oscillation speed in cycles per second (0.2..6.0). */
    val speedHz: Float = 1.2f,
    /** Spatial/scale amplitude multiplier (0..2.0; 1.0 = calibrated default). */
    val intensity: Float = 1.0f,
    /** Apply loop only to the active word ("ACTIVE") or all revealed words ("ALL"). */
    val scope: String = SCOPE_ACTIVE,
    /** Beat-reactive boost added to loop amplitude (0..1.5). */
    val beatBoost: Float = 0.25f,
) {
    companion object {
        const val MODE_NONE = "NONE"
        const val MODE_FLOAT = "FLOAT"
        const val MODE_PULSE = "PULSE"
        const val MODE_HEARTBEAT = "HEARTBEAT"
        const val MODE_SWAY = "SWAY"
        const val MODE_BOUNCE = "BOUNCE"
        const val MODE_GLOW_BREATHE = "GLOW_BREATHE"
        const val MODE_SHIMMER = "SHIMMER"
        const val MODE_JITTER = "JITTER"

        const val SCOPE_ACTIVE = "ACTIVE"
        const val SCOPE_ALL = "ALL"
    }
}

@Serializable
data class MotionExitSpec(
    /**
     * Exit choreography (Out phase):
     * "CAMERA_PAN_LEFT", "CAMERA_PAN_RIGHT", "SLIDE_DOWN", "SLIDE_UP",
     * "ZOOM_OUT", "ZOOM_BURST", "SCATTER_UP", "DROP_SPRING", "WIPE_OUT", or "FADE".
     */
    val mode: String = "CAMERA_PAN_LEFT",
    val panDistanceFraction: Float = 0.22f,
    val echoCount: Int = 5,
    val echoAlpha: Float = 0.30f,
    val echoColorFromHex: String = "#FFB443",
    val echoColorToHex: String = "#E84838",
)

@Serializable
data class MotionFxSpec(
    /** Shutter-drag / motion-echo ghost trail count (0..12). */
    val ghostCount: Int = 0,
    val ghostHeadTravel: Float = 0.52f,
    val ghostStreakSpread: Float = 0.88f,
    val ghostJitterU: Float = 1.4f,
    val ghostScaleDecay: Float = 0.08f,
    val ghostAlpha: Float = 0.46f,
    val ghostColorFromHex: String = "#FFB443",
    val ghostColorToHex: String = "#E84838",
    /** Chromatic RGB split offset in `u` units (0 = off). */
    val rgbSplitU: Float = 0f,
    val rgbBeatScale: Float = 1.0f,
    /** Beat + flash reactive radial halo and anamorphic vertical streak behind active unit. */
    val radialBloomAlpha: Float = 0f,
    val linearFlareAlpha: Float = 0f,
    val linearFlareWidthU: Float = 1.4f,
    /** CRT scanline overlay (0 alpha = off). */
    val scanlineSpacingU: Float = 4f,
    val scanlineAlpha: Float = 0f,
    /** Pre-baked procedural film grain overlay (0 alpha = off). */
    val grainAlpha: Float = 0f,
    val grainWarm: Boolean = true,
    /** Pre-baked procedural grunge crack/dust erosion (0 alpha = off). */
    val grungeAlpha: Float = 0f,
    /** Optical drop shadow behind active/spoken text. */
    val dropShadowAlpha: Float = 0.52f,
    val dropShadowOffsetU: Float = 1.4f,
    val hardShadow: Boolean = false,
    /** Text outline/stroke width in `u` units (0 = off; drawn behind fill with round joins). */
    val strokeWidthU: Float = 0f,
    val strokeColorHex: String = "#050A14",
    /**
     * Animate-on-twos frame quantization in fps (e.g. 12 or 15 for hand-drawn / stop-motion /
     * scratch-film / risograph looks; 0 = smooth 60 fps). Camera pan and bloom stay smooth.
     */
    val stepFps: Float = 0f,
    /** Seeded hand-drawn line-boil tremble amplitude in `u` units (0 = off). */
    val boilU: Float = 0f,
    /** Brief beat/onset exposure flash hit behind active captions (0 = off, 0..0.85). */
    val flashCutAlpha: Float = 0f,
    /** Beam half-width fraction for SPOTLIGHT_SWEEP reveal (0.10..0.70). */
    val spotlightWidthFraction: Float = 0.28f,
    /** Optional relative path inside pack ZIP, e.g. "textures/paper.png". */
    val bundledTexture: String? = null,
    val bundledTextureAlpha: Float = 0.22f,
)

@Serializable
data class MotionPathSpec(
    /** Baseline curve mode: "NONE", "ARC_UP", "ARC_DOWN", "WAVE", or "S_CURVE". */
    val mode: String = MotionLyricPathMath.MODE_NONE,
    /** Curve bend intensity (0..1; 0 = flat). */
    val curvature: Float = 0.45f,
    /** Wave cycles across the line when mode == "WAVE" (0.5..4.0). */
    val waveCycles: Float = 1.25f,
    /** Animated wave drift speed in cycles/sec when mode == "WAVE" (0 = static). */
    val phaseSpeed: Float = 0f,
    /** Rotate words/glyphs to follow the curve tangent. */
    val followTangent: Boolean = true,
)

@Serializable
data class MotionPrimitiveSpec(
    /**
     * Graphic primitive type:
     * "SCRIM", "BACKDROP_PILL", "GRID", "LED_MATRIX", "WAVEFORM",
     * "PARTICLES", "STAMP", "DIVIDER_LINE", "REDACT_BAR",
     * "WORD_BURST", "WORD_RIPPLE", or "ACTIVE_WORD_PILL".
     */
    val type: String = "SCRIM",
    /** "BACK" (drawn behind text) or "FRONT" (drawn over text). */
    val layer: String = "BACK",
    val text: String = "",
    val colorHex: String = "#050A14",
    val secondaryColorHex: String = "#FFB443",
    val alpha: Float = 0.30f,
    val sizeU: Float = 7.5f,
    val spacingU: Float = 16f,
    val count: Int = 24,
    val yOffsetU: Float = 0f,
    val heightU: Float = 18f,
    val cornerRadiusU: Float = 6f,
    val beatReactive: Boolean = true,
)

object MotionLyricSpecCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    fun parse(rawJson: String): MotionLyricSpec {
        val decoded = json.decodeFromString(MotionLyricSpec.serializer(), rawJson)
        require(decoded.schemaVersion == MotionLyricSpec.CURRENT_SCHEMA_VERSION) {
            "Unsupported motion lyric schemaVersion: ${decoded.schemaVersion}"
        }
        return decoded
    }

    fun serialize(spec: MotionLyricSpec): String =
        json.encodeToString(MotionLyricSpec.serializer(), spec)

    fun parseColor(hex: String?, fallback: Int): Int {
        val clean = hex?.trim().orEmpty()
        if (clean.isEmpty()) return fallback
        return try {
            val normalized = if (clean.startsWith("#")) clean else "#$clean"
            Color.parseColor(normalized)
        } catch (_: IllegalArgumentException) {
            fallback
        }
    }
}
