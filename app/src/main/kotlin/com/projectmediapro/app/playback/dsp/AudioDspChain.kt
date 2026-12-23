package com.projectmediapro.app.playback.dsp


import com.projectmediapro.app.playback.PlaybackSanitize
import com.projectmediapro.core.model.AudioEnhanceConfig
import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.SpeedRampPreset
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh


enum class DspEqPreset { NONE, VOCAL_CLARITY, BASS_BOOST, BRIGHT, WARM, PODCAST }


enum class DspSweepMode { OFF, INTRO, MIDDLE, FULL, CUSTOM }


/** Windowed 24 dB/oct muffled/underwater low-pass sweep with click-free equal crossfade. */
data class DspMuffledSweep(
    val mode: DspSweepMode = DspSweepMode.OFF,
    val customStartMs: Long = 0L,
    val customEndMs: Long = 0L,
    val cutoffHz: Float = DEFAULT_CUTOFF_HZ,
) {
    val isActive: Boolean get() = mode != DspSweepMode.OFF


    fun sanitized(): DspMuffledSweep = copy(
        cutoffHz = if (cutoffHz.isFinite()) cutoffHz.coerceIn(120f, 8_000f) else DEFAULT_CUTOFF_HZ,
        customStartMs = customStartMs.coerceAtLeast(0L),
        customEndMs = customEndMs.coerceAtLeast(0L),
    )


    fun windowFor(clipDurationMs: Long): Pair<Long, Long> {
        val dur = clipDurationMs.coerceAtLeast(1L)
        return when (mode) {
            DspSweepMode.OFF -> 0L to 0L
            DspSweepMode.INTRO -> 0L to min(6_000L, max(1L, dur / 4L))
            DspSweepMode.MIDDLE -> (dur * 35L / 100L) to (dur * 65L / 100L)
            DspSweepMode.FULL -> 0L to dur
            DspSweepMode.CUSTOM -> {
                val start = customStartMs.coerceIn(0L, dur)
                val end = customEndMs.coerceIn(start, dur)
                start to end
            }
        }
    }


    companion object {
        const val DEFAULT_CUTOFF_HZ: Float = 900f
        const val RAMP_MS: Long = 250L
        const val OPEN_CUTOFF_HZ: Float = 18_000f
    }
}


/**
 * Canonical 1:1 preview/export DSP snapshot. ALL clip gain staging (volume, mute, boost,
 * fades, ducking, graphic EQ, compression, loudness normalization, stereo width) happens inside
 * the chain so preview and export are bit-comparable; player volume is reserved for
 * monitoring-only concerns (master mute, focus duck).
 */
