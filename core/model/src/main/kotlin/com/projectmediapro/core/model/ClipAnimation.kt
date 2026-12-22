package com.projectmediapro.core.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.serialization.Serializable

/** Entry motion preset applied over [ClipAnimationConfig.inDurationMs] at the start of a clip. */
@Serializable
enum class ClipInAnimation {
    NONE,
    FADE_IN,
    POP_IN,
    SLIDE_UP,
    SLIDE_LEFT,
    ZOOM_IN,
    SWING_IN,
    SPRING_POP,
    ELASTIC_DROP,
    WHIP_SPRING,
}

/** Exit motion preset applied over [ClipAnimationConfig.outDurationMs] at the end of a clip. */
@Serializable
enum class ClipOutAnimation {
    NONE,
    FADE_OUT,
    POP_OUT,
    SLIDE_DOWN,
    SLIDE_RIGHT,
    ZOOM_OUT,
    SWING_OUT,
    SPRING_OUT,
    ELASTIC_DROP_OUT,
    WHIP_SPRING_OUT,
}

/** Continuous loop motion preset applied across the full clip duration. */
@Serializable
enum class ClipLoopAnimation {
    NONE,
    FLOAT,
    PULSE,
    SWAY,
    SHAKE,
    BOUNCE,
    KEN_BURNS,
    HEARTBEAT,
    ORBIT,
}

/**
 * Unified In / Out / Loop clip animation configuration shared 1:1 across
 * VIDEO, OVERLAY, and TEXT tracks in both live preview and exported MP4.
 * All fields carry schema-v1 safe defaults so existing projects load untouched.
 */
@Serializable
data class ClipAnimationConfig(
    val inPreset: ClipInAnimation = ClipInAnimation.NONE,
    val inDurationMs: Long = DEFAULT_IN_OUT_MS,
    val outPreset: ClipOutAnimation = ClipOutAnimation.NONE,
    val outDurationMs: Long = DEFAULT_IN_OUT_MS,
    val loopPreset: ClipLoopAnimation = ClipLoopAnimation.NONE,
    val loopSpeed: Float = DEFAULT_LOOP_SPEED,
    val loopIntensity: Float = DEFAULT_LOOP_INTENSITY,
) {
    val hasIn: Boolean get() = inPreset != ClipInAnimation.NONE
    val hasOut: Boolean get() = outPreset != ClipOutAnimation.NONE
    val hasLoop: Boolean get() = loopPreset != ClipLoopAnimation.NONE
    val isIdentity: Boolean get() = !hasIn && !hasOut && !hasLoop

    fun sanitized(maxClipDurationMs: Long? = null): ClipAnimationConfig {
        val cleanIn = if (inPreset == ClipInAnimation.NONE) {
            DEFAULT_IN_OUT_MS
        } else {
            inDurationMs.coerceIn(MIN_IN_OUT_MS, MAX_IN_OUT_MS)
        }
        val cleanOut = if (outPreset == ClipOutAnimation.NONE) {
            DEFAULT_IN_OUT_MS
        } else {
            outDurationMs.coerceIn(MIN_IN_OUT_MS, MAX_IN_OUT_MS)
        }
        val (boundedIn, boundedOut) = clampInOutDurations(
            inActive = hasIn,
            inMs = cleanIn,
            outActive = hasOut,
            outMs = cleanOut,
            maxClipDurationMs = maxClipDurationMs,
        )
        return copy(
            inDurationMs = boundedIn,
            outDurationMs = boundedOut,
            loopSpeed = cleanFinite(loopSpeed, DEFAULT_LOOP_SPEED).coerceIn(MIN_LOOP_SPEED, MAX_LOOP_SPEED),
            loopIntensity = cleanFinite(loopIntensity, DEFAULT_LOOP_INTENSITY).coerceIn(MIN_LOOP_INTENSITY, MAX_LOOP_INTENSITY),
        )
    }

    companion object {
        const val MIN_IN_OUT_MS: Long = 100L
        const val DEFAULT_IN_OUT_MS: Long = 500L
        const val MAX_IN_OUT_MS: Long = 3_000L

        const val MIN_LOOP_SPEED: Float = 0.25f
        const val DEFAULT_LOOP_SPEED: Float = 1.0f
        const val MAX_LOOP_SPEED: Float = 3.0f

        const val MIN_LOOP_INTENSITY: Float = 0.1f
        const val DEFAULT_LOOP_INTENSITY: Float = 0.65f
        const val MAX_LOOP_INTENSITY: Float = 1.0f

        private fun cleanFinite(value: Float, fallback: Float): Float =
            if (value.isNaN() || value.isInfinite()) fallback else value

        private fun clampInOutDurations(
            inActive: Boolean,
            inMs: Long,
            outActive: Boolean,
            outMs: Long,
            maxClipDurationMs: Long?,
        ): Pair<Long, Long> {
            if (maxClipDurationMs == null || maxClipDurationMs <= 0L) return inMs to outMs
            return when {
                inActive && outActive -> {
                    val total = inMs + outMs
                    if (total <= maxClipDurationMs) {
                        inMs to outMs
                    } else if (maxClipDurationMs < 2L) {
                        maxClipDurationMs to 0L
                    } else {
                        val scaledIn = ((inMs.toDouble() / total.toDouble()) * maxClipDurationMs)
                            .toLong()
                            .coerceIn(1L, maxClipDurationMs - 1L)
                        val scaledOut = (maxClipDurationMs - scaledIn).coerceAtLeast(1L)
                        scaledIn to scaledOut
                    }
                }
                inActive -> inMs.coerceAtMost(maxClipDurationMs) to outMs
                outActive -> inMs to outMs.coerceAtMost(maxClipDurationMs)
                else -> inMs to outMs
            }
        }
    }
}

