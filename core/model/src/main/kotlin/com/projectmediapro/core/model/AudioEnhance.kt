package com.projectmediapro.core.model

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

@Serializable
enum class AudioEqPreset {
    NONE,
    VOCAL_CLARITY,
    BASS_BOOST,
    STUDIO_WARMTH,
    LOFI_RADIO,
}

@Serializable
enum class MuffledSweepMode {
    OFF,
    INTRO,
    MIDDLE,
    FULL,
    CUSTOM,
}

@Serializable
data class MuffledSweepConfig(
    val mode: MuffledSweepMode = MuffledSweepMode.OFF,
    val startMs: Long = 0L,
    val endMs: Long = DEFAULT_END_MS,
    val cutoffHz: Float = DEFAULT_CUTOFF_HZ,
    val transitionMs: Long = DEFAULT_TRANSITION_MS,
) {
    val isActive: Boolean
        get() = mode != MuffledSweepMode.OFF

    fun sanitized(clipDurationMs: Long = Long.MAX_VALUE): MuffledSweepConfig {
        val safeMaxMs = clipDurationMs.coerceAtLeast(0L)
        val safeCutoff = if (cutoffHz.isNaN() || cutoffHz.isInfinite()) {
            DEFAULT_CUTOFF_HZ
        } else {
            cutoffHz.coerceIn(MIN_CUTOFF_HZ, MAX_CUTOFF_HZ)
        }
        val safeTransition = transitionMs.coerceIn(MIN_TRANSITION_MS, MAX_TRANSITION_MS)
        val safeStart = when (mode) {
            MuffledSweepMode.MIDDLE, MuffledSweepMode.CUSTOM -> startMs.coerceIn(0L, safeMaxMs)
            else -> 0L
        }
        val safeEnd = endMs.coerceIn(safeStart, safeMaxMs)
        return copy(
            startMs = safeStart,
            endMs = safeEnd,
            cutoffHz = safeCutoff,
            transitionMs = safeTransition,
        )
    }

    companion object {
        const val MIN_CUTOFF_HZ: Float = 200f
        const val DEFAULT_CUTOFF_HZ: Float = 450f
        const val MAX_CUTOFF_HZ: Float = 1_600f
        const val MIN_TRANSITION_MS: Long = 100L
        const val DEFAULT_TRANSITION_MS: Long = 800L
        const val MAX_TRANSITION_MS: Long = 2_500L
        const val DEFAULT_END_MS: Long = 3_000L
        const val OPEN_CUTOFF_HZ: Double = 18_000.0
    }
}

object MuffledSweepEnvelope {

    fun amountAt(clipTimeMs: Long, config: MuffledSweepConfig?): Double {
        if (config == null || !config.isActive || clipTimeMs < 0L) return 0.0
        val trans = config.transitionMs.coerceIn(
            MuffledSweepConfig.MIN_TRANSITION_MS,
            MuffledSweepConfig.MAX_TRANSITION_MS,
        )
        return when (config.mode) {
            MuffledSweepMode.OFF -> 0.0
            MuffledSweepMode.FULL -> 1.0
            MuffledSweepMode.INTRO -> {
                val end = config.endMs.coerceAtLeast(0L)
                val openEnd = if (end > Long.MAX_VALUE - trans) Long.MAX_VALUE else end + trans
                when {
                    clipTimeMs <= end -> 1.0
                    clipTimeMs >= openEnd -> 0.0
                    else -> {
                        val t = ((clipTimeMs - end).toDouble() / trans.toDouble()).coerceIn(0.0, 1.0)
                        (0.5 + 0.5 * cos(PI * t)).coerceIn(0.0, 1.0)
                    }
                }
            }
            MuffledSweepMode.MIDDLE, MuffledSweepMode.CUSTOM -> {
                val start = config.startMs.coerceAtLeast(0L)
                val end = config.endMs.coerceAtLeast(start)
                val fadeInStart = (start - trans).coerceAtLeast(0L)
                val fadeOutEnd = if (end > Long.MAX_VALUE - trans) Long.MAX_VALUE else end + trans
                when {
                    clipTimeMs < fadeInStart || clipTimeMs > fadeOutEnd -> 0.0
                    clipTimeMs in start..end -> 1.0
                    clipTimeMs < start -> {
                        val span = (start - fadeInStart).coerceAtLeast(1L)
                        val t = ((clipTimeMs - fadeInStart).toDouble() / span.toDouble()).coerceIn(0.0, 1.0)
                        (0.5 - 0.5 * cos(PI * t)).coerceIn(0.0, 1.0)
                    }
                    else -> {
                        val t = ((clipTimeMs - end).toDouble() / trans.toDouble()).coerceIn(0.0, 1.0)
                        (0.5 + 0.5 * cos(PI * t)).coerceIn(0.0, 1.0)
                    }
                }
            }
        }
    }