data class AudioDspConfig(
    val volume: Float = 1f,
    val muted: Boolean = false,
    val boost: Float = 1f,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val clipDurationMs: Long = 0L,
    val eqPreset: DspEqPreset = DspEqPreset.NONE,
    val noiseGateEnabled: Boolean = false,
    val sweep: DspMuffledSweep? = null,
    val autoDuckEnabled: Boolean = false,
    val duckTargetGain: Float = 1f,
    val voiceDenoiseStrength: Float = 0f,
    val pitchSemitones: Float = 0f,
    val formantPreserve: Boolean = true,
    val preservePitch: Boolean = true,
    val playbackSpeed: Float = 1f,
    val speedRamp: SpeedRampPreset = SpeedRampPreset.NONE,
    val eqBandsDb: List<Float> = emptyList(),
    val compressorStrength: Float = 0f,
    val loudnessNormalizeEnabled: Boolean = false,
    val stereoWidth: Float = 1f,
) {
    val safeVoiceDenoiseStrength: Float
        get() = if (voiceDenoiseStrength.isFinite()) voiceDenoiseStrength.coerceIn(0f, 1f) else 0f
    val safePitchSemitones: Float
        get() = if (pitchSemitones.isFinite()) pitchSemitones.coerceIn(-24f, 24f) else 0f
    val safePlaybackSpeed: Float
        get() = if (playbackSpeed.isFinite() && playbackSpeed > 0.05f) playbackSpeed.coerceIn(0.1f, 8f) else 1f
    val safeEqBandsDb: List<Float>
        get() = if (eqBandsDb.isEmpty()) {
            emptyList()
        } else {
            List(AudioEnhanceConfig.GRAPHIC_EQ_BAND_COUNT) { idx ->
                val raw = eqBandsDb.getOrElse(idx) { 0f }
                if (raw.isFinite()) {
                    raw.coerceIn(-AudioEnhanceConfig.MAX_EQ_BAND_DB, AudioEnhanceConfig.MAX_EQ_BAND_DB)
                } else {
                    0f
                }
            }
        }
    val hasActiveGraphicEq: Boolean
        get() = safeEqBandsDb.any { abs(it) > 0.05f }
    val safeCompressorStrength: Float
        get() = if (compressorStrength.isFinite()) compressorStrength.coerceIn(0f, 1f) else 0f
    val safeStereoWidth: Float
        get() = if (stereoWidth.isFinite()) stereoWidth.coerceIn(0f, AudioEnhanceConfig.MAX_STEREO_WIDTH) else 1f
    val needsPitchShifter: Boolean
        get() = abs(safePitchSemitones) > 0.05f ||
            (!preservePitch && (abs(safePlaybackSpeed - 1f) > 0.01f || speedRamp != SpeedRampPreset.NONE))
    val activeSweep: DspMuffledSweep?
        get() = sweep?.sanitized()?.takeIf { it.isActive }

    /** Effective pitch shift in semitones at clip-relative [timeMs], combining user pitch + tape-speed sweep. */
    fun effectivePitchAtMs(timeMs: Long): Float {
        val speedOffset = if (preservePitch) {
            0f
        } else {
            val speedAtTime = if (speedRamp != SpeedRampPreset.NONE && clipDurationMs > 0L) {
                SpeedRampEvaluator.speedAt(
                    preset = speedRamp,
                    sourceTimeUs = timeMs.coerceIn(0L, clipDurationMs) * 1_000L,
                    sourceDurationUs = clipDurationMs * 1_000L,
                )
            } else {
                safePlaybackSpeed
            }
            (12.0 * ln(speedAtTime.toDouble().coerceIn(0.1, 8.0)) / ln(2.0)).toFloat()
        }
        return (safePitchSemitones + speedOffset).coerceIn(-24f, 24f)
    }

    val isPassthrough: Boolean
        get() = !muted &&
            PlaybackSanitize.volume(volume) >= 0.999f &&
            PlaybackSanitize.boost(boost) <= 1.001f &&
            fadeInMs <= 0L && fadeOutMs <= 0L &&
            eqPreset == DspEqPreset.NONE &&
            !hasActiveGraphicEq &&
            safeCompressorStrength <= 0.001f &&
            !loudnessNormalizeEnabled &&
            abs(safeStereoWidth - 1f) <= 0.01f &&
            !noiseGateEnabled &&
            activeSweep == null &&
            !autoDuckEnabled &&
            duckTargetGain >= 0.999f &&
            safeVoiceDenoiseStrength <= 0.001f &&
            !needsPitchShifter


    fun structuralKey(): List<Any?> = listOf(
        eqPreset,
        if (hasActiveGraphicEq) safeEqBandsDb else emptyList(),
        safeCompressorStrength > 0.001f,
        loudnessNormalizeEnabled,
        abs(safeStereoWidth - 1f) > 0.01f,
        noiseGateEnabled,
        activeSweep?.mode,
        activeSweep?.cutoffHz,
        activeSweep?.customStartMs,
        activeSweep?.customEndMs,
        safeVoiceDenoiseStrength > 0.001f,
        needsPitchShifter,
    )
}