/**
 * Evaluated per-frame clip animation transform in screen-standard coordinates:
 * +translationXFraction moves right, +translationYFraction moves down.
 */
data class ClipAnimationTransform(
    val scale: Float = 1f,
    val translationXFraction: Float = 0f,
    val translationYFraction: Float = 0f,
    val rotationDegrees: Float = 0f,
    val opacity: Float = 1f,
) {
    val isIdentity: Boolean
        get() = abs(scale - 1f) <= 0.0005f &&
            abs(translationXFraction) <= 0.0005f &&
            abs(translationYFraction) <= 0.0005f &&
            abs(rotationDegrees) <= 0.01f &&
            opacity >= 0.9995f

    companion object {
        val IDENTITY = ClipAnimationTransform()
    }
}

/**
 * Deterministic, frame-accurate evaluator for In / Out / Loop clip animations.
 * Uses [RationalTime] for normalized progress and standard cubic/back easing curves
 * so preview and exported MP4 frames match identically.
 */
object ClipAnimationEvaluator {

    private const val BASE_LOOP_PERIOD_MS = 1_600.0
    private const val TWO_PI = 2.0 * PI

    fun evaluate(
        config: ClipAnimationConfig?,
        positionInClipMs: Long,
        clipDurationMs: Long,
    ): ClipAnimationTransform {
        if (config == null || config.isIdentity || clipDurationMs <= 0L) {
            return ClipAnimationTransform.IDENTITY
        }
        val safe = config.sanitized(clipDurationMs)
        val posMs = positionInClipMs.coerceIn(0L, clipDurationMs)

        var scale = 1f
        var tx = 0f
        var ty = 0f
        var rot = 0f
        var alpha = 1f

        if (safe.hasIn && safe.inDurationMs > 0L && posMs < safe.inDurationMs) {
            val t = RationalTime.fromMilliseconds(posMs)
                .toFractionOf(RationalTime.fromMilliseconds(safe.inDurationMs))
                .coerceIn(0f, 1f)
            val inTf = evalIn(safe.inPreset, t)
            scale *= inTf.scale
            tx += inTf.translationXFraction
            ty += inTf.translationYFraction
            rot += inTf.rotationDegrees
            alpha *= inTf.opacity
        }

        if (safe.hasOut && safe.outDurationMs > 0L) {
            val outStartMs = (clipDurationMs - safe.outDurationMs).coerceAtLeast(0L)
            if (posMs >= outStartMs) {
                val t = RationalTime.fromMilliseconds((posMs - outStartMs).coerceAtLeast(0L))
                    .toFractionOf(RationalTime.fromMilliseconds(safe.outDurationMs))
                    .coerceIn(0f, 1f)
                val outTf = evalOut(safe.outPreset, t)
                scale *= outTf.scale
                tx += outTf.translationXFraction
                ty += outTf.translationYFraction
                rot += outTf.rotationDegrees
                alpha *= outTf.opacity
            }
        }

        if (safe.hasLoop) {
            val loopTf = evalLoop(
                preset = safe.loopPreset,
                posMs = posMs,
                clipDurationMs = clipDurationMs,
                speed = safe.loopSpeed,
                intensity = safe.loopIntensity,
            )
            scale *= loopTf.scale
            tx += loopTf.translationXFraction
            ty += loopTf.translationYFraction
            rot += loopTf.rotationDegrees
            alpha *= loopTf.opacity
        }

        return ClipAnimationTransform(
            scale = cleanFinite(scale, 1f).coerceIn(0.05f, 3.0f),
            translationXFraction = cleanFinite(tx, 0f).coerceIn(-1.5f, 1.5f),
            translationYFraction = cleanFinite(ty, 0f).coerceIn(-1.5f, 1.5f),
            rotationDegrees = cleanFinite(rot, 0f).coerceIn(-180f, 180f),
            opacity = cleanFinite(alpha, 1f).coerceIn(0f, 1f),
        )
    }

