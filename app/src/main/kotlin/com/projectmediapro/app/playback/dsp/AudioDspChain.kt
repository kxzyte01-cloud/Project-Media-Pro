package com.projectmediapro.app.playback.dsp


import com.projectmediapro.app.playback.PlaybackSanitize
import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.SpeedRampPreset
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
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
 * fades, ducking) happens inside the chain so preview and export are bit-comparable; player
 * volume is reserved for monitoring-only concerns (master mute, focus duck).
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
) {
    val safeVoiceDenoiseStrength: Float
        get() = if (voiceDenoiseStrength.isFinite()) voiceDenoiseStrength.coerceIn(0f, 1f) else 0f
    val safePitchSemitones: Float
        get() = if (pitchSemitones.isFinite()) pitchSemitones.coerceIn(-24f, 24f) else 0f
    val safePlaybackSpeed: Float
        get() = if (playbackSpeed.isFinite() && playbackSpeed > 0.05f) playbackSpeed.coerceIn(0.1f, 8f) else 1f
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
            !noiseGateEnabled &&
            activeSweep == null &&
            !autoDuckEnabled &&
            duckTargetGain >= 0.999f &&
            safeVoiceDenoiseStrength <= 0.001f &&
            !needsPitchShifter


    fun structuralKey(): List<Any?> = listOf(
        eqPreset, noiseGateEnabled, activeSweep?.mode, activeSweep?.cutoffHz,
        activeSweep?.customStartMs, activeSweep?.customEndMs,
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
 * Shared real-time DSP chain: RBJ EQ cascade → noise gate → windowed 24 dB/oct muffled sweep
 * (dry/wet crossfade, state-continuous retune) → volume × boost → soft-knee limiter →
 * sample-accurate fades × smoothly-tracked duck gain. Pure JVM, allocation-free per frame.
 */
class AudioDspChain(
    private val sampleRate: Int,
    private val channelCount: Int,
    initialConfig: AudioDspConfig,
) {
    private var config = initialConfig
    private val eqStages: List<Biquad> = buildEqStages(sampleRate, channelCount, initialConfig.eqPreset)
    private val sweepStages: List<Biquad> = List(Biquad.BUTTERWORTH_Q4.size) { stage ->
        Biquad(
            Biquad.lowPass(sampleRate, DspMuffledSweep.OPEN_CUTOFF_HZ, Biquad.BUTTERWORTH_Q4[stage]),
            channelCount,
        )
    }
    private var tunedSweepCutoff: Float = DspMuffledSweep.OPEN_CUTOFF_HZ
    private var framesSinceTune: Int = 0
    private val frameScratch: FloatArray = FloatArray(channelCount.coerceAtLeast(0))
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


    private val gateAttackCoeff = coeff(0.005f)
    private val gateReleaseCoeff = coeff(0.120f)
    private val gateGainCoeff = coeff(0.020f)
    private val gateHoldCount = (sampleRate * 0.060f).toInt().coerceAtLeast(1)
    private val gateThreshold = 0.005623f // -45 dBFS
    private val duckAttackCoeff = coeff(0.080f)
    private val duckReleaseCoeff = coeff(0.300f)


    private fun coeff(tauSeconds: Float): Float {
        val denom = sampleRate.coerceAtLeast(1).toDouble() * tauSeconds.coerceAtLeast(1e-4f)
        return exp(-1.0 / denom).toFloat()
    }


    fun matches(sampleRate: Int, channelCount: Int, candidate: AudioDspConfig): Boolean =
        this.sampleRate == sampleRate &&
            this.channelCount == channelCount &&
            config.structuralKey() == candidate.structuralKey()


    /** Cheap per-buffer gain refresh; never rebuilds filters. */
    fun updateGains(candidate: AudioDspConfig) {
        config = candidate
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
        tunedSweepCutoff = DspMuffledSweep.OPEN_CUTOFF_HZ
        framesSinceTune = 64
        denoiser?.reset()
        pitchShifter?.reset()
    }


    /** Releases native JNI denoiser and pitch-shifter resources; safe to call multiple times. */
    fun release() {
        denoiser?.close()
        denoiser = null
        pitchShifter?.close()
        pitchShifter = null
    }


    /**
     * Batch-processes [frameCount] interleaved 16-bit PCM frames with single JNI crossings for
     * offline voice denoising and formant-preserving pitch shifting before sample-accurate EQ,
     * gate, sweep, fades, and soft-knee limiting.
     */
    fun processBuffer(
        input: ByteBuffer,
        output: ByteBuffer,
        frameCount: Int,
        startFrameIndex: Long,
        framesPerTimelineMs: Double,
    ) {
        if (frameCount <= 0) return
        val activeDenoiser = denoiser
        val denoiseStrength = config.safeVoiceDenoiseStrength
        val runDenoise = activeDenoiser != null && denoiseStrength > 0.001f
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
            activeDenoiser?.processInterleaved(buf, frameCount, denoiseStrength)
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
        val volume = if (config.muted) 0f else PlaybackSanitize.volume(config.volume)
        val boost = PlaybackSanitize.boost(config.boost)
        val fade = fadeGainAt(timeMs)
        val sweep = config.activeSweep
        val wet = if (sweep != null) sweepEnvelopeAt(sweep, timeMs) else 0f
        if (sweep != null) maybeRetuneSweep(sweep, wet)
        val duckTarget = config.duckTargetGain.coerceIn(0f, 1f)
        val duckCoeff = if (duckTarget < duckGain) duckAttackCoeff else duckReleaseCoeff
        var framePeak = 0f
        val dry = frameScratch
        for (ch in 0 until channelCount) {
            var x = input.short.toFloat() / 32768f
            for (stage in eqStages) x = stage.process(x, ch)
            dry[ch] = x
            val a = abs(x)
            if (a > framePeak) framePeak = a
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
        val postGain = volume * boost * fade * gateGain * duckGain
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


    private fun processFrameFromFloat(src: FloatArray, offset: Int, output: ByteBuffer, timeMs: Long) {
        val volume = if (config.muted) 0f else PlaybackSanitize.volume(config.volume)
        val boost = PlaybackSanitize.boost(config.boost)
        val fade = fadeGainAt(timeMs)
        val sweep = config.activeSweep
        val wet = if (sweep != null) sweepEnvelopeAt(sweep, timeMs) else 0f
        if (sweep != null) maybeRetuneSweep(sweep, wet)
        val duckTarget = config.duckTargetGain.coerceIn(0f, 1f)
        val duckCoeff = if (duckTarget < duckGain) duckAttackCoeff else duckReleaseCoeff
        var framePeak = 0f
        val dry = frameScratch
        for (ch in 0 until channelCount) {
            var x = src[offset + ch]
            for (stage in eqStages) x = stage.process(x, ch)
            dry[ch] = x
            val a = abs(x)
            if (a > framePeak) framePeak = a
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
        val postGain = volume * boost * fade * gateGain * duckGain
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
        fun buildEqStages(sampleRate: Int, channels: Int, preset: DspEqPreset): List<Biquad> {
            val stages = ArrayList<Biquad>(2)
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
            return stages
        }
    }
}