/** Soft-knee limiter applied after boost: transparent below the knee, asymptotic to ±1 above. */
object SoftKneeLimiter {
    const val KNEE_START: Float = 0.7f


    fun process(x: Float): Float {
        val a = abs(x)
        if (a <= KNEE_START) return x
        val span = 1f - KNEE_START
        val compressed = KNEE_START + span * tanh((a - KNEE_START) / span)
        return if (x >= 0f) compressed else -compressed
    }
}


/**
 * Shared real-time DSP chain: RBJ preset + 10-band graphic EQ cascade → dynamic range
 * compressor → EBU/RMS loudness normalizer → M/S stereo widener → noise gate → windowed
 * 24 dB/oct muffled sweep (dry/wet crossfade, state-continuous retune) → volume × boost →
 * soft-knee limiter → sample-accurate fades × smoothly-tracked duck gain.
 * Pure JVM, allocation-free per frame.
 */
class AudioDspChain(
    private val sampleRate: Int,
    private val channelCount: Int,
    initialConfig: AudioDspConfig,
) {
    private var config = initialConfig
    private var cachedSweep: DspMuffledSweep? = initialConfig.activeSweep
    private val eqStages: List<Biquad> = buildEqStages(
        sampleRate = sampleRate,
        channels = channelCount,
        preset = initialConfig.eqPreset,
        graphicEqBandsDb = initialConfig.safeEqBandsDb,
    )
    private val sweepStages: List<Biquad> = List(Biquad.BUTTERWORTH_Q4.size) { stage ->
        Biquad(
            Biquad.lowPass(sampleRate, DspMuffledSweep.OPEN_CUTOFF_HZ, Biquad.BUTTERWORTH_Q4[stage]),
            channelCount,
        )
    }
    private var tunedSweepCutoff: Float = DspMuffledSweep.OPEN_CUTOFF_HZ
    private var framesSinceTune: Int = 0
    private val frameScratch: FloatArray = FloatArray(channelCount.coerceAtLeast(0))
    private val neuralModelPath: String? = NeuralVoiceDenoiserRegistry.currentModelPath()
    private var neuralDenoiser: NeuralVoiceDenoiser? = if (
        initialConfig.safeVoiceDenoiseStrength > 0.001f && neuralModelPath != null
    ) {
        NeuralVoiceDenoiser(sampleRate, channelCount, modelFile = neuralModelPath?.let(::File)).takeIf { it.isReady }
    } else {
        null
    }
    private var denoiser: NativeVoiceDenoiser? = if (initialConfig.safeVoiceDenoiseStrength > 0.001f) {
        NativeVoiceDenoiser(sampleRate, channelCount)
    } else {
        null
    }
    private var pitchShifter: NativePitchShifter? = if (initialConfig.needsPitchShifter) {
        NativePitchShifter(sampleRate, channelCount)
    } else {
        null
    }
    private var nativeScratch: FloatArray = FloatArray(0)


    private var gateEnv: Float = 0f
    private var gateGain: Float = 1f
    private var gateHoldSamples: Int = 0
    private var duckGain: Float = if (initialConfig.autoDuckEnabled) 1f else initialConfig.duckTargetGain.coerceIn(0f, 1f)
    private var compEnv: Float = 0f
    private var normRmsSq: Float = 0f
    private var normGain: Float = 1f


    private val gateAttackCoeff = coeff(0.005f)
    private val gateReleaseCoeff = coeff(0.120f)
    private val gateGainCoeff = coeff(0.020f)
    private val gateHoldCount = (sampleRate * 0.060f).toInt().coerceAtLeast(1)
    private val gateThreshold = 0.005623f // -45 dBFS
    private val duckAttackCoeff = coeff(0.080f)
    private val duckReleaseCoeff = coeff(0.300f)
    private val compAttackCoeff = coeff(0.010f)
    private val compReleaseCoeff = coeff(0.120f)
    private val normRmsCoeff = coeff(0.400f)
    private val normGainCoeff = coeff(0.250f)


    private fun coeff(tauSeconds: Float): Float {
        val denom = sampleRate.coerceAtLeast(1).toDouble() * tauSeconds.coerceAtLeast(1e-4f)
        return exp(-1.0 / denom).toFloat()
    }


    fun matches(sampleRate: Int, channelCount: Int, candidate: AudioDspConfig): Boolean =
        this.sampleRate == sampleRate &&
            this.channelCount == channelCount &&
            this.neuralModelPath == NeuralVoiceDenoiserRegistry.currentModelPath() &&
            config.structuralKey() == candidate.structuralKey()


    /** Cheap per-buffer gain refresh; never rebuilds filters. */
    fun updateGains(candidate: AudioDspConfig) {
        config = candidate
        cachedSweep = candidate.activeSweep
    }


    fun reset() {
        for (stage in eqStages) stage.reset()
        for (stage in sweepStages.indices) {
            sweepStages[stage].retune(
                Biquad.lowPass(sampleRate, DspMuffledSweep.OPEN_CUTOFF_HZ, Biquad.BUTTERWORTH_Q4[stage]),
            )
            sweepStages[stage].reset()
        }
        gateEnv = 0f; gateGain = 1f; gateHoldSamples = 0
        duckGain = if (config.autoDuckEnabled) 1f else config.duckTargetGain.coerceIn(0f, 1f)
        compEnv = 0f
        normRmsSq = 0f
        normGain = 1f
        tunedSweepCutoff = DspMuffledSweep.OPEN_CUTOFF_HZ
        framesSinceTune = 64
        neuralDenoiser?.reset()
        denoiser?.reset()
        pitchShifter?.reset()
    }


    /** Releases native JNI denoiser and pitch-shifter resources; safe to call multiple times. */
    fun release() {
        neuralDenoiser?.close()
        neuralDenoiser = null
        denoiser?.close()
        denoiser = null
        pitchShifter?.close()
        pitchShifter = null
    }


    /**
     * Batch-processes [frameCount] interleaved 16-bit PCM frames with single JNI crossings for
     * offline voice denoising and formant-preserving pitch shifting before sample-accurate EQ,
     * dynamics, stereo widening, gate, sweep, fades, and soft-knee limiting.
     */
    fun processBuffer(
        input: ByteBuffer,
        output: ByteBuffer,
        frameCount: Int,
        startFrameIndex: Long,
        framesPerTimelineMs: Double,
    ) {
        if (frameCount <= 0) return
        val activeNeuralDenoiser = neuralDenoiser
        val activeDenoiser = denoiser
        val denoiseStrength = config.safeVoiceDenoiseStrength
        val runDenoise = (activeNeuralDenoiser != null || activeDenoiser != null) && denoiseStrength > 0.001f
        val activePitch = pitchShifter
        val midTimeMs = ((startFrameIndex + frameCount / 2).toDouble() / framesPerTimelineMs).toLong()
        val effectiveSemi = if (activePitch != null) config.effectivePitchAtMs(midTimeMs) else 0f
        val runPitch = activePitch != null && config.needsPitchShifter
        if (!runDenoise && !runPitch) {
            for (f in 0 until frameCount) {
                val timeMs = ((startFrameIndex + f).toDouble() / framesPerTimelineMs).toLong()
                processFrame(input, output, timeMs)
            }
            return
        }
        val totalSamples = frameCount * channelCount
        if (nativeScratch.size < totalSamples) {
            nativeScratch = FloatArray(totalSamples)
        }
        val buf = nativeScratch
        for (i in 0 until totalSamples) {
            buf[i] = input.short.toFloat() / 32768f
        }
        if (runDenoise) {
            val handledByNeural = activeNeuralDenoiser?.processInterleaved(buf, frameCount, denoiseStrength) == true
            if (!handledByNeural) {
                activeDenoiser?.processInterleaved(buf, frameCount, denoiseStrength)
            }
        }
        if (runPitch) {
            val useFormant = if (config.preservePitch) config.formantPreserve else false
            activePitch?.processInterleaved(buf, frameCount, effectiveSemi, useFormant)
        }
        for (f in 0 until frameCount) {
            val timeMs = ((startFrameIndex + f).toDouble() / framesPerTimelineMs).toLong()
            processFrameFromFloat(buf, f * channelCount, output, timeMs)
        }
    }


    fun processFrame(input: ByteBuffer, output: ByteBuffer, timeMs: Long) {
        val dry = frameScratch
        for (ch in 0 until channelCount) {
            dry[ch] = input.short.toFloat() / 32768f
        }
        processDryFrame(output, timeMs)
    }


    private fun processFrameFromFloat(src: FloatArray, offset: Int, output: ByteBuffer, timeMs: Long) {
        val dry = frameScratch
        for (ch in 0 until channelCount) {
            dry[ch] = src[offset + ch]
        }
        processDryFrame(output, timeMs)
    }


    private fun processDryFrame(output: ByteBuffer, timeMs: Long) {
        val volume = if (config.muted) 0f else PlaybackSanitize.volume(config.volume)
        val boost = PlaybackSanitize.boost(config.boost)
        val fade = fadeGainAt(timeMs)
        val sweep = cachedSweep
        val wet = if (sweep != null) sweepEnvelopeAt(sweep, timeMs) else 0f
        if (sweep != null) maybeRetuneSweep(sweep, wet)
        val duckTarget = config.duckTargetGain.coerceIn(0f, 1f)
        val duckCoeff = if (duckTarget < duckGain) duckAttackCoeff else duckReleaseCoeff
        val compStrength = config.safeCompressorStrength
        val width = config.safeStereoWidth

        var framePeak = 0f
        var frameSumSq = 0f
        val dry = frameScratch
        for (ch in 0 until channelCount) {
            val raw = dry[ch]
            var x = if (raw.isFinite()) raw else 0f
            for (stage in eqStages) x = stage.process(x, ch)
            dry[ch] = x
            val a = abs(x)
            if (a > framePeak) framePeak = a
            frameSumSq += x * x
        }

        // Dynamic range compressor (10 ms attack / 120 ms release + gentle auto makeup).
        val compGain = if (compStrength > 0.001f) {
            val envCoeff = if (framePeak > compEnv) compAttackCoeff else compReleaseCoeff
            compEnv = envCoeff * compEnv + (1f - envCoeff) * framePeak
            val thresholdDb = -12f - 16f * compStrength
            val ratio = 1f + 5f * compStrength
            val envDb = 20f * log10(max(compEnv, 1e-6f))
            val reductionDb = if (envDb > thresholdDb) {
                (envDb - thresholdDb) * (1f - 1f / ratio)
            } else {
                0f
            }
            val makeupDb = (-thresholdDb - 12f) * 0.25f * compStrength
            10f.pow((makeupDb - reductionDb) / 20f)
        } else {
            1f
        }

        // Adaptive EBU/RMS loudness normalizer targeting -14 LUFS-equivalent RMS (0.20f),
        // silence-floor gated on instantaneous frame RMS (-45 dBFS) so silence never ramps gain up.
        val activeNormGain = if (config.loudnessNormalizeEnabled) {
            val meanSq = frameSumSq / channelCount.coerceAtLeast(1)
            val instRms = sqrt(max(meanSq, 0f))
            if (instRms > NORM_SILENCE_FLOOR) {
                normRmsSq = if (normRmsSq <= 1e-8f) {
                    meanSq
                } else {
                    normRmsCoeff * normRmsSq + (1f - normRmsCoeff) * meanSq
                }
                val rms = sqrt(max(normRmsSq, 1e-8f))
                val target = (NORM_TARGET_RMS / rms).coerceIn(NORM_MIN_GAIN, NORM_MAX_GAIN)
                normGain = normGainCoeff * normGain + (1f - normGainCoeff) * target
            }
            normGain
        } else {
            1f
        }

        // Mid/Side stereo widener (graceful no-op on mono clips).
        if (channelCount >= 2 && abs(width - 1f) > 0.01f) {
            val mid = 0.5f * (dry[0] + dry[1])
            val side = 0.5f * (dry[0] - dry[1]) * width
            dry[0] = mid + side
            dry[1] = mid - side
        }

        gateEnv = if (framePeak > gateEnv) {
            gateAttackCoeff * gateEnv + (1f - gateAttackCoeff) * framePeak
        } else {
            gateReleaseCoeff * gateEnv + (1f - gateReleaseCoeff) * framePeak
        }
        if (gateEnv > gateThreshold) gateHoldSamples = gateHoldCount
        else if (gateHoldSamples > 0) gateHoldSamples--
        val gateTarget = if (!config.noiseGateEnabled || gateHoldSamples > 0) 1f else 0f
        gateGain = gateGainCoeff * gateGain + (1f - gateGainCoeff) * gateTarget
        duckGain = duckCoeff * duckGain + (1f - duckCoeff) * duckTarget

        val postGain = volume * boost * compGain * activeNormGain * fade * gateGain * duckGain
        for (ch in 0 until channelCount) {
            var x = dry[ch]
            if (sweep != null) {
                var wetSample = x
                for (stage in sweepStages) wetSample = stage.process(wetSample, ch)
                x = x * (1f - wet) + wetSample * wet
            }
            val y = SoftKneeLimiter.process(x * postGain)
            val pcm = (y * 32767f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            output.putShort(pcm.toShort())
        }
        framesSinceTune++
    }


    /**
     * Block convenience exercised by the unit-test suite (AudioDspChainTest); identical math to
     * [processBuffer] at constant timeline speed 1.0 (real-time frames per wall ms). The
     * production export path injects this chain via [LiveAudioEnhanceProcessor] as a Media3
     * AudioProcessor instead; if this block API is ever reused for ramped/variable-speed export
     * mixing, wire the playback-speed frames-per-timeline-ms scaling first.
     */
    fun processBlock(input: ShortArray, output: ShortArray, frameCount: Int, startTimeMs: Long) {
        val inBuf = ByteBuffer.allocate(frameCount * channelCount * 2)
            .order(java.nio.ByteOrder.nativeOrder())
        val outBuf = ByteBuffer.allocate(frameCount * channelCount * 2)
            .order(java.nio.ByteOrder.nativeOrder())
        for (i in 0 until frameCount * channelCount) inBuf.putShort(input[i])
        inBuf.flip()
        val framesPerMs = sampleRate.toDouble() / 1_000.0
        val startFrame = (startTimeMs.toDouble() * framesPerMs).toLong()
        processBuffer(inBuf, outBuf, frameCount, startFrame, framesPerMs)
        outBuf.flip()
        for (i in 0 until frameCount * channelCount) output[i] = outBuf.short
    }


    private fun maybeRetuneSweep(sweep: DspMuffledSweep, wet: Float) {
        if (framesSinceTune < 64) return
        val target = DspMuffledSweep.OPEN_CUTOFF_HZ +
            (sweep.cutoffHz - DspMuffledSweep.OPEN_CUTOFF_HZ) * wet
        if (abs(target - tunedSweepCutoff) < 40f) return
        for (stage in sweepStages.indices) {
            sweepStages[stage].retune(
                Biquad.lowPass(sampleRate, target, Biquad.BUTTERWORTH_Q4[stage]),
            )
        }
        tunedSweepCutoff = target
        framesSinceTune = 0
    }


    private fun fadeGainAt(timeMs: Long): Float {
        val dur = config.clipDurationMs
        var gain = 1f
        val fadeIn = config.fadeInMs.coerceAtLeast(0L)
        val fadeOut = config.fadeOutMs.coerceAtLeast(0L)
        if (fadeIn > 0L) gain *= smoothstep(0f, fadeIn.toFloat(), timeMs.toFloat())
        if (fadeOut > 0L && dur > 0L) {
            gain *= 1f - smoothstep((dur - fadeOut).toFloat(), dur.toFloat(), timeMs.toFloat())
        }
        return gain
    }


    private fun sweepEnvelopeAt(sweep: DspMuffledSweep, timeMs: Long): Float {
        val (start, end) = sweep.windowFor(config.clipDurationMs)
        if (end <= start) return 0f
        val ramp = min(DspMuffledSweep.RAMP_MS.toFloat(), (end - start) / 2f)
        val t = timeMs.toFloat()
        val rise = smoothstep(start.toFloat(), start + ramp, t)
        val fall = 1f - smoothstep(end - ramp, end.toFloat(), t)
        return (rise * fall).coerceIn(0f, 1f)
    }


    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }


    companion object {
        private const val GRAPHIC_EQ_Q: Float = 1.414f
        private const val NORM_TARGET_RMS: Float = 0.20f // ~ -14 dBFS / -14 LUFS equivalent
        private const val NORM_SILENCE_FLOOR: Float = 0.005623f // -45 dBFS
        private const val NORM_MIN_GAIN: Float = 0.25f // -12 dB
        private const val NORM_MAX_GAIN: Float = 4.0f // +12 dB

        fun buildEqStages(sampleRate: Int, channels: Int, preset: DspEqPreset): List<Biquad> =
            buildEqStages(sampleRate, channels, preset, emptyList())

        fun buildEqStages(
            sampleRate: Int,
            channels: Int,
            preset: DspEqPreset,
            graphicEqBandsDb: List<Float>,
        ): List<Biquad> {
            val stages = ArrayList<Biquad>(2 + AudioEnhanceConfig.GRAPHIC_EQ_BAND_COUNT)
            when (preset) {
                DspEqPreset.NONE -> Unit
                DspEqPreset.VOCAL_CLARITY -> {
                    stages.add(Biquad(Biquad.highPass(sampleRate, 80f, 0.707f), channels))
                    stages.add(Biquad(Biquad.highShelf(sampleRate, 3_000f, 4f), channels))
                }
                DspEqPreset.BASS_BOOST -> {
                    stages.add(Biquad(Biquad.lowShelf(sampleRate, 120f, 6f), channels))
                }
                DspEqPreset.BRIGHT -> {
                    stages.add(Biquad(Biquad.highShelf(sampleRate, 6_000f, 5f), channels))
                }
                DspEqPreset.WARM -> {
                    stages.add(Biquad(Biquad.lowShelf(sampleRate, 200f, 3f), channels))
                    stages.add(Biquad(Biquad.highShelf(sampleRate, 8_000f, -2f), channels))
                }
                DspEqPreset.PODCAST -> {
                    stages.add(Biquad(Biquad.highPass(sampleRate, 100f, 0.707f), channels))
                    stages.add(Biquad(Biquad.peaking(sampleRate, 2_500f, 3f, 1.0f), channels))
                }
            }
            val nyquistSafeHz = sampleRate.coerceAtLeast(8_000) * 0.45f
            val freqs = AudioEnhanceConfig.GRAPHIC_EQ_FREQUENCIES_HZ
            for (i in 0 until min(graphicEqBandsDb.size, freqs.size)) {
                val db = graphicEqBandsDb[i]
                val freqHz = freqs[i]
                if (db.isFinite() && abs(db) > 0.05f && freqHz < nyquistSafeHz) {
                    stages.add(Biquad(Biquad.peaking(sampleRate, freqHz, db, GRAPHIC_EQ_Q), channels))
                }
            }
            return stages
        }
    }
}