    /** Composes keyframe-resolved overlay/text transform with clip animation. */
    fun combineWithOverlay(
        base: ResolvedOverlayTransform,
        anim: ClipAnimationTransform,
    ): ResolvedOverlayTransform {
        if (anim.isIdentity) return base
        return ResolvedOverlayTransform(
            centerX = (base.centerX + anim.translationXFraction).coerceIn(-0.5f, 1.5f),
            centerY = (base.centerY + anim.translationYFraction).coerceIn(-0.5f, 1.5f),
            scale = (base.scale * anim.scale).coerceIn(0.05f, 4.0f),
            rotationDegrees = (base.rotationDegrees + anim.rotationDegrees).coerceIn(-360f, 360f),
            opacity = (base.opacity * anim.opacity).coerceIn(0f, 1f),
        )
    }

    /**
     * Maps [ClipAnimationTransform] into [ClipTransitionTransform] for the single-pass
     * video GPU shader (LiveColorGradeGlEffect). Negates Y so +down maps to GLES UV -Y.
     */
    fun toVideoTransitionTransform(anim: ClipAnimationTransform): ClipTransitionTransform {
        if (anim.isIdentity) return ClipTransitionTransform.IDENTITY
        val clampedScale = anim.scale.coerceIn(0.35f, 2.0f)
        val tx = anim.translationXFraction.coerceIn(-1f, 1f)
        val tyGl = (-anim.translationYFraction).coerceIn(-1f, 1f)
        val rot = anim.rotationDegrees.coerceIn(-180f, 180f)
        val scrim = (1f - anim.opacity).coerceIn(0f, 1f)
        return ClipTransitionTransform(
            scale = clampedScale,
            translationXFraction = tx,
            translationYFraction = tyGl,
            rotationDegrees = rot,
            scrimAlpha = scrim,
            scrimIsWhite = false,
            mirrorEdges = false,
        )
    }

    private fun evalIn(preset: ClipInAnimation, t: Float): ClipAnimationTransform {
        val easeOut = easeOutCubic(t)
        val rem = 1f - easeOut
        return when (preset) {
            ClipInAnimation.NONE -> ClipAnimationTransform.IDENTITY
            ClipInAnimation.FADE_IN -> ClipAnimationTransform(opacity = easeOut)
            ClipInAnimation.POP_IN -> {
                val back = easeOutBack(t)
                ClipAnimationTransform(
                    scale = (0.35f + 0.65f * back).coerceAtLeast(0.05f),
                    opacity = (t * 2.5f).coerceIn(0f, 1f),
                )
            }
            ClipInAnimation.SLIDE_UP -> ClipAnimationTransform(
                translationYFraction = 0.28f * rem,
                opacity = (t * 1.8f).coerceIn(0f, 1f),
            )
            ClipInAnimation.SLIDE_LEFT -> ClipAnimationTransform(
                translationXFraction = 0.35f * rem,
                opacity = (t * 1.8f).coerceIn(0f, 1f),
            )
            ClipInAnimation.ZOOM_IN -> ClipAnimationTransform(
                scale = 0.65f + 0.35f * easeOut,
                opacity = easeOut,
            )
            ClipInAnimation.SWING_IN -> {
                val damped = (1f - t) * sin(t * PI * 2.0).toFloat()
                ClipAnimationTransform(
                    scale = 0.85f + 0.15f * easeOut,
                    translationXFraction = -0.06f * rem + 0.02f * damped,
                    rotationDegrees = -18f * rem + 6f * damped,
                    opacity = (t * 2.0f).coerceIn(0f, 1f),
                )
            }
            ClipInAnimation.SPRING_POP -> {
                val s = MotionCurves.spring(t, damping = 0.42f, frequency = 2.6f)
                ClipAnimationTransform(
                    scale = (0.25f + 0.75f * s).coerceIn(0.05f, 1.45f),
                    opacity = (t * 2.8f).coerceIn(0f, 1f),
                )
            }
            ClipInAnimation.ELASTIC_DROP -> {
                val remS = 1f - MotionCurves.spring(t, damping = 0.38f, frequency = 2.4f)
                ClipAnimationTransform(
                    translationYFraction = (-0.38f * remS).coerceIn(-0.6f, 0.25f),
                    rotationDegrees = (-6f * remS).coerceIn(-18f, 18f),
                    opacity = (t * 2.5f).coerceIn(0f, 1f),
                )
            }
            ClipInAnimation.WHIP_SPRING -> {
                val remS = 1f - MotionCurves.spring(t, damping = 0.45f, frequency = 2.5f)
                ClipAnimationTransform(
                    translationXFraction = (0.42f * remS).coerceIn(-0.25f, 0.6f),
                    rotationDegrees = (10f * remS).coerceIn(-20f, 20f),
                    opacity = (t * 2.5f).coerceIn(0f, 1f),
                )
            }
        }
    }