    fun cutoffHzAt(amount: Double, muffledCutoffHz: Float, sampleRate: Int): Double {
        val clampedAmount = amount.coerceIn(0.0, 1.0)
        val sr = sampleRate.coerceAtLeast(8_000).toDouble()
        val maxHz = minOf(MuffledSweepConfig.OPEN_CUTOFF_HZ, sr * 0.44)
        val minHz = muffledCutoffHz
            .coerceIn(MuffledSweepConfig.MIN_CUTOFF_HZ, MuffledSweepConfig.MAX_CUTOFF_HZ)
            .toDouble()
            .coerceAtMost(maxHz)
        return minHz * (maxHz / minHz).pow(1.0 - clampedAmount)
    }
}

@Serializable
data class AudioEnhanceConfig(
    val eqPreset: AudioEqPreset = AudioEqPreset.NONE,
    val noiseGateEnabled: Boolean = false,
    val autoDuckMusicEnabled: Boolean = false,
    val muffledSweep: MuffledSweepConfig? = null,
) {
    val isIdentity: Boolean
        get() = eqPreset == AudioEqPreset.NONE &&
            !noiseGateEnabled &&
            !autoDuckMusicEnabled &&
            muffledSweep?.isActive != true
}

data class SpeechWindowMs(
    val startMs: Long,
    val endMs: Long,
)

object AudioDuckingEnvelope {
    const val DUCKED_GAIN: Double = 0.28
    const val ATTACK_MS: Long = 140L
    const val RELEASE_MS: Long = 280L
    const val MERGE_GAP_MS: Long = 300L

    fun mergeWindows(windows: List<SpeechWindowMs>): List<SpeechWindowMs> {
        if (windows.isEmpty()) return emptyList()
        val sorted = windows.filter { it.endMs > it.startMs }.sortedBy { it.startMs }
        if (sorted.isEmpty()) return emptyList()
        val merged = mutableListOf<SpeechWindowMs>()
        var currentStart = sorted[0].startMs.coerceAtLeast(0L)
        var currentEnd = sorted[0].endMs.coerceAtLeast(currentStart)
        for (i in 1 until sorted.size) {
            val nextStart = sorted[i].startMs.coerceAtLeast(0L)
            val nextEnd = sorted[i].endMs.coerceAtLeast(nextStart)
            if (nextStart <= currentEnd + MERGE_GAP_MS) {
                if (nextEnd > currentEnd) currentEnd = nextEnd
            } else {
                merged.add(SpeechWindowMs(currentStart, currentEnd))
                currentStart = nextStart
                currentEnd = nextEnd
            }
        }
        merged.add(SpeechWindowMs(currentStart, currentEnd))
        return merged
    }

