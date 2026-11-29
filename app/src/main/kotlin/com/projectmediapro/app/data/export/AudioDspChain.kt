package com.projectmediapro.app.data.export

import com.projectmediapro.core.model.AudioBiquadCoefficients
import com.projectmediapro.core.model.AudioBiquadFilter
import com.projectmediapro.core.model.AudioEqPreset
import com.projectmediapro.core.model.AudioNoiseGateEnvelope
import com.projectmediapro.core.model.MuffledSweepConfig
import com.projectmediapro.core.model.MuffledSweepEnvelope
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Shared PCM-16 multi-channel DSP chain (linked-channel Noise Gate -> RBJ Biquad EQ ->
 * optional 24 dB/oct Muffled/Underwater Low-Pass Sweep -> Soft-Knee Anti-Clipping Limiter)
 * consumed 1:1 by both Media3 export ([SoftClipAudioProcessor]) and ExoPlayer live preview
 * ([com.projectmediapro.app.editor.LiveAudioEnhanceProcessor]).
 */
internal class AudioDspChain(
    val sampleRate: Int,
    val channelCount: Int,
    val eqPreset: AudioEqPreset,
    val noiseGateEnabled: Boolean,
    val muffledSweep: MuffledSweepConfig? = null,
) {
    private val safeChannels: Int = channelCount.coerceAtLeast(1)
    private val channelFilters: Array<Array<AudioBiquadFilter>> = run {
        val coeffs = AudioBiquadCoefficients.forPreset(eqPreset, sampleRate)
        if (coeffs.isNotEmpty()) {
            Array(safeChannels) { Array(coeffs.size) { idx -> AudioBiquadFilter(coeffs[idx]) } }
        } else {
            emptyArray()
        }
    }
    private val activeMuffledSweep: MuffledSweepConfig? = muffledSweep?.takeIf { it.isActive }
    private val muffledFilters: Array<Array<AudioBiquadFilter>> = if (activeMuffledSweep != null) {
        val initialCoeffs = AudioBiquadCoefficients.lowPass(
            sampleRate = sampleRate,
            cutoffHz = activeMuffledSweep.cutoffHz.toDouble(),
        )
        // Cascaded 2-stage Butterworth low-pass (24 dB/oct) for a warm, unmistakable underwater tone.
        Array(safeChannels) { Array(2) { AudioBiquadFilter(initialCoeffs) } }
    } else {
        emptyArray()
    }
    private val noiseGate: AudioNoiseGateEnvelope? = if (noiseGateEnabled) {
        AudioNoiseGateEnvelope(sampleRate)
    } else {
        null
    }
    private val frameScratch = DoubleArray(safeChannels)
    private var muffledFramesSinceUpdate: Int = MUFFLED_UPDATE_STRIDE
    private var currentMuffledAmount: Double = 0.0
    private var wasMuffledActive: Boolean = false

    fun matches(
        sampleRate: Int,
        channelCount: Int,
        eqPreset: AudioEqPreset,
        noiseGateEnabled: Boolean,
        muffledSweep: MuffledSweepConfig? = null,
    ): Boolean = this.sampleRate == sampleRate &&
        this.channelCount == channelCount &&
        this.eqPreset == eqPreset &&
        this.noiseGateEnabled == noiseGateEnabled &&
        this.activeMuffledSweep == muffledSweep?.takeIf { it.isActive }

    fun processFrame(
        inputBuffer: ByteBuffer,
        outputBuffer: ByteBuffer,
        gainMultiplier: Double,
        clipTimeMs: Long = -1L,
    ) {
        var framePeak = 0.0
        for (ch in 0 until safeChannels) {
            val norm = inputBuffer.short.toDouble() / 32768.0
            frameScratch[ch] = norm
            val mag = abs(norm)
            if (mag > framePeak) framePeak = mag
        }

        val sweep = activeMuffledSweep
        if (sweep != null && clipTimeMs >= 0L) {
            if (muffledFramesSinceUpdate >= MUFFLED_UPDATE_STRIDE) {
                muffledFramesSinceUpdate = 0
                val amount = MuffledSweepEnvelope.amountAt(clipTimeMs, sweep)
                currentMuffledAmount = amount
                if (amount > MUFFLED_BYPASS_EPSILON) {
                    val cutoffHz = MuffledSweepEnvelope.cutoffHzAt(amount, sweep.cutoffHz, sampleRate)
                    val coeffs = AudioBiquadCoefficients.lowPass(sampleRate, cutoffHz)
                    for (ch in muffledFilters.indices) {
                        muffledFilters[ch][0].updateCoefficients(coeffs)
                        muffledFilters[ch][1].updateCoefficients(coeffs)
                    }
                    wasMuffledActive = true
                } else if (wasMuffledActive) {
                    resetMuffledFilters()
                    wasMuffledActive = false
                }
            }
            muffledFramesSinceUpdate++
        } else {
            currentMuffledAmount = 0.0
        }

        val gateGain = noiseGate?.nextGain(framePeak) ?: 1.0
        val combinedGain = gainMultiplier * gateGain
        val muffleAmount = currentMuffledAmount
        val applyMuffle = sweep != null && muffleAmount > MUFFLED_BYPASS_EPSILON

        for (ch in 0 until safeChannels) {
            var sample = frameScratch[ch]
            if (ch < channelFilters.size) {
                val chain = channelFilters[ch]
                for (i in chain.indices) {
                    sample = chain[i].process(sample)
                }
            }
            if (applyMuffle && ch < muffledFilters.size) {
                val dry = sample
                val wet = muffledFilters[ch][1].process(muffledFilters[ch][0].process(dry))
                // Crossfade cleanly over the bottom 8% of the sweep so returning to normal audio is click-free.
                sample = if (muffleAmount < MUFFLED_DRY_CROSSFADE_THRESHOLD) {
                    val blend = (muffleAmount / MUFFLED_DRY_CROSSFADE_THRESHOLD).coerceIn(0.0, 1.0)
                    dry + (wet - dry) * blend
                } else {
                    wet
                }
            }
            val limited = SoftClipMath.softLimitNormalized(sample * combinedGain)
            val pcm16 = (limited * 32767.0)
                .roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            outputBuffer.putShort(pcm16)
        }
    }

    fun reset() {
        for (chain in channelFilters) {
            for (filter in chain) {
                filter.reset()
            }
        }
        resetMuffledFilters()
        muffledFramesSinceUpdate = MUFFLED_UPDATE_STRIDE
        currentMuffledAmount = 0.0
        wasMuffledActive = false
        noiseGate?.reset()
    }

    private fun resetMuffledFilters() {
        for (chain in muffledFilters) {
            for (filter in chain) {
                filter.reset()
            }
        }
    }

    companion object {
        private const val MUFFLED_UPDATE_STRIDE: Int = 32
        private const val MUFFLED_BYPASS_EPSILON: Double = 0.001
        private const val MUFFLED_DRY_CROSSFADE_THRESHOLD: Double = 0.08
    }
}