    private fun evalOut(preset: ClipOutAnimation, t: Float): ClipAnimationTransform {
        val easeIn = easeInCubic(t)
        return when (preset) {
            ClipOutAnimation.NONE -> ClipAnimationTransform.IDENTITY
            ClipOutAnimation.FADE_OUT -> ClipAnimationTransform(opacity = (1f - easeIn).coerceIn(0f, 1f))
            ClipOutAnimation.POP_OUT -> {
                val back = easeInBack(t)
                ClipAnimationTransform(
                    scale = (1f - 0.65f * back).coerceIn(0.05f, 1.35f),
                    opacity = (1f - easeIn).coerceIn(0f, 1f),
                )
            }
            ClipOutAnimation.SLIDE_DOWN -> ClipAnimationTransform(
                translationYFraction = 0.28f * easeIn,
                opacity = (1f - t * 1.25f).coerceIn(0f, 1f),
            )
            ClipOutAnimation.SLIDE_RIGHT -> ClipAnimationTransform(
                translationXFraction = 0.35f * easeIn,
                opacity = (1f - t * 1.25f).coerceIn(0f, 1f),
            )
            ClipOutAnimation.ZOOM_OUT -> ClipAnimationTransform(
                scale = (1f - 0.35f * easeIn).coerceAtLeast(0.5f),
                opacity = (1f - easeIn).coerceIn(0f, 1f),
            )
            ClipOutAnimation.SWING_OUT -> ClipAnimationTransform(
                scale = (1f - 0.15f * easeIn).coerceAtLeast(0.5f),
                translationXFraction = 0.08f * easeIn,
                rotationDegrees = 20f * easeIn,
                opacity = (1f - easeIn).coerceIn(0f, 1f),
            )
            ClipOutAnimation.SPRING_OUT -> {
                val rev = MotionCurves.spring(1f - t, damping = 0.45f, frequency = 2.4f)
                ClipAnimationTransform(
                    scale = (0.20f + 0.80f * rev).coerceIn(0.05f, 1.40f),
                    opacity = (1f - easeIn).coerceIn(0f, 1f),
                )
            }
            ClipOutAnimation.ELASTIC_DROP_OUT -> {
                val outP = 1f - MotionCurves.spring(1f - t, damping = 0.42f, frequency = 2.2f)
                ClipAnimationTransform(
                    translationYFraction = (0.38f * outP).coerceIn(-0.25f, 0.6f),
                    rotationDegrees = (6f * outP).coerceIn(-18f, 18f),
                    opacity = (1f - t * 1.15f).coerceIn(0f, 1f),
                )
            }
            ClipOutAnimation.WHIP_SPRING_OUT -> {
                val outP = 1f - MotionCurves.spring(1f - t, damping = 0.45f, frequency = 2.3f)
                ClipAnimationTransform(
                    translationXFraction = (0.42f * outP).coerceIn(-0.25f, 0.6f),
                    rotationDegrees = (10f * outP).coerceIn(-20f, 20f),
                    opacity = (1f - t * 1.15f).coerceIn(0f, 1f),
                )
            }
        }
    }

