package com.projectmediapro.core.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin, zero-dependency spectral audio DSP engine inspired by librosa
 * (ISC License, compatible with GNU GPL-3.0):
 * 1. Radix-2 Cooley-Tukey FFT/IFFT with centered Hann COLA overlap-add.
 * 2. Log-compressed multi-band spectral flux onset envelope (`librosa.onset.onset_strength`).
 * 3. Tempo estimation + Ellis (2007) dynamic-programming beat tracker (`librosa.beat.beat_track`).
 * 4. Streaming O(1)-memory Harmonic-Percussive Source Separation (`librosa.decompose.hpss`) via
 *    ring-buffer time/frequency median filtering + Wiener soft masking (~55 KB heap at any length).
 * 5. Relative `top_db` adaptive silence threshold (`librosa.effects.split`).
 */
enum class BeatDetectionMode {
    ALL_BEATS,
    STRONG_DOWNBEATS,
    HALF_TIME,
    BASS_DROPS,
}

enum class BeatSensitivity {
    LOW,
    BALANCED,
    HIGH,
}

data class BeatTrackingResult(
    val bpm: Float,
    val beatTimesMs: List<Long>,
    val beatStrengths: List<Float>,
)

object SpectralAudioEngine {
    internal const val FFT_SIZE: Int = 512
    internal const val HOP_SIZE: Int = 256
    private const val HALF_BINS: Int = FFT_SIZE / 2 + 1
    private const val NUM_BANDS: Int = 32
    private const val MIN_SAMPLE_RATE_HZ: Int = 1_000
    private const val MIN_BPM: Double = 60.0
    private const val MAX_BPM: Double = 180.0
    private const val PRIOR_BPM: Double = 120.0
    private const val DP_TIGHTNESS: Double = 100.0
    private const val BASE_HPSS_KERNEL: Int = 15 // ~240 ms / ~468 Hz at 16 kHz
    private const val MIN_HPSS_KERNEL: Int = 7
    private const val MAX_HPSS_KERNEL: Int = 31
    private const val MIN_RAW_FLUX_PEAK: Float = 0.15f
    private const val MAX_SAFE_SAMPLE: Float = 1e6f

    private val hannWindow: FloatArray by lazy {
        FloatArray(FFT_SIZE) { i ->
            (0.5 * (1.0 - cos(2.0 * PI * i.toDouble() / FFT_SIZE.toDouble()))).toFloat()
        }
    }

