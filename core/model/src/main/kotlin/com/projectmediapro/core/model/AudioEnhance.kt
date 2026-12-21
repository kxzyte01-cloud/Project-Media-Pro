package com.projectmediapro.core.model

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.cos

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


@Serializable
data class AudioEnhanceConfig(
    val eqPreset: AudioEqPreset = AudioEqPreset.NONE,
    val noiseGateEnabled: Boolean = false,
    val autoDuckMusicEnabled: Boolean = false,
    val muffledSweep: MuffledSweepConfig? = null,
    val voiceDenoiseStrength: Float = 0f,
    val pitchSemitones: Float = 0f,
    val formantPreserve: Boolean = true,
    val eqBandsDb: List<Float> = emptyList(),
    val compressorStrength: Float = 0f,
    val loudnessNormalizeEnabled: Boolean = false,
    val stereoWidth: Float = 1f,
) {
    val safeVoiceDenoiseStrength: Float
        get() = if (voiceDenoiseStrength.isFinite()) voiceDenoiseStrength.coerceIn(0f, 1f) else 0f

    val safePitchSemitones: Float
        get() = if (pitchSemitones.isFinite()) pitchSemitones.coerceIn(-12f, 12f) else 0f

    val safeEqBandsDb: List<Float>
        get() = if (eqBandsDb.isEmpty()) {
            emptyList()
        } else {
            List(GRAPHIC_EQ_BAND_COUNT) { idx ->
                val raw = eqBandsDb.getOrElse(idx) { 0f }
                if (raw.isFinite()) raw.coerceIn(-MAX_EQ_BAND_DB, MAX_EQ_BAND_DB) else 0f
            }
        }

    val hasActiveGraphicEq: Boolean
        get() = safeEqBandsDb.any { kotlin.math.abs(it) > 0.05f }

    val safeCompressorStrength: Float
        get() = if (compressorStrength.isFinite()) compressorStrength.coerceIn(0f, 1f) else 0f

    val safeStereoWidth: Float
        get() = if (stereoWidth.isFinite()) stereoWidth.coerceIn(0f, MAX_STEREO_WIDTH) else 1f

    val isIdentity: Boolean
        get() = eqPreset == AudioEqPreset.NONE &&
            !noiseGateEnabled &&
            !autoDuckMusicEnabled &&
            muffledSweep?.isActive != true &&
            safeVoiceDenoiseStrength <= 0.001f &&
            kotlin.math.abs(safePitchSemitones) <= 0.05f &&
            !hasActiveGraphicEq &&
            safeCompressorStrength <= 0.001f &&
            !loudnessNormalizeEnabled &&
            kotlin.math.abs(safeStereoWidth - 1f) <= 0.01f

    fun sanitized(): AudioEnhanceConfig = copy(
        voiceDenoiseStrength = safeVoiceDenoiseStrength,
        pitchSemitones = safePitchSemitones,
        muffledSweep = muffledSweep?.sanitized()?.takeIf { it.isActive },
        eqBandsDb = if (hasActiveGraphicEq) safeEqBandsDb else emptyList(),
        compressorStrength = safeCompressorStrength,
        stereoWidth = safeStereoWidth,
    )

    companion object {
        const val GRAPHIC_EQ_BAND_COUNT: Int = 10
        const val MAX_EQ_BAND_DB: Float = 12f
        const val MAX_STEREO_WIDTH: Float = 2f
        val GRAPHIC_EQ_FREQUENCIES_HZ: FloatArray = floatArrayOf(
            31f, 62f, 125f, 250f, 500f, 1_000f, 2_000f, 4_000f, 8_000f, 16_000f,
        )
        val GRAPHIC_EQ_LABELS: List<String> = listOf(
            "31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k",
        )
    }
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
            if (currentEnd > Long.MAX_VALUE - MERGE_GAP_MS || nextStart <= currentEnd + MERGE_GAP_MS) {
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