    private fun evalLoop(
        preset: ClipLoopAnimation,
        posMs: Long,
        clipDurationMs: Long,
        speed: Float,
        intensity: Float,
    ): ClipAnimationTransform {
        val cycles = (posMs.toDouble() / BASE_LOOP_PERIOD_MS) * speed.toDouble()
        val angle = cycles * TWO_PI
        return when (preset) {
            ClipLoopAnimation.NONE -> ClipAnimationTransform.IDENTITY
            ClipLoopAnimation.FLOAT -> ClipAnimationTransform(
                translationYFraction = (sin(angle) * 0.035 * intensity).toFloat(),
                translationXFraction = (cos(angle * 0.5) * 0.012 * intensity).toFloat(),
            )
            ClipLoopAnimation.PULSE -> ClipAnimationTransform(
                scale = 1f + (sin(angle) * 0.075 * intensity).toFloat(),
            )
            ClipLoopAnimation.SWAY -> ClipAnimationTransform(
                translationXFraction = (sin(angle) * 0.025 * intensity).toFloat(),
                rotationDegrees = (sin(angle) * 5.5 * intensity).toFloat(),
            )
            ClipLoopAnimation.SHAKE -> {
                val fastAngle = angle * 4.5
                ClipAnimationTransform(
                    translationXFraction = (sin(fastAngle) * 0.018 * intensity).toFloat(),
                    translationYFraction = (cos(fastAngle * 1.3) * 0.014 * intensity).toFloat(),
                    rotationDegrees = (sin(fastAngle * 0.85) * 2.2 * intensity).toFloat(),
                )
            }
            ClipLoopAnimation.BOUNCE -> {
                val hop = abs(sin(angle)).toFloat()
                ClipAnimationTransform(
                    translationYFraction = -0.055f * hop * intensity,
                    scale = 1f + (0.04f * (1f - hop) * intensity),
                )
            }
            ClipLoopAnimation.KEN_BURNS -> {
                val progress = RationalTime.fromMilliseconds(posMs)
                    .toFractionOf(RationalTime.fromMilliseconds(clipDurationMs.coerceAtLeast(1L)))
                    .coerceIn(0f, 1f)
                val smooth = MotionCurves.smoothstep(progress)
                ClipAnimationTransform(
                    scale = 1f + 0.18f * intensity * smooth,
                    translationXFraction = 0.04f * intensity * (smooth - 0.5f),
                )
            }
            ClipLoopAnimation.HEARTBEAT -> {
                val phase = ((cycles % 1.0) + 1.0) % 1.0
                val lub = kotlin.math.exp(-((phase - 0.18) * (phase - 0.18)) / 0.0045)
                val dub = 0.72 * kotlin.math.exp(-((phase - 0.34) * (phase - 0.34)) / 0.0055)
                val bump = ((lub + dub) * 0.11 * intensity).toFloat()
                ClipAnimationTransform(
                    scale = (1f + bump).coerceIn(0.85f, 1.35f),
                )
            }
            ClipLoopAnimation.ORBIT -> ClipAnimationTransform(
                translationXFraction = (cos(angle) * 0.032 * intensity).toFloat(),
                translationYFraction = (sin(angle) * 0.024 * intensity).toFloat(),
                rotationDegrees = (sin(angle) * 3.5 * intensity).toFloat(),
            )
        }
    }

    private fun easeOutCubic(t: Float): Float {
        val inv = 1f - t.coerceIn(0f, 1f)
        return 1f - inv * inv * inv
    }

    private fun easeInCubic(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * c
    }

    private fun easeOutBack(t: Float): Float {
        val c1 = 1.70158
        val c3 = c1 + 1.0
        val x = t.coerceIn(0f, 1f).toDouble() - 1.0
        return (1.0 + c3 * x.pow(3.0) + c1 * x.pow(2.0)).toFloat()
    }

    private fun easeInBack(t: Float): Float {
        val c1 = 1.70158
        val c3 = c1 + 1.0
        val x = t.coerceIn(0f, 1f).toDouble()
        return (c3 * x.pow(3.0) - c1 * x.pow(2.0)).toFloat()
    }

    private fun cleanFinite(value: Float, fallback: Float): Float =
        if (value.isNaN() || value.isInfinite()) fallback else value
}
