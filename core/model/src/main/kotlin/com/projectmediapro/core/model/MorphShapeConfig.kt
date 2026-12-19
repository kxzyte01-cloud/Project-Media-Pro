package com.projectmediapro.core.model

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Curated polygonal and organic sticker/badge silhouettes backed by AndroidX `graphics-shapes`
 * (`RoundedPolygon` + `Morph`) at render time.
 */
@Serializable
enum class MorphShapePreset(val displayLabel: String) {
    CIRCLE("Circle"),
    SQUIRCLE("Squircle"),
    PILL("Pill"),
    TRIANGLE("Triangle"),
    DIAMOND("Diamond"),
    HEXAGON("Hexagon"),
    STAR_4("4-Pt Spark"),
    STAR_5("5-Pt Star"),
    SCALLOP("Scallop"),
    SUNBURST("Sunburst"),
    CLOVER("Clover"),
    HEART("Heart"),
}

/**
 * How a morphing vector shape advances between [MorphShapeConfig.startShape] and
 * [MorphShapeConfig.endShape] over the clip's timeline duration.
 */
@Serializable
enum class MorphMotionMode(val displayLabel: String) {
    PING_PONG("Ping-Pong"),
    ONCE("Once"),
    STATIC("Static"),
}

/**
 * Easing curve applied to the raw morph progress before feeding `Morph.toPath(progress)`.
 * All curves guarantee outputs strictly within `[0f, 1f]` so AndroidX `Morph` never receives
 * out-of-bounds progress values.
 */
@Serializable
enum class MorphEasing(val displayLabel: String) {
    SMOOTH("Smooth"),
    SPRING("Spring"),
    LINEAR("Linear"),
}

@Serializable
data class MorphShapeConfig(
    val startShape: MorphShapePreset = MorphShapePreset.SCALLOP,
    val endShape: MorphShapePreset = MorphShapePreset.CIRCLE,
    val motionMode: MorphMotionMode = MorphMotionMode.PING_PONG,
    val easing: MorphEasing = MorphEasing.SMOOTH,
    val staticProgress: Float = DEFAULT_STATIC_PROGRESS,
    val cycleDurationMs: Long = DEFAULT_CYCLE_DURATION_MS,
    val spinDegreesPerSec: Float = 0f,
    val fillColorArgb: Long = DEFAULT_FILL_COLOR_ARGB,
    val gradientEndColorArgb: Long? = DEFAULT_GRADIENT_END_COLOR_ARGB,
    val strokeColorArgb: Long = DEFAULT_STROKE_COLOR_ARGB,
    val strokeWidthFraction: Float = DEFAULT_STROKE_WIDTH_FRACTION,
    val labelText: String = "",
    val labelColorArgb: Long = DEFAULT_LABEL_COLOR_ARGB,
    val shadowEnabled: Boolean = true,
) {
    fun sanitized(): MorphShapeConfig {
        val cleanStatic = sanitizeFinite(staticProgress, DEFAULT_STATIC_PROGRESS).coerceIn(0f, 1f)
        val cleanCycle = cycleDurationMs.coerceIn(MIN_CYCLE_DURATION_MS, MAX_CYCLE_DURATION_MS)
        val cleanSpin = sanitizeFinite(spinDegreesPerSec, 0f).coerceIn(-MAX_SPIN_DEG_PER_SEC, MAX_SPIN_DEG_PER_SEC)
        val cleanStroke = sanitizeFinite(strokeWidthFraction, DEFAULT_STROKE_WIDTH_FRACTION)
            .coerceIn(0f, MAX_STROKE_WIDTH_FRACTION)
        val cleanLabel = labelText.replace('\n', ' ').trim().take(MAX_LABEL_LENGTH)
        return copy(
            staticProgress = cleanStatic,
            cycleDurationMs = cleanCycle,
            spinDegreesPerSec = if (abs(cleanSpin) < 0.05f) 0f else cleanSpin,
            fillColorArgb = normalizeOpaqueColor(fillColorArgb, DEFAULT_FILL_COLOR_ARGB),
            gradientEndColorArgb = gradientEndColorArgb?.let { normalizeOpaqueColor(it, DEFAULT_GRADIENT_END_COLOR_ARGB) },
            strokeColorArgb = normalizeOpaqueColor(strokeColorArgb, DEFAULT_STROKE_COLOR_ARGB),
            strokeWidthFraction = if (cleanStroke < 0.001f) 0f else cleanStroke,
            labelText = cleanLabel,
            labelColorArgb = normalizeOpaqueColor(labelColorArgb, DEFAULT_LABEL_COLOR_ARGB),
        )
    }

    fun defaultDisplayName(): String {
        val cleanLabel = labelText.replace('\n', ' ').trim()
        return if (cleanLabel.isNotEmpty()) {
            cleanLabel.take(MAX_LABEL_LENGTH)
        } else if (startShape == endShape) {
            startShape.displayLabel
        } else {
            "${startShape.displayLabel} → ${endShape.displayLabel}"
        }
    }

    companion object {
        const val DEFAULT_STATIC_PROGRESS: Float = 0.5f
        const val MIN_CYCLE_DURATION_MS: Long = 300L
        const val MAX_CYCLE_DURATION_MS: Long = 10_000L
        const val DEFAULT_CYCLE_DURATION_MS: Long = 1_600L
        const val MAX_SPIN_DEG_PER_SEC: Float = 180f
        const val DEFAULT_STROKE_WIDTH_FRACTION: Float = 0.04f
        const val MAX_STROKE_WIDTH_FRACTION: Float = 0.15f
        const val MAX_LABEL_LENGTH: Int = 24
        const val DEFAULT_FILL_COLOR_ARGB: Long = 0xFF38BDF8L
        const val DEFAULT_GRADIENT_END_COLOR_ARGB: Long = 0xFF818CF8L
        const val DEFAULT_STROKE_COLOR_ARGB: Long = 0xFFFFFFFFL
        const val DEFAULT_LABEL_COLOR_ARGB: Long = 0xFFFFFFFFL

        val FILL_SWATCHES: List<Long> = listOf(
            0xFF38BDF8L, // Cyan
            0xFF818CF8L, // Indigo
            0xFFF472B6L, // Rose
            0xFFFB7185L, // Coral
            0xFFFBBF24L, // Amber
            0xFF34D399L, // Emerald
            0xFFA78BFAL, // Violet
            0xFF111827L, // Charcoal
            0xFFFFFFFFL, // White
        )

        val STROKE_SWATCHES: List<Long> = listOf(
            0xFFFFFFFFL,
            0xFF0B0F17L,
            0xFF38BDF8L,
            0xFFFBBF24L,
            0xFFFB7185L,
            0xFF34D399L,
        )

        private fun sanitizeFinite(value: Float, fallback: Float): Float =
            if (value.isFinite()) value else fallback

        private fun normalizeOpaqueColor(argb: Long, fallback: Long): Long {
            val masked = argb and 0xFFFFFFFFL
            if (masked == 0L) return fallback
            return if ((masked ushr 24) == 0L) masked or 0xFF000000L else masked
        }
    }
}

