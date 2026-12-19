package com.projectmediapro.feature.captions

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin

/**
 * Pure-Kotlin, zero-allocation, scrub-deterministic 3-Phase (In / Loop / Out) math and
 * curated preset registry for 2D `motion.json` Lyric Packs.
 *
 * All functions mutate caller-owned scratch objects so [MotionLyricTemplate.draw] stays
 * allocation-free at 60 fps and unit tests run directly on the JVM without Android framework mocks.
 */
object MotionLyricPhaseMath {

    private const val TWO_PI = (PI * 2.0).toFloat()

    const val EXIT_CAMERA_PAN_LEFT = "CAMERA_PAN_LEFT"
    const val EXIT_CAMERA_PAN_RIGHT = "CAMERA_PAN_RIGHT"
    const val EXIT_SLIDE_DOWN = "SLIDE_DOWN"
    const val EXIT_SLIDE_UP = "SLIDE_UP"
    const val EXIT_ZOOM_OUT = "ZOOM_OUT"
    const val EXIT_ZOOM_BURST = "ZOOM_BURST"
    const val EXIT_SCATTER_UP = "SCATTER_UP"
    const val EXIT_DROP_SPRING = "DROP_SPRING"
    const val EXIT_WIPE_OUT = "WIPE_OUT"
    const val EXIT_FADE = "FADE"

    /** Reusable scratch result for the continuous mid-phase Loop animation. */
    class PhaseSample(
        var dxU: Float = 0f,
        var dyU: Float = 0f,
        var scaleX: Float = 1f,
        var scaleY: Float = 1f,
        var rotationDeg: Float = 0f,
        var alphaMul: Float = 1f,
        var glowLift: Float = 0f,
    ) {
        fun reset() {
            dxU = 0f
            dyU = 0f
            scaleX = 1f
            scaleY = 1f
            rotationDeg = 0f
            alphaMul = 1f
            glowLift = 0f
        }
    }

    /** Reusable scratch result for the Out-phase exit choreography. */
    class ExitSample(
        var dxPx: Float = 0f,
        var dyPx: Float = 0f,
        var scaleX: Float = 1f,
        var scaleY: Float = 1f,
        var rotationDeg: Float = 0f,
        var alphaMul: Float = 1f,
    ) {
        fun reset() {
            dxPx = 0f
            dyPx = 0f
            scaleX = 1f
            scaleY = 1f
            rotationDeg = 0f
            alphaMul = 1f
        }
    }

    fun isActiveLoopMode(normalizedMode: String): Boolean = when (normalizedMode) {
        MotionLoopSpec.MODE_FLOAT,
        MotionLoopSpec.MODE_PULSE,
        MotionLoopSpec.MODE_HEARTBEAT,
        MotionLoopSpec.MODE_SWAY,
        MotionLoopSpec.MODE_BOUNCE,
        MotionLoopSpec.MODE_GLOW_BREATHE,
        MotionLoopSpec.MODE_SHIMMER,
        MotionLoopSpec.MODE_JITTER -> true
        else -> false
    }

    /** True when the exit mode applies per-word scale, rotation, or scatter transforms. */
    fun isPerWordExitMode(normalizedMode: String): Boolean = when (normalizedMode) {
        EXIT_ZOOM_OUT,
        EXIT_ZOOM_BURST,
        EXIT_SCATTER_UP -> true
        else -> false
    }