    /**
     * In-place radix-2 Cooley-Tukey FFT ([inverse] = false) or IFFT ([inverse] = true).
     * Requires [real].size == [imag].size and a power of two >= 2.
     */
    fun fftInPlace(real: FloatArray, imag: FloatArray, inverse: Boolean = false) {
        val n = real.size
        require(n >= 2 && n == imag.size && (n and (n - 1)) == 0) {
            "FFT size must be a power of two >= 2"
        }
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }
        val sign = if (inverse) 1.0 else -1.0
        var len = 2
        while (len <= n) {
            val half = len shr 1
            val ang = sign * 2.0 * PI / len.toDouble()
            val wStepRe = cos(ang)
            val wStepIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until half) {
                    val uRe = real[i + k].toDouble()
                    val uIm = imag[i + k].toDouble()
                    val vRe = real[i + k + half].toDouble()
                    val vIm = imag[i + k + half].toDouble()
                    val tRe = vRe * wRe - vIm * wIm
                    val tIm = vRe * wIm + vIm * wRe
                    real[i + k] = (uRe + tRe).toFloat()
                    imag[i + k] = (uIm + tIm).toFloat()
                    real[i + k + half] = (uRe - tRe).toFloat()
                    imag[i + k + half] = (uIm - tIm).toFloat()
                    val nextWRe = wRe * wStepRe - wIm * wStepIm
                    wIm = wRe * wStepIm + wIm * wStepRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) {
            val invN = 1f / n.toFloat()
            for (i in 0 until n) {
                real[i] *= invN
                imag[i] *= invN
            }
        }
    }

    /**
     * Computes a normalized `[0, 1]` log-compressed multi-band spectral flux onset envelope
     * (inspired by `librosa.onset.onset_strength` with local-mean whitening and absolute noise floor).
     */
    fun computeOnsetStrength(
        samples: ShortArray,
        sampleRateHz: Int = 16_000,
        isCancelled: () -> Boolean = { false },
        bandWeights: FloatArray? = null,
        percussiveFocus: Boolean = false,
    ): FloatArray {
        if (samples.size < FFT_SIZE || sampleRateHz < MIN_SAMPLE_RATE_HZ) return FloatArray(0)
        val frameCount = (samples.size - FFT_SIZE) / HOP_SIZE + 1
        if (frameCount < 2) return FloatArray(0)

        val bandEdges = buildLogBandEdges(sampleRateHz)
        val effectiveWeights = bandWeights?.takeIf { it.size == NUM_BANDS }
        val rawFlux = FloatArray(frameCount)
        val prevBand = FloatArray(NUM_BANDS)
        val prev2Band = if (percussiveFocus) FloatArray(NUM_BANDS) else null
        val re = FloatArray(FFT_SIZE)
        val im = FloatArray(FFT_SIZE)
        val win = hannWindow

        for (f in 0 until frameCount) {
            if ((f and 63) == 0 && isCancelled()) return FloatArray(0)
            val offset = f * HOP_SIZE
            for (i in 0 until FFT_SIZE) {
                re[i] = (samples[offset + i].toFloat() / 32768f) * win[i]
                im[i] = 0f
            }
            fftInPlace(re, im, inverse = false)

            var flux = 0f
            for (b in 0 until NUM_BANDS) {
                val lo = bandEdges[b]
                val hi = bandEdges[b + 1]
                var magSum = 0f
                for (k in lo until hi) {
                    val rv = re[k]
                    val iv = im[k]
                    magSum += sqrt(rv * rv + iv * iv)
                }
                val avgMag = magSum / max(1, hi - lo).toFloat()
                val logEnergy = ln(1.0 + 12.0 * avgMag.toDouble()).toFloat()
                if (f > 0) {
                    val baseline = if (prev2Band != null && f > 1) {
                        max(prevBand[b], 0.5f * (prevBand[b] + prev2Band[b]))
                    } else {
                        prevBand[b]
                    }
                    val diff = logEnergy - baseline
                    if (diff > 0f) {
                        val w = effectiveWeights?.get(b) ?: 1f
                        flux += diff * w
                    }
                }
                if (prev2Band != null) {
                    prev2Band[b] = prevBand[b]
                }
                prevBand[b] = logEnergy
            }
            rawFlux[f] = flux
        }

        // Local-mean whitening (adaptive baseline over ~0.35s window)
        val whitened = FloatArray(frameCount)
        val halfWin = max(2, (0.175 * sampleRateHz / HOP_SIZE.toDouble()).roundToInt())
        var maxVal = 0f
        for (f in 0 until frameCount) {
            val lo = max(0, f - halfWin)
            val hi = min(frameCount - 1, f + halfWin)
            var sum = 0f
            for (k in lo..hi) sum += rawFlux[k]
            val localMean = sum / (hi - lo + 1).toFloat()
            val v = max(0f, rawFlux[f] - localMean)
            whitened[f] = v
            if (v > maxVal) maxVal = v
        }
        // Absolute noise floor prevents steady tones / quiet hiss from normalizing to 1.0
        if (maxVal <= MIN_RAW_FLUX_PEAK) return FloatArray(frameCount)
        val inv = 1f / maxVal
        for (f in 0 until frameCount) {
            whitened[f] *= inv
        }
        return whitened
    }

    /**
     * Tracks rhythmic beats using log-Gaussian tempo estimation + Ellis (2007) dynamic
     * programming (`librosa.beat.beat_track`), falling back to adaptive onset peak-picking
     * when the clip is too short or non-periodic.
     */
    fun trackBeats(
        samples: ShortArray,
        sampleRateHz: Int = 16_000,
        minSpacingMs: Long = 280L,
        isCancelled: () -> Boolean = { false },
        mode: BeatDetectionMode = BeatDetectionMode.ALL_BEATS,
        sensitivity: BeatSensitivity = BeatSensitivity.BALANCED,
        percussiveFocus: Boolean = false,
    ): BeatTrackingResult {
        val safeMinSpacingMs = if (mode == BeatDetectionMode.BASS_DROPS) {
            max(minSpacingMs.coerceAtLeast(1L), 420L)
        } else {
            minSpacingMs.coerceAtLeast(1L)
        }
        val usePercussive = percussiveFocus || mode == BeatDetectionMode.BASS_DROPS
        val bandEdges = if (sampleRateHz >= MIN_SAMPLE_RATE_HZ) buildLogBandEdges(sampleRateHz) else null
        val bandWeights = bandEdges?.let { buildBandWeights(it, sampleRateHz, mode, usePercussive) }
        val onset = computeOnsetStrength(
            samples = samples,
            sampleRateHz = sampleRateHz,
            isCancelled = isCancelled,
            bandWeights = bandWeights,
            percussiveFocus = usePercussive,
        )
        if (onset.size < 8 || isCancelled()) return BeatTrackingResult(0f, emptyList(), emptyList())

        val frameMs = (HOP_SIZE.toDouble() * 1_000.0) / sampleRateHz.toDouble()
        val framesPerSec = sampleRateHz.toDouble() / HOP_SIZE.toDouble()

        var peakOnset = 0f
        var meanOnset = 0.0
        for (v in onset) {
            if (v > peakOnset) peakOnset = v
            meanOnset += v.toDouble()
        }
        meanOnset /= onset.size.toDouble()
        if (peakOnset < 0.15f) return BeatTrackingResult(0f, emptyList(), emptyList())

        val fallbackPeakMin = when (sensitivity) {
            BeatSensitivity.LOW -> 0.48f
            BeatSensitivity.BALANCED -> 0.35f
            BeatSensitivity.HIGH -> 0.24f
        }
        val minLag = max(2, ((60.0 / MAX_BPM) * framesPerSec).roundToInt())
        val maxLag = min(onset.size / 2, ((60.0 / MIN_BPM) * framesPerSec).roundToInt())

        if (maxLag <= minLag + 2) {
            val fb = pickOnsetPeaksFallback(onset, frameMs, safeMinSpacingMs, fallbackPeakMin)
            return applyDetectionMode(
                bpm = fb.bpm,
                beatTimes = fb.beatTimesMs,
                beatStrengths = fb.beatStrengths,
                mode = mode,
                sensitivity = sensitivity,
                minSpacingMs = safeMinSpacingMs,
            )
        }

        // 1. Tempo estimation via log-Gaussian-weighted autocorrelation (prior centered at 120 BPM)
        val n = onset.size
        var bestLag = ((60.0 / PRIOR_BPM) * framesPerSec).roundToInt().coerceIn(minLag, maxLag)
        var bestScore = -1.0
        for (lag in minLag..maxLag) {
            if ((lag and 15) == 0 && isCancelled()) return BeatTrackingResult(0f, emptyList(), emptyList())
            var corr = 0.0
            val count = n - lag
            for (i in 0 until count) {
                corr += onset[i].toDouble() * onset[i + lag].toDouble()
            }
            corr /= max(1, count).toDouble()
            val bpm = (60.0 * framesPerSec) / lag.toDouble()
            val logDist = ln(bpm / PRIOR_BPM) / ln(2.0)
            val prior = exp(-0.5 * logDist * logDist)
            val score = corr * prior
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }
        val estimatedBpm = ((60.0 * framesPerSec) / bestLag.toDouble()).toFloat()

        // 2. Smooth onset envelope slightly with a Gaussian window around beat period (librosa localscore)
        val localScore = FloatArray(n)
        val smoothRad = max(1, bestLag / 16)
        for (i in 0 until n) {
            var acc = 0.0
            var wSum = 0.0
            for (d in -smoothRad..smoothRad) {
                val idx = i + d
                if (idx in 0 until n) {
                    val w = exp(-0.5 * (d.toDouble() / max(1, smoothRad).toDouble()).let { it * it })
                    acc += onset[idx].toDouble() * w
                    wSum += w
                }
            }
            localScore[i] = (acc / max(1e-9, wSum)).toFloat()
        }

        // 3. Ellis (2007) Dynamic Programming beat tracking with precomputed transition penalties
        val cumScore = DoubleArray(n)
        val backLink = IntArray(n) { -1 }
        val searchLo = max(1, (bestLag * 0.5).roundToInt())
        val searchHi = min(n - 1, (bestLag * 2.0).roundToInt())
        val periodD = bestLag.toDouble()
        val penalties = DoubleArray(searchHi + 1) { tau ->
            if (tau >= searchLo) {
                val logRatio = ln(tau.toDouble() / periodD)
                DP_TIGHTNESS * logRatio * logRatio
            } else {
                0.0
            }
        }

        for (t in 0 until n) {
            if ((t and 255) == 0 && isCancelled()) return BeatTrackingResult(0f, emptyList(), emptyList())
            var bestPrev = -1
            var bestPrevScore = 0.0
            val maxTau = min(t, searchHi)
            for (tau in searchLo..maxTau) {
                val candidate = cumScore[t - tau] - penalties[tau]
                if (bestPrev == -1 || candidate > bestPrevScore) {
                    bestPrevScore = candidate
                    bestPrev = t - tau
                }
            }
            if (bestPrev >= 0 && bestPrevScore > 0.0) {
                cumScore[t] = localScore[t].toDouble() + bestPrevScore
                backLink[t] = bestPrev
            } else {
                cumScore[t] = localScore[t].toDouble()
            }
        }

        // 4. Backtrack from strongest terminal beat in the final beat window
        val tailStart = max(0, n - bestLag * 2)
        var cur = tailStart
        for (t in tailStart until n) {
            if (cumScore[t] > cumScore[cur]) cur = t
        }
        val rawFrames = ArrayList<Int>()
        while (cur >= 0) {
            rawFrames.add(cur)
            cur = backLink[cur]
        }
        rawFrames.reverse()

        // 5. Trim weak beats and snap each DP beat to the nearest local onset peak
        val (energyMult, minFloor, maxFloor) = when (sensitivity) {
            BeatSensitivity.LOW -> Triple(1.45, 0.22f, 0.45f)
            BeatSensitivity.BALANCED -> Triple(1.15, 0.10f, 0.35f)
            BeatSensitivity.HIGH -> Triple(0.85, 0.06f, 0.26f)
        }
        var minBeatEnergy = max(minFloor, (meanOnset * energyMult).toFloat()).coerceAtMost(maxFloor)
        if (mode == BeatDetectionMode.BASS_DROPS) {
            minBeatEnergy = max(minBeatEnergy, 0.28f).coerceAtMost(0.55f)
        }
        val snapRadius = max(1, min(3, bestLag / 8))
        val beatTimes = ArrayList<Long>(rawFrames.size)
        val beatStrengths = ArrayList<Float>(rawFrames.size)
        var lastMs = -safeMinSpacingMs

        for (frame in rawFrames) {
            var bestF = frame
            val lo = max(0, frame - snapRadius)
            val hi = min(n - 1, frame + snapRadius)
            for (k in lo..hi) {
                if (onset[k] > onset[bestF]) bestF = k
            }
            val strength = onset[bestF]
            if (strength < minBeatEnergy) continue
            val timeMs = (bestF.toDouble() * frameMs).roundToLong()
            if (timeMs - lastMs >= safeMinSpacingMs) {
                beatTimes.add(timeMs)
                beatStrengths.add(strength.coerceIn(0f, 1f))
                lastMs = timeMs
            }
        }

        if (beatTimes.isEmpty()) {
            val fb = pickOnsetPeaksFallback(onset, frameMs, safeMinSpacingMs, fallbackPeakMin)
            return applyDetectionMode(
                bpm = fb.bpm,
                beatTimes = fb.beatTimesMs,
                beatStrengths = fb.beatStrengths,
                mode = mode,
                sensitivity = sensitivity,
                minSpacingMs = safeMinSpacingMs,
            )
        }
        return applyDetectionMode(
            bpm = estimatedBpm,
            beatTimes = beatTimes,
            beatStrengths = beatStrengths,
            mode = mode,
            sensitivity = sensitivity,
            minSpacingMs = safeMinSpacingMs,
        )
    }

    /**
     * Streaming O(1)-memory Harmonic-Percussive Source Separation (`librosa.decompose.hpss`)
     * applied in-place with `center=true` virtual padding to enhance sustained vocal harmonics
     * while suppressing broadband percussive drum hits before speech/lyrics ASR.
     * Uses ~55 KB auxiliary heap regardless of song length and preserves exact sample timing.
     */
    fun separateHarmonicInPlace(
        monoSamples: FloatArray,
        sampleRateHz: Int = 16_000,
        isCancelled: () -> Boolean = { false },
    ) {
        val n = monoSamples.size
        if (n < FFT_SIZE * 2 || sampleRateHz < MIN_SAMPLE_RATE_HZ) return

        // Scale median kernels with sample rate (odd, bounded [7, 31]; 15x15 at 16 kHz)
        val srScale = sampleRateHz.toDouble() / 16_000.0
        val timeKernel = toOddClamped((BASE_HPSS_KERNEL * srScale).roundToInt())
        val freqKernel = toOddClamped((BASE_HPSS_KERNEL / srScale).roundToInt())
        val halfT = timeKernel / 2
        val halfF = freqKernel / 2

        // Centered STFT framing: frame f covers [f * HOP_SIZE - HOP_SIZE, f * HOP_SIZE + HOP_SIZE - 1]
        val frameCount = (n + HOP_SIZE - 1) / HOP_SIZE + 1
        if (frameCount < 4) return

        val win = hannWindow
        val ringRe = FloatArray(timeKernel * HALF_BINS)
        val ringIm = FloatArray(timeKernel * HALF_BINS)
        val ringMag = FloatArray(timeKernel * HALF_BINS)
        val re = FloatArray(FFT_SIZE)
        val im = FloatArray(FFT_SIZE)
        val tScratch = FloatArray(timeKernel)
        val fScratch = FloatArray(freqKernel)
        val olaOut = FloatArray(FFT_SIZE)
        val olaNorm = FloatArray(FFT_SIZE)

        fun pushInputFrame(inF: Int) {
            val offset = inF * HOP_SIZE - HOP_SIZE
            for (i in 0 until FFT_SIZE) {
                val idx = offset + i
                val raw = if (idx in 0 until n) monoSamples[idx] else 0f
                val safe = if (raw.isFinite()) raw.coerceIn(-MAX_SAFE_SAMPLE, MAX_SAFE_SAMPLE) else 0f
                re[i] = safe * win[i]
                im[i] = 0f
            }
            fftInPlace(re, im, inverse = false)
            val slotBase = (inF % timeKernel) * HALF_BINS
            for (b in 0 until HALF_BINS) {
                val rv = re[b]
                val iv = im[b]
                ringRe[slotBase + b] = rv
                ringIm[slotBase + b] = iv
                ringMag[slotBase + b] = sqrt(rv * rv + iv * iv)
            }
        }

        fun emitOutputFrame(outF: Int) {
            val curSlotBase = (outF % timeKernel) * HALF_BINS
            val ftLo = max(0, outF - halfT)
            val ftHi = min(frameCount - 1, outF + halfT)

            for (b in 0 until HALF_BINS) {
                // Frequency-axis median -> Percussive estimate P
                var fCount = 0
                val fbLo = max(0, b - halfF)
                val fbHi = min(HALF_BINS - 1, b + halfF)
                for (kb in fbLo..fbHi) {
                    fScratch[fCount++] = ringMag[curSlotBase + kb]
                }
                val pEst = medianOf(fScratch, fCount)

                // Time-axis median -> Harmonic estimate H
                var tCount = 0
                for (kt in ftLo..ftHi) {
                    tScratch[tCount++] = ringMag[(kt % timeKernel) * HALF_BINS + b]
                }
                val hEst = medianOf(tScratch, tCount)

                val h2 = hEst * hEst
                val p2 = pEst * pEst
                val denom = h2 + p2 + 1e-10f
                val mask = if (denom.isFinite() && denom > 0f) (h2 / denom).coerceIn(0f, 1f) else 0f
                val mRe = ringRe[curSlotBase + b] * mask
                val mIm = ringIm[curSlotBase + b] * mask
                re[b] = mRe
                im[b] = mIm
                if (b in 1 until FFT_SIZE / 2) {
                    re[FFT_SIZE - b] = mRe
                    im[FFT_SIZE - b] = -mIm
                }
            }
            im[0] = 0f
            im[FFT_SIZE / 2] = 0f

            fftInPlace(re, im, inverse = true)
            for (i in 0 until FFT_SIZE) {
                val w = win[i]
                olaOut[i] += re[i] * w
                olaNorm[i] += w * w
            }

            // For outF == 0, lower half corresponds to [-HOP_SIZE..-1] (virtual padding); discard.
            // For outF >= 1, lower half [(outF - 1) * HOP_SIZE .. outF * HOP_SIZE - 1] is finalized
            // and lies >= halfT * HOP_SIZE behind any unread input frame.
            if (outF >= 1) {
                val base = (outF - 1) * HOP_SIZE
                val limit = min(HOP_SIZE, n - base)
                for (i in 0 until limit) {
                    val normVal = olaNorm[i]
                    val outVal = if (normVal > 1e-4f) olaOut[i] / normVal else 0f
                    monoSamples[base + i] = if (outVal.isFinite()) outVal else 0f
                }
            }

            // Shift OLA accumulator left by HOP_SIZE
            for (i in 0 until HOP_SIZE) {
                olaOut[i] = olaOut[i + HOP_SIZE]
                olaNorm[i] = olaNorm[i + HOP_SIZE]
                olaOut[i + HOP_SIZE] = 0f
                olaNorm[i + HOP_SIZE] = 0f
            }
        }

        var nextPush = 0
        for (outF in 0 until frameCount) {
            if ((outF and 63) == 0 && isCancelled()) return
            val targetPush = min(frameCount - 1, outF + halfT)
            while (nextPush <= targetPush) {
                pushInputFrame(nextPush)
                nextPush++
            }
            emitOutputFrame(outF)
        }
    }

    /**
     * Computes a relative `top_db` silence threshold in dBFS (inspired by `librosa.effects.split`),
     * adapting automatically to both quiet voice memos and loud mastered music tracks.
     */
    fun computeAdaptiveThresholdDb(
        samples: ShortArray,
        sampleRateHz: Int = 16_000,
        topDb: Float = 32f,
        minThresholdDb: Float = -55f,
        maxThresholdDb: Float = -18f,
    ): Float {
        if (samples.isEmpty() || sampleRateHz <= 0) return -38f
        val frameSamples = max(1, (sampleRateHz * 20) / 1_000)
        val frameCount = samples.size / frameSamples
        if (frameCount <= 0) return -38f

        var maxRms = 1e-6
        for (f in 0 until frameCount) {
            val start = f * frameSamples
            var sumSq = 0.0
            for (i in start until start + frameSamples) {
                val v = samples[i].toDouble() / 32768.0
                sumSq += v * v
            }
            val rms = sqrt(sumSq / frameSamples.toDouble())
            if (rms > maxRms) maxRms = rms
        }
        val peakDb = (20.0 * log10(maxRms)).toFloat()
        return (peakDb - topDb.coerceIn(10f, 60f)).coerceIn(minThresholdDb, maxThresholdDb)
    }

    private fun pickOnsetPeaksFallback(
        onset: FloatArray,
        frameMs: Double,
        minSpacingMs: Long,
        minPeakStrength: Float = 0.35f,
    ): BeatTrackingResult {
        val beatTimes = ArrayList<Long>()
        val beatStrengths = ArrayList<Float>()
        var lastMs = -minSpacingMs
        for (f in 1 until onset.size - 1) {
            val v = onset[f]
            if (v >= minPeakStrength && v >= onset[f - 1] && v >= onset[f + 1]) {
                val timeMs = (f.toDouble() * frameMs).roundToLong()
                if (timeMs - lastMs >= minSpacingMs) {
                    beatTimes.add(timeMs)
                    beatStrengths.add(v.coerceIn(0f, 1f))
                    lastMs = timeMs
                }
            }
        }
        return BeatTrackingResult(0f, beatTimes, beatStrengths)
    }

    private fun applyDetectionMode(
        bpm: Float,
        beatTimes: List<Long>,
        beatStrengths: List<Float>,
        mode: BeatDetectionMode,
        sensitivity: BeatSensitivity,
        minSpacingMs: Long,
    ): BeatTrackingResult {
        if (beatTimes.isEmpty() || mode == BeatDetectionMode.ALL_BEATS) {
            return BeatTrackingResult(bpm, beatTimes, beatStrengths)
        }
        val outTimes = ArrayList<Long>(beatTimes.size)
        val outStrengths = ArrayList<Float>(beatStrengths.size)

        when (mode) {
            BeatDetectionMode.ALL_BEATS -> return BeatTrackingResult(bpm, beatTimes, beatStrengths)
            BeatDetectionMode.HALF_TIME -> {
                if (beatTimes.size < 4) {
                    return BeatTrackingResult(bpm, beatTimes, beatStrengths)
                }
                var evenSum = 0.0
                var oddSum = 0.0
                for (i in beatStrengths.indices) {
                    if (i % 2 == 0) evenSum += beatStrengths[i] else oddSum += beatStrengths[i]
                }
                val parity = if (oddSum > evenSum) 1 else 0
                for (i in beatTimes.indices) {
                    if (i % 2 == parity) {
                        outTimes.add(beatTimes[i])
                        outStrengths.add(beatStrengths[i])
                    }
                }
            }
            BeatDetectionMode.STRONG_DOWNBEATS -> {
                if (beatTimes.size < 4) {
                    return BeatTrackingResult(bpm, beatTimes, beatStrengths)
                }
                // Score 4-beat bar phases and pick the strongest downbeat alignment
                val phaseSum = DoubleArray(4)
                val phaseCount = IntArray(4)
                for (i in beatStrengths.indices) {
                    val p = i % 4
                    phaseSum[p] += beatStrengths[i].toDouble()
                    phaseCount[p]++
                }
                var bestPhase = 0
                var bestAvg = -1.0
                for (p in 0 until 4) {
                    val avg = if (phaseCount[p] > 0) phaseSum[p] / phaseCount[p] else 0.0
                    if (avg > bestAvg) {
                        bestAvg = avg
                        bestPhase = p
                    }
                }
                val accentThreshold = when (sensitivity) {
                    BeatSensitivity.LOW -> 0.90f
                    BeatSensitivity.BALANCED -> 0.82f
                    BeatSensitivity.HIGH -> 0.72f
                }
                val periodMs = if (bpm > 1f) (60_000.0 / bpm.toDouble()).roundToLong() else minSpacingMs
                val downbeatMinGapMs = max(minSpacingMs, (periodMs * 1.4).roundToLong())
                var lastMs = -downbeatMinGapMs
                for (i in beatTimes.indices) {
                    val isBarDownbeat = (i % 4 == bestPhase)
                    val isStrongAccent = beatStrengths[i] >= accentThreshold
                    if (isBarDownbeat || isStrongAccent) {
                        val t = beatTimes[i]
                        if (t - lastMs >= downbeatMinGapMs) {
                            outTimes.add(t)
                            outStrengths.add(beatStrengths[i])
                            lastMs = t
                        }
                    }
                }
            }
            BeatDetectionMode.BASS_DROPS -> {
                if (beatTimes.size < 6) {
                    return BeatTrackingResult(bpm, beatTimes, beatStrengths)
                }
                var meanStr = 0.0
                for (s in beatStrengths) meanStr += s.toDouble()
                meanStr /= beatStrengths.size.toDouble()
                val dropMult = when (sensitivity) {
                    BeatSensitivity.LOW -> 1.05
                    BeatSensitivity.BALANCED -> 0.88
                    BeatSensitivity.HIGH -> 0.74
                }
                val dropFloor = (meanStr * dropMult).toFloat().coerceIn(0.25f, 0.78f)
                for (i in beatTimes.indices) {
                    if (beatStrengths[i] >= dropFloor) {
                        outTimes.add(beatTimes[i])
                        outStrengths.add(beatStrengths[i])
                    }
                }
            }
        }
        if (outTimes.isEmpty()) {
            return BeatTrackingResult(bpm, beatTimes, beatStrengths)
        }
        return BeatTrackingResult(bpm, outTimes, outStrengths)
    }

    private fun buildBandWeights(
        bandEdges: IntArray,
        sampleRateHz: Int,
        mode: BeatDetectionMode,
        percussiveFocus: Boolean,
    ): FloatArray? {
        if (!percussiveFocus && mode != BeatDetectionMode.BASS_DROPS) return null
        val binHz = sampleRateHz.toDouble() / FFT_SIZE.toDouble()
        val weights = FloatArray(NUM_BANDS)
        var sum = 0f
        for (b in 0 until NUM_BANDS) {
            val centerFreq = 0.5 * (bandEdges[b] + bandEdges[b + 1]).toDouble() * binHz
            val w = if (mode == BeatDetectionMode.BASS_DROPS) {
                when {
                    centerFreq <= 220.0 -> 2.8f
                    centerFreq <= 400.0 -> 1.15f
                    centerFreq <= 2_400.0 -> 0.20f
                    else -> 0.45f
                }
            } else {
                // Percussive / drum focus: emphasize kick (<= 220 Hz) and snare/hi-hat snap (> 2200 Hz)
                // while attenuating vocal formant range (350-2200 Hz).
                when {
                    centerFreq <= 220.0 -> 1.85f
                    centerFreq <= 350.0 -> 0.90f
                    centerFreq <= 2_200.0 -> 0.40f
                    else -> 1.35f
                }
            }
            weights[b] = w
            sum += w
        }
        val mean = sum / NUM_BANDS.toFloat()
        if (mean > 1e-4f) {
            val inv = 1f / mean
            for (b in 0 until NUM_BANDS) weights[b] *= inv
        }
        return weights
    }

    private fun buildLogBandEdges(sampleRateHz: Int): IntArray {
        val nyquist = sampleRateHz * 0.5
        val fMin = 40.0
        val fMax = max(fMin * 2.0, min(6_000.0, nyquist * 0.96))
        val ratio = fMax / fMin
        val edges = IntArray(NUM_BANDS + 1)
        var prevBin = 1
        edges[0] = prevBin
        for (b in 1..NUM_BANDS) {
            val freq = fMin * Math.pow(ratio, b.toDouble() / NUM_BANDS.toDouble())
            val rawBin = (freq * FFT_SIZE.toDouble() / sampleRateHz.toDouble()).roundToInt()
            val clamped = rawBin.coerceIn(prevBin + 1, HALF_BINS - (NUM_BANDS - b))
            edges[b] = clamped
            prevBin = clamped
        }
        edges[NUM_BANDS] = HALF_BINS
        return edges
    }

    private fun toOddClamped(value: Int): Int {
        val clamped = value.coerceIn(MIN_HPSS_KERNEL, MAX_HPSS_KERNEL)
        return if (clamped % 2 == 1) clamped else (clamped + 1).coerceAtMost(MAX_HPSS_KERNEL)
    }

    /** Insertion-sort median for small fixed windows (<= 31 elements, zero allocations). */
    private fun medianOf(buf: FloatArray, count: Int): Float {
        if (count <= 0) return 0f
        for (i in 1 until count) {
            val key = buf[i]
            var j = i - 1
            while (j >= 0 && buf[j] > key) {
                buf[j + 1] = buf[j]
                j--
            }
            buf[j + 1] = key
        }
        return if (count % 2 == 1) {
            buf[count / 2]
        } else {
            0.5f * (buf[count / 2 - 1] + buf[count / 2])
        }
    }
}