    fun gainAt(timelineMs: Long, mergedWindows: List<SpeechWindowMs>): Double {
        if (mergedWindows.isEmpty() || timelineMs < 0L) return 1.0
        var minGain = 1.0
        for (w in mergedWindows) {
            val attackStart = (w.startMs - ATTACK_MS).coerceAtLeast(0L)
            val releaseEnd = if (w.endMs > Long.MAX_VALUE - RELEASE_MS) Long.MAX_VALUE else w.endMs + RELEASE_MS
            if (timelineMs < attackStart) break
            if (timelineMs > releaseEnd) continue
            val g = when {
                timelineMs in w.startMs..w.endMs -> DUCKED_GAIN
                timelineMs < w.startMs -> {
                    val span = (w.startMs - attackStart).coerceAtLeast(1L)
                    val t = ((timelineMs - attackStart).toDouble() / span.toDouble()).coerceIn(0.0, 1.0)
                    1.0 - (1.0 - DUCKED_GAIN) * (0.5 - 0.5 * cos(PI * t))
                }
                else -> {
                    val t = ((timelineMs - w.endMs).toDouble() / RELEASE_MS.toDouble()).coerceIn(0.0, 1.0)
                    DUCKED_GAIN + (1.0 - DUCKED_GAIN) * (0.5 - 0.5 * cos(PI * t))
                }
            }
            if (g < minGain) minGain = g
        }
        return minGain.coerceIn(DUCKED_GAIN, 1.0)
    }
}

data class AudioBiquadCoefficients(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double,
) {
    companion object {
        private const val BUTTERWORTH_Q = 0.7071067811865476

        fun highPass(sampleRate: Int, cutoffHz: Double, q: Double = BUTTERWORTH_Q): AudioBiquadCoefficients {
            val sr = sampleRate.coerceAtLeast(8_000).toDouble()
            val fc = cutoffHz.coerceIn(20.0, sr * 0.45)
            val w0 = 2.0 * PI * fc / sr
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q.coerceAtLeast(0.1))
            val a0 = 1.0 + alpha
            return AudioBiquadCoefficients(
                b0 = ((1.0 + cosW0) * 0.5) / a0,
                b1 = (-(1.0 + cosW0)) / a0,
                b2 = ((1.0 + cosW0) * 0.5) / a0,
                a1 = (-2.0 * cosW0) / a0,
                a2 = (1.0 - alpha) / a0,
            )
        }

        fun lowPass(sampleRate: Int, cutoffHz: Double, q: Double = BUTTERWORTH_Q): AudioBiquadCoefficients {
            val sr = sampleRate.coerceAtLeast(8_000).toDouble()
            val fc = cutoffHz.coerceIn(20.0, sr * 0.45)
            val w0 = 2.0 * PI * fc / sr
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q.coerceAtLeast(0.1))
            val a0 = 1.0 + alpha
            return AudioBiquadCoefficients(
                b0 = ((1.0 - cosW0) * 0.5) / a0,
                b1 = (1.0 - cosW0) / a0,
                b2 = ((1.0 - cosW0) * 0.5) / a0,
                a1 = (-2.0 * cosW0) / a0,
                a2 = (1.0 - alpha) / a0,
            )
        }

        fun peaking(sampleRate: Int, centerHz: Double, gainDb: Double, q: Double = 1.0): AudioBiquadCoefficients {
            val sr = sampleRate.coerceAtLeast(8_000).toDouble()
            val fc = centerHz.coerceIn(20.0, sr * 0.45)
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * fc / sr
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q.coerceAtLeast(0.1))
            val a0 = 1.0 + alpha / a
            return AudioBiquadCoefficients(
                b0 = (1.0 + alpha * a) / a0,
                b1 = (-2.0 * cosW0) / a0,
                b2 = (1.0 - alpha * a) / a0,
                a1 = (-2.0 * cosW0) / a0,
                a2 = (1.0 - alpha / a) / a0,
            )
        }

        fun lowShelf(sampleRate: Int, freqHz: Double, gainDb: Double, q: Double = BUTTERWORTH_Q): AudioBiquadCoefficients {
            val sr = sampleRate.coerceAtLeast(8_000).toDouble()
            val fc = freqHz.coerceIn(20.0, sr * 0.45)
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * fc / sr
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q.coerceAtLeast(0.1))
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
            return AudioBiquadCoefficients(
                b0 = (a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)) / a0,
                b1 = (2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)) / a0,
                b2 = (a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)) / a0,
                a1 = (-2.0 * ((a - 1.0) + (a + 1.0) * cosW0)) / a0,
                a2 = ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0,
            )
        }

        fun highShelf(sampleRate: Int, freqHz: Double, gainDb: Double, q: Double = BUTTERWORTH_Q): AudioBiquadCoefficients {
            val sr = sampleRate.coerceAtLeast(8_000).toDouble()
            val fc = freqHz.coerceIn(20.0, sr * 0.45)
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * fc / sr
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q.coerceAtLeast(0.1))
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
            return AudioBiquadCoefficients(
                b0 = (a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)) / a0,
                b1 = (-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)) / a0,
                b2 = (a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)) / a0,
                a1 = (2.0 * ((a - 1.0) - (a + 1.0) * cosW0)) / a0,
                a2 = ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0,
            )
        }

        fun forPreset(preset: AudioEqPreset, sampleRate: Int): List<AudioBiquadCoefficients> = when (preset) {
            AudioEqPreset.NONE -> emptyList()
            AudioEqPreset.VOCAL_CLARITY -> listOf(
                highPass(sampleRate, cutoffHz = 85.0),
                peaking(sampleRate, centerHz = 3_200.0, gainDb = 4.5, q = 1.1),
            )
            AudioEqPreset.BASS_BOOST -> listOf(
                highPass(sampleRate, cutoffHz = 35.0),
                lowShelf(sampleRate, freqHz = 110.0, gainDb = 5.5),
            )
            AudioEqPreset.STUDIO_WARMTH -> listOf(
                lowShelf(sampleRate, freqHz = 180.0, gainDb = 2.5),
                highShelf(sampleRate, freqHz = 8_000.0, gainDb = 2.0),
            )
            AudioEqPreset.LOFI_RADIO -> listOf(
                highPass(sampleRate, cutoffHz = 350.0, q = 0.8),
                lowPass(sampleRate, cutoffHz = 3_200.0, q = 0.8),
            )
        }
    }
}