data class MorphShapeFrame(
    val progress: Float,
    val rotationDegrees: Float,
)

/**
 * Pure-Kotlin deterministic evaluator for morphing vector shapes.
 * Shared identically by Compose preview and Media3 export so every frame matches 1:1.
 */
object MorphShapeEvaluator {

    fun evaluate(
        config: MorphShapeConfig,
        elapsedMs: Long,
        durationMs: Long,
    ): MorphShapeFrame {
        val clean = config.sanitized()
        val safeElapsed = elapsedMs.coerceAtLeast(0L)
        val rawT = when (clean.motionMode) {
            MorphMotionMode.STATIC -> clean.staticProgress
            MorphMotionMode.ONCE -> {
                val span = if (durationMs > 0L) {
                    minOf(clean.cycleDurationMs, durationMs).coerceAtLeast(1L)
                } else {
                    clean.cycleDurationMs
                }
                (safeElapsed.toFloat() / span.toFloat()).coerceIn(0f, 1f)
            }
            MorphMotionMode.PING_PONG -> {
                val halfCycle = clean.cycleDurationMs.coerceAtLeast(1L)
                val fullCycle = halfCycle * 2L
                val phaseMs = safeElapsed % fullCycle
                if (phaseMs <= halfCycle) {
                    phaseMs.toFloat() / halfCycle.toFloat()
                } else {
                    1f - ((phaseMs - halfCycle).toFloat() / halfCycle.toFloat())
                }
            }
        }
        val eased = applyEasing(rawT.coerceIn(0f, 1f), clean.easing).coerceIn(0f, 1f)
        val spin = if (clean.spinDegreesPerSec == 0f) {
            0f
        } else {
            ((clean.spinDegreesPerSec * (safeElapsed / 1000.0)) % 360.0).toFloat()
        }
        return MorphShapeFrame(progress = eased, rotationDegrees = spin)
    }

    fun applyEasing(t: Float, easing: MorphEasing): Float {
        val clamped = t.coerceIn(0f, 1f)
        return when (easing) {
            MorphEasing.LINEAR -> clamped
            MorphEasing.SMOOTH -> ((1.0 - cos(clamped * PI)) * 0.5).toFloat().coerceIn(0f, 1f)
            MorphEasing.SPRING -> {
                if (clamped <= 0f) return 0f
                if (clamped >= 1f) return 1f
                // Critically-damped smooth spring curve (1 - e^-6t * (cos(8t) + 0.75*sin(8t)))
                // clamped strictly to [0, 1] because androidx.graphics.shapes.Morph expects [0, 1].
                val decay = exp(-6.0 * clamped)
                val wave = cos(8.0 * clamped) + 0.75 * sin(8.0 * clamped)
                (1.0 - decay * wave).toFloat().coerceIn(0f, 1f)
            }
        }
    }
}