    /**
     * Evaluates the continuous mid-phase Loop animation into [out] without allocating.
     * [weight] smoothly blends Loop in after the In phase settles and attenuates it during Out.
     */
    fun sampleLoop(
        normalizedMode: String,
        effSec: Float,
        wordIndex: Int,
        wordSeed: Long,
        speedHz: Float,
        intensity: Float,
        beat: Float,
        beatBoost: Float,
        weight: Float,
        out: PhaseSample,
    ) {
        out.reset()
        if (!isActiveLoopMode(normalizedMode)) return
        if (!effSec.isFinite() || !weight.isFinite() || !intensity.isFinite()) return
        val clampedWeight = weight.coerceIn(0f, 1f)
        val clampedIntensity = intensity.coerceIn(0f, 2.0f)
        if (clampedWeight <= 0.001f || clampedIntensity <= 0.001f) return

        val hz = if (speedHz.isFinite()) speedHz.coerceIn(0.2f, 6.0f) else 1.2f
        val safeBeat = if (beat.isFinite()) beat.coerceIn(0f, 1f) else 0f
        val safeBoost = if (beatBoost.isFinite()) beatBoost.coerceIn(0f, 1.5f) else 0.25f
        val amp = clampedIntensity * clampedWeight * (1f + safeBeat * safeBoost)
        val phase = effSec * hz * TWO_PI + wordIndex * 0.55f

        when (normalizedMode) {
            MotionLoopSpec.MODE_FLOAT -> {
                out.dyU = -sin(phase) * 3.2f * amp
                out.rotationDeg = cos(phase * 0.5f) * 1.2f * amp
            }
            MotionLoopSpec.MODE_PULSE -> {
                val s = (1f + sin(phase) * 0.065f * amp).coerceIn(0.75f, 1.45f)
                out.scaleX = s
                out.scaleY = s
            }
            MotionLoopSpec.MODE_HEARTBEAT -> {
                // Double-peak lub-dub cardiac pulse (peaks at 18% and 36% of each cycle).
                val rawCyc = (effSec * hz) % 1f
                val cyc = if (rawCyc < 0f) rawCyc + 1f else rawCyc
                val d1 = (cyc - 0.18f) / 0.065f
                val d2 = (cyc - 0.36f) / 0.075f
                val pulse = (exp(-d1 * d1) + 0.62f * exp(-d2 * d2)).coerceIn(0f, 1.2f)
                val s = (1f + pulse * 0.085f * amp).coerceIn(0.85f, 1.45f)
                out.scaleX = s
                out.scaleY = s
                out.glowLift = (pulse * 0.22f * amp).coerceIn(0f, 0.55f)
            }
            MotionLoopSpec.MODE_SWAY -> {
                val w = sin(phase)
                out.rotationDeg = (w * 3.8f * amp).coerceIn(-18f, 18f)
                out.dxU = w * 1.6f * amp
            }
            MotionLoopSpec.MODE_BOUNCE -> {
                val hop = abs(sin(phase))
                out.dyU = -hop * 4.5f * amp
                val stretch = (hop - 0.5f) * 0.08f * amp
                out.scaleX = (1f - stretch).coerceIn(0.75f, 1.35f)
                out.scaleY = (1f + stretch).coerceIn(0.75f, 1.35f)
            }
            MotionLoopSpec.MODE_GLOW_BREATHE -> {
                val b = 0.5f + 0.5f * sin(phase)
                out.glowLift = (b * 0.34f * amp).coerceIn(0f, 0.65f)
                val s = (1f + b * 0.025f * amp).coerceIn(0.95f, 1.20f)
                out.scaleX = s
                out.scaleY = s
            }
            MotionLoopSpec.MODE_SHIMMER -> {
                val sh = 0.5f + 0.5f * sin(effSec * hz * TWO_PI + wordIndex * 0.85f)
                out.glowLift = (sh * 0.30f * amp).coerceIn(0f, 0.60f)
                out.alphaMul = (1f - (1f - sh) * 0.18f * amp).coerceIn(0.45f, 1f)
            }
            MotionLoopSpec.MODE_JITTER -> {
                val tick = floor(effSec * hz * 8f).toLong()
                val sd = wordSeed + tick * 7919L
                out.dxU = (hash01(sd) - 0.5f) * 2.8f * amp
                out.dyU = (hash01(sd + 13L) - 0.5f) * 2.8f * amp
                out.rotationDeg = (hash01(sd + 29L) - 0.5f) * 2.4f * amp
            }
        }
    }

    /**
     * Evaluates the Out-phase exit transform into [out] without allocating.
     * [exitProgress] runs `0f` (still fully visible) to `1f` (fully exited).
     */
    fun sampleExit(
        normalizedMode: String,
        exitProgress: Float,
        wordIndex: Int,
        wordSeed: Long,
        viewportW: Float,
        viewportH: Float,
        panDistanceFraction: Float,
        out: ExitSample,
    ) {
        out.reset()
        if (!exitProgress.isFinite() || !viewportW.isFinite() || !viewportH.isFinite()) return
        if (viewportW <= 0f || viewportH <= 0f) return
        val pe = exitProgress.coerceIn(0f, 1f)
        if (pe <= 0.001f) return

        val panEase = easeInOutCubic(pe)
        val easeIn = pe * pe * pe
        val safePan = if (panDistanceFraction.isFinite()) panDistanceFraction.coerceIn(0.02f, 0.8f) else 0.22f

        when (normalizedMode) {
            EXIT_CAMERA_PAN_LEFT -> {
                out.dxPx = -panEase * viewportW * safePan
            }
            EXIT_CAMERA_PAN_RIGHT -> {
                out.dxPx = panEase * viewportW * safePan
            }
            EXIT_SLIDE_DOWN -> {
                out.dyPx = panEase * viewportH * 0.08f
            }
            EXIT_SLIDE_UP -> {
                out.dyPx = -panEase * viewportH * 0.08f
            }
            EXIT_ZOOM_OUT -> {
                val s = (1f - 0.42f * panEase).coerceIn(0.25f, 1f)
                out.scaleX = s
                out.scaleY = s
            }
            EXIT_ZOOM_BURST -> {
                val s = 1f + 0.38f * easeIn
                out.scaleX = s
                out.scaleY = s
                out.alphaMul = (1f - pe * 0.35f).coerceIn(0f, 1f)
            }
            EXIT_SCATTER_UP -> {
                val sd = wordSeed + wordIndex.toLong() * 313L
                val dir = (hash01(sd + 7L) - 0.5f) * 2f
                out.dxPx = dir * viewportW * 0.09f * easeIn
                out.dyPx = -(0.06f + 0.06f * hash01(sd + 19L)) * viewportH * easeIn
                out.rotationDeg = dir * 14f * easeIn
            }
            EXIT_DROP_SPRING -> {
                // Brief upward anticipation over [0..0.22], then snappy quadratic gravity drop.
                val dropFrac = if (pe < 0.22f) {
                    -sin((pe / 0.22f) * PI.toFloat()) * 0.012f
                } else {
                    val d = (pe - 0.22f) / 0.78f
                    d * d * 0.14f
                }
                out.dyPx = dropFrac * viewportH
            }
            else -> {
                // WIPE_OUT, FADE, and unknown modes keep identity geometry (handled by alpha/clip).
            }
        }
    }