class AudioBiquadFilter(private var coeffs: AudioBiquadCoefficients) {
    fun updateCoefficients(newCoeffs: AudioBiquadCoefficients) { coeffs = newCoeffs }
    private var z1: Double = 0.0
    private var z2: Double = 0.0

    fun process(input: Double): Double {
        val out = coeffs.b0 * input + z1
        z1 = coeffs.b1 * input - coeffs.a1 * out + z2
        z2 = coeffs.b2 * input - coeffs.a2 * out
        if (!out.isFinite()) {
            reset()
            return 0.0
        }
        return out
    }

    fun reset() { z1 = 0.0; z2 = 0.0 }
}

class AudioNoiseGateEnvelope(
    sampleRate: Int,
    private val threshold: Double = DEFAULT_THRESHOLD,
    private val floorGain: Double = DEFAULT_FLOOR_GAIN,
) {
    private val sr = sampleRate.coerceAtLeast(8_000).toDouble()
    private val envAttack = exp(-1.0 / (0.004 * sr))
    private val envRelease = exp(-1.0 / (0.060 * sr))
    private val gainAttack = exp(-1.0 / (0.005 * sr))
    private val gainRelease = exp(-1.0 / (0.085 * sr))

    private var envelope: Double = 0.0
    private var currentGain: Double = floorGain

    fun nextGain(framePeakNormalized: Double): Double {
        val peak = abs(framePeakNormalized)
        val envCoeff = if (peak > envelope) envAttack else envRelease
        envelope = envCoeff * envelope + (1.0 - envCoeff) * peak
        val targetGain = if (envelope >= threshold) 1.0 else floorGain
        val gainCoeff = if (targetGain > currentGain) gainAttack else gainRelease
        currentGain = gainCoeff * currentGain + (1.0 - gainCoeff) * targetGain
        return currentGain.coerceIn(floorGain, 1.0)
    }

    fun reset() { envelope = 0.0; currentGain = floorGain }

    companion object {
        const val DEFAULT_THRESHOLD: Double = 0.020
        const val DEFAULT_FLOOR_GAIN: Double = 0.08
    }
}