data class MorphShapeTemplate(
    val id: String,
    val title: String,
    val config: MorphShapeConfig,
)

object MorphShapePresets {
    val ALL: List<MorphShapeTemplate> = listOf(
        MorphShapeTemplate(
            id = "badge_pulse",
            title = "Badge Pulse",
            config = MorphShapeConfig(
                startShape = MorphShapePreset.SCALLOP,
                endShape = MorphShapePreset.CIRCLE,
                motionMode = MorphMotionMode.PING_PONG,
                easing = MorphEasing.SMOOTH,
                cycleDurationMs = 1_600L,
                spinDegreesPerSec = 18f,
                fillColorArgb = 0xFF38BDF8L,
                gradientEndColorArgb = 0xFF818CF8L,
                strokeColorArgb = 0xFFFFFFFFL,
                strokeWidthFraction = 0.045f,
                labelText = "NEW",
                labelColorArgb = 0xFFFFFFFFL,
                shadowEnabled = true,
            ),
        ),
        MorphShapeTemplate(
            id = "sparkle_pop",
            title = "Sparkle Pop",
            config = MorphShapeConfig(
                startShape = MorphShapePreset.STAR_4,
                endShape = MorphShapePreset.STAR_5,
                motionMode = MorphMotionMode.PING_PONG,
                easing = MorphEasing.SPRING,
                cycleDurationMs = 1_200L,
                spinDegreesPerSec = 24f,
                fillColorArgb = 0xFFFBBF24L,
                gradientEndColorArgb = 0xFFFB7185L,
                strokeColorArgb = 0xFFFFFFFFL,
                strokeWidthFraction = 0.035f,
                labelText = "",
                shadowEnabled = true,
            ),
        ),
        MorphShapeTemplate(
            id = "heart_beat",
            title = "Heart Beat",
            config = MorphShapeConfig(
                startShape = MorphShapePreset.HEART,
                endShape = MorphShapePreset.CIRCLE,
                motionMode = MorphMotionMode.PING_PONG,
                easing = MorphEasing.SPRING,
                cycleDurationMs = 1_100L,
                spinDegreesPerSec = 0f,
                fillColorArgb = 0xFFFB7185L,
                gradientEndColorArgb = 0xFFF472B6L,
                strokeColorArgb = 0xFFFFFFFFL,
                strokeWidthFraction = 0.04f,
                labelText = "",
                shadowEnabled = true,
            ),
        ),
        MorphShapeTemplate(
            id = "sunburst_promo",
            title = "Live Burst",
            config = MorphShapeConfig(
                startShape = MorphShapePreset.SUNBURST,
                endShape = MorphShapePreset.HEXAGON,
                motionMode = MorphMotionMode.PING_PONG,
                easing = MorphEasing.SMOOTH,
                cycleDurationMs = 1_800L,
                spinDegreesPerSec = 15f,
                fillColorArgb = 0xFFEF4444L,
                gradientEndColorArgb = 0xFFF97316L,
                strokeColorArgb = 0xFFFFFFFFL,
                strokeWidthFraction = 0.045f,
                labelText = "LIVE",
                labelColorArgb = 0xFFFFFFFFL,
                shadowEnabled = true,
            ),
        ),
        MorphShapeTemplate(
            id = "pill_tag",
            title = "Pill Tag",
            config = MorphShapeConfig(
                startShape = MorphShapePreset.PILL,
                endShape = MorphShapePreset.SQUIRCLE,
                motionMode = MorphMotionMode.PING_PONG,
                easing = MorphEasing.SMOOTH,
                cycleDurationMs = 2_000L,
                spinDegreesPerSec = 0f,
                fillColorArgb = 0xFF34D399L,
                gradientEndColorArgb = 0xFF06B6D4L,
                strokeColorArgb = 0xFFFFFFFFL,
                strokeWidthFraction = 0.04f,
                labelText = "PRO",
                labelColorArgb = 0xFF0B0F17L,
                shadowEnabled = true,
            ),
        ),
        MorphShapeTemplate(
            id = "clover_spin",
            title = "Clover Spin",
            config = MorphShapeConfig(
                startShape = MorphShapePreset.CLOVER,
                endShape = MorphShapePreset.DIAMOND,
                motionMode = MorphMotionMode.PING_PONG,
                easing = MorphEasing.SMOOTH,
                cycleDurationMs = 1_500L,
                spinDegreesPerSec = 36f,
                fillColorArgb = 0xFFA78BFAL,
                gradientEndColorArgb = 0xFF38BDF8L,
                strokeColorArgb = 0xFFFFFFFFL,
                strokeWidthFraction = 0.035f,
                labelText = "",
                shadowEnabled = true,
            ),
        ),
    )
}