    private fun easeInOutCubic(t: Float): Float =
        if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).let { it * it * it } / 2f

    private fun hash01(seed: Long): Float {
        var z = seed + 0x9E3779B97F4A7C15UL.toLong()
        z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9UL.toLong()
        z = (z xor (z ushr 27)) * 0x94D049BB133111EBUL.toLong()
        z = z xor (z ushr 31)
        return ((z ushr 40) and 0xFFFFFFL).toFloat() / 16777216f
    }
}

/**
 * Curated 3-Phase (In / Loop / Out) motion preset that can be applied on top of any imported
 * `motion.json` pack while preserving the pack's typography, palette, curved path, FX, and primitives.
 */
data class MotionLyricPhasePreset(
    val id: String,
    val displayName: String,
    val summary: String,
    val reveal: MotionRevealSpec,
    val loop: MotionLoopSpec,
    val exitMode: String,
    val panDistanceFraction: Float = 0.22f,
)

object MotionLyricPhasePresets {

    val all: List<MotionLyricPhasePreset> = listOf(
        MotionLyricPhasePreset(
            id = "spring_float",
            displayName = "Spring Float",
            summary = "In: Spring Up • Loop: Float • Out: Drift Up",
            reveal = MotionRevealSpec(
                mode = "SLIDE_UP",
                easing = "SPRING",
                springStiffness = 220f,
                springDamping = 14f,
                popScale = 0.04f,
                beatScale = 0.015f,
            ),
            loop = MotionLoopSpec(
                mode = MotionLoopSpec.MODE_FLOAT,
                speedHz = 1.0f,
                intensity = 1.0f,
                scope = MotionLoopSpec.SCOPE_ALL,
                beatBoost = 0.25f,
            ),
            exitMode = MotionLyricPhaseMath.EXIT_SLIDE_UP,
        ),
        MotionLyricPhasePreset(
            id = "heartbeat_pop",
            displayName = "Heartbeat Pop",
            summary = "In: Squash Pop • Loop: Heartbeat • Out: Zoom Burst",
            reveal = MotionRevealSpec(
                mode = "SQUASH_STRETCH",
                easing = "BACK_OUT",
                backOvershoot = 1.9f,
                popScale = 0.08f,
                beatScale = 0.025f,
            ),
            loop = MotionLoopSpec(
                mode = MotionLoopSpec.MODE_HEARTBEAT,
                speedHz = 1.15f,
                intensity = 1.1f,
                scope = MotionLoopSpec.SCOPE_ACTIVE,
                beatBoost = 0.40f,
            ),
            exitMode = MotionLyricPhaseMath.EXIT_ZOOM_BURST,
        ),
        MotionLyricPhasePreset(
            id = "cinema_drift",
            displayName = "Cinema Drift",
            summary = "In: Flash Snap • Loop: Glow Breathe • Out: Camera Pan",
            reveal = MotionRevealSpec(
                mode = "FLASH_SNAP",
                easing = "EXPO",
                flashStart = 0.14f,
                flashEnd = 0.26f,
                popScale = 0.03f,
                beatScale = 0.012f,
            ),
            loop = MotionLoopSpec(
                mode = MotionLoopSpec.MODE_GLOW_BREATHE,
                speedHz = 0.85f,
                intensity = 1.0f,
                scope = MotionLoopSpec.SCOPE_ACTIVE,
                beatBoost = 0.35f,
            ),
            exitMode = MotionLyricPhaseMath.EXIT_CAMERA_PAN_LEFT,
            panDistanceFraction = 0.24f,
        ),
        MotionLyricPhasePreset(
            id = "neon_sway",
            displayName = "Neon Sway",
            summary = "In: Wave Pop • Loop: Sway • Out: Zoom Out",
            reveal = MotionRevealSpec(
                mode = "WAVE_POP",
                easing = "SPRING",
                springStiffness = 190f,
                springDamping = 13f,
                waveAmpU = 1.8f,
                waveFreq = 3.2f,
                popScale = 0.05f,
            ),
            loop = MotionLoopSpec(
                mode = MotionLoopSpec.MODE_SWAY,
                speedHz = 1.1f,
                intensity = 1.0f,
                scope = MotionLoopSpec.SCOPE_ALL,
                beatBoost = 0.30f,
            ),
            exitMode = MotionLyricPhaseMath.EXIT_ZOOM_OUT,
        ),
        MotionLyricPhasePreset(
            id = "karaoke_shimmer",
            displayName = "Karaoke Shimmer",
            summary = "In: Karaoke Wipe • Loop: Shimmer • Out: Wipe Out",
            reveal = MotionRevealSpec(
                mode = "KARAOKE_WIPE",
                easing = "CUBIC",
                popScale = 0.025f,
                beatScale = 0.015f,
            ),
            loop = MotionLoopSpec(
                mode = MotionLoopSpec.MODE_SHIMMER,
                speedHz = 1.5f,
                intensity = 1.0f,
                scope = MotionLoopSpec.SCOPE_ALL,
                beatBoost = 0.25f,
            ),
            exitMode = MotionLyricPhaseMath.EXIT_WIPE_OUT,
        ),
        MotionLyricPhasePreset(
            id = "kinetic_bounce",
            displayName = "Kinetic Bounce",
            summary = "In: Slot Roll • Loop: Bounce • Out: Drop Spring",
            reveal = MotionRevealSpec(
                mode = "SLOT_ROLL",
                easing = "BACK_OUT",
                backOvershoot = 1.7f,
                popScale = 0.05f,
                beatScale = 0.02f,
            ),
            loop = MotionLoopSpec(
                mode = MotionLoopSpec.MODE_BOUNCE,
                speedHz = 1.6f,
                intensity = 0.95f,
                scope = MotionLoopSpec.SCOPE_ACTIVE,
                beatBoost = 0.35f,
            ),
            exitMode = MotionLyricPhaseMath.EXIT_DROP_SPRING,
        ),
        MotionLyricPhasePreset(
            id = "stage_spotlight",
            displayName = "Stage Spotlight",
            summary = "In: Spotlight Sweep • Loop: Pulse • Out: Soft Fade",
            reveal = MotionRevealSpec(
                mode = "SPOTLIGHT_SWEEP",
                easing = "SMOOTHSTEP",
                popScale = 0.02f,
                beatScale = 0.015f,
            ),
            loop = MotionLoopSpec(
                mode = MotionLoopSpec.MODE_PULSE,
                speedHz = 0.95f,
                intensity = 0.9f,
                scope = MotionLoopSpec.SCOPE_ALL,
                beatBoost = 0.30f,
            ),
            exitMode = MotionLyricPhaseMath.EXIT_FADE,
        ),
        MotionLyricPhasePreset(
            id = "gritty_scatter",
            displayName = "Gritty Scatter",
            summary = "In: Redact Slide • Loop: Jitter • Out: Scatter Up",
            reveal = MotionRevealSpec(
                mode = "REDACT_SLIDE",
                easing = "EXPO",
                popScale = 0.04f,
                beatScale = 0.02f,
            ),
            loop = MotionLoopSpec(
                mode = MotionLoopSpec.MODE_JITTER,
                speedHz = 1.5f,
                intensity = 0.95f,
                scope = MotionLoopSpec.SCOPE_ACTIVE,
                beatBoost = 0.35f,
            ),
            exitMode = MotionLyricPhaseMath.EXIT_SCATTER_UP,
        ),
    )

    fun resolve(presetId: String?): MotionLyricPhasePreset? {
        if (presetId.isNullOrBlank()) return null
        val key = presetId.trim().lowercase(Locale.ROOT)
        return all.firstOrNull { it.id == key }
    }

    /**
     * Returns a copy of [baseSpec] with the 3-phase (reveal / loop / exit) choreography replaced
     * by [presetId], preserving the pack's typography, palette, curved path, FX, and primitives.
     * Returns [baseSpec] unchanged when [presetId] is null or unrecognized.
     */
    fun applyPresetToSpec(baseSpec: MotionLyricSpec, presetId: String?): MotionLyricSpec {
        val preset = resolve(presetId) ?: return baseSpec
        return baseSpec.copy(
            reveal = preset.reveal,
            loop = preset.loop,
            exit = baseSpec.exit.copy(
                mode = preset.exitMode,
                panDistanceFraction = preset.panDistanceFraction,
            ),
        )
    }
}
