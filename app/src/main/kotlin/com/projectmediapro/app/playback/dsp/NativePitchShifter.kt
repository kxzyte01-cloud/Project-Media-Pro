package com.projectmediapro.app.playback.dsp

import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Offline Formant-Preserving Pitch Shifter backed by the `-O3` native C++17 phase-locked STFT
 * engine in `libmediapro_whisper.so`, with an identical pure-JVM fallback for host unit tests.
 */
class NativePitchShifter(
    sampleRate: Int,
    channelCount: Int,
) : AutoCloseable {

    private val lock = Any()
    private val safeSampleRate = sampleRate.coerceIn(8_000, 96_000)
    private val safeChannels = channelCount.coerceIn(1, 8)
    private val nativeHandle = AtomicLong(
        if (nativeLibraryLoaded) {
            try {
                nativeCreate(safeSampleRate, safeChannels)
            } catch (_: Throwable) {
                0L
            }
        } else {
            0L
        },
    )
    private val fallbackChannels: Array<JvmPitchChannelState>? = if (nativeHandle.get() == 0L) {
        Array(safeChannels) { JvmPitchChannelState(safeSampleRate) }
    } else {
        null
    }

    val isUsingNative: Boolean
        get() = nativeHandle.get() != 0L

    fun processInterleaved(
        pcm: FloatArray,
        frameCount: Int,
        semitones: Float,
        formantPreserve: Boolean = true,
    ) {
        if (frameCount <= 0) return
        val required = frameCount.toLong() * safeChannels.toLong()
        if (required <= 0L || required > pcm.size.toLong()) return
        val safeSemi = if (semitones.isFinite()) semitones.coerceIn(-24f, 24f) else 0f
        synchronized(lock) {
            val handle = nativeHandle.get()
            if (handle != 0L) {
                if (frameCount <= MAX_NATIVE_FRAMES_PER_CALL) {
                    nativeProcess(handle, pcm, frameCount, safeSemi, formantPreserve)
                } else {
                    var offsetFrames = 0
                    val chunkSamples = MAX_NATIVE_FRAMES_PER_CALL * safeChannels
                    val chunkBuf = FloatArray(chunkSamples)
                    while (offsetFrames < frameCount) {
                        val sliceFrames = min(MAX_NATIVE_FRAMES_PER_CALL, frameCount - offsetFrames)
                        val sliceSamples = sliceFrames * safeChannels
                        val srcStart = offsetFrames * safeChannels
                        System.arraycopy(pcm, srcStart, chunkBuf, 0, sliceSamples)
                        nativeProcess(handle, chunkBuf, sliceFrames, safeSemi, formantPreserve)
                        System.arraycopy(chunkBuf, 0, pcm, srcStart, sliceSamples)
                        offsetFrames += sliceFrames
                    }
                }
                return
            }
            val fb = fallbackChannels ?: return
            for (f in 0 until frameCount) {
                val base = f * safeChannels
                for (c in 0 until safeChannels) {
                    pcm[base + c] = fb[c].processSample(pcm[base + c], safeSemi, formantPreserve)
                }
            }
        }
    }

    fun reset() {
        synchronized(lock) {
            val handle = nativeHandle.get()
            if (handle != 0L) {
                nativeReset(handle)
            }
            fallbackChannels?.forEach { it.reset() }
        }
    }

    override fun close() {
        synchronized(lock) {
            val handle = nativeHandle.getAndSet(0L)
            if (handle != 0L) {
                nativeDestroy(handle)
            }
        }
    }

    private class JvmPitchChannelState(private val sampleRate: Int) {
        private val fftSize = if (sampleRate <= 24_000) 1024 else 2048
        private val hopSize = fftSize / 4
        private val bins = fftSize / 2 + 1
        private val olaNorm = 1f / 1.5f
        private val window = FloatArray(fftSize) { i ->
            (0.5 * (1.0 - cos(2.0 * PI * i / fftSize))).toFloat()
        }
        private val inRing = FloatArray(fftSize)
        private val olaBuf = FloatArray(fftSize)
        private val outHop = FloatArray(hopSize)
        private val fftRe = FloatArray(fftSize)
        private val fftIm = FloatArray(fftSize)

        private val mag = FloatArray(bins)
        private val phase = FloatArray(bins)
        private val prevPhase = FloatArray(bins)
        private val instFreq = FloatArray(bins)
        private val synthMag = FloatArray(bins)
        private val maxBinMag = FloatArray(bins)
        private val synthPhase = FloatArray(bins)
        private val sumPhase = FloatArray(bins)
        private val logMag = FloatArray(bins) { -14f }
        private val envLog = FloatArray(bins) { -14f }
        private val nearestPeak = IntArray(bins)
        private var inCursor = 0

        fun reset() {
            inRing.fill(0f)
            olaBuf.fill(0f)
            outHop.fill(0f)
            prevPhase.fill(0f)
            sumPhase.fill(0f)
            inCursor = 0
        }

        fun processSample(raw: Float, semitones: Float, formantPreserve: Boolean): Float {
            val x = if (raw.isFinite()) raw.coerceIn(-16f, 16f) else 0f
            inRing[(fftSize - hopSize) + inCursor] = x
            val y = outHop[inCursor]
            inCursor++
            if (inCursor >= hopSize) {
                processHop(semitones, formantPreserve)
                inCursor = 0
            }
            return if (y.isFinite()) y else 0f
        }

        private fun wrapPi(p: Float): Float {
            val twoPi = (2.0 * PI).toFloat()
            val pi = PI.toFloat()
            var r = (p + pi) % twoPi
            if (r < 0f) r += twoPi
            return r - pi
        }

        private fun computeSpectralEnvelope() {
            for (k in 0 until bins) {
                logMag[k] = ln(max(mag[k], 1e-6f))
            }
            val radius = max(4, fftSize / 64)
            for (k in 0 until bins) {
                val lo = max(0, k - radius)
                val hi = min(bins - 1, k + radius)
                var acc = 0f
                var wSum = 0f
                for (j in lo..hi) {
                    val w = (radius + 1 - abs(j - k)).toFloat()
                    acc += logMag[j] * w
                    wSum += w
                }
                envLog[k] = if (wSum > 0f) acc / wSum else logMag[k]
            }
        }

        private fun processHop(semitones: Float, formantPreserve: Boolean) {
            val safeSemi = if (semitones.isFinite()) semitones.coerceIn(-24f, 24f) else 0f
            val ratio = 2.0.pow(safeSemi / 12.0).toFloat()

            for (i in 0 until fftSize) {
                fftRe[i] = inRing[i] * window[i]
                fftIm[i] = 0f
            }
            fftRadix2(fftRe, fftIm, inverse = false)

            val expPhaseStep = (2.0 * PI * hopSize / fftSize).toFloat()
            for (k in 0 until bins) {
                val re = fftRe[k]
                val im = fftIm[k]
                mag[k] = sqrt(re * re + im * im)
                phase[k] = atan2(im, re)
                val expected = k * expPhaseStep
                val dev = wrapPi(phase[k] - prevPhase[k] - expected)
                instFreq[k] = expected + dev
                prevPhase[k] = phase[k]
            }

            if (abs(safeSemi) <= 0.01f) {
                for (k in 0 until bins) {
                    sumPhase[k] = phase[k]
                }
            } else {
                if (formantPreserve) {
                    computeSpectralEnvelope()
                }
                var lastPeak = 0
                for (k in 1 until bins - 1) {
                    if (mag[k] > mag[k - 1] && mag[k] >= mag[k + 1]) {
                        lastPeak = k
                    }
                    nearestPeak[k] = lastPeak
                }
                nearestPeak[0] = 0
                nearestPeak[bins - 1] = lastPeak

                var nextPeak = bins - 1
                for (k in bins - 2 downTo 1) {
                    if (mag[k] > mag[k - 1] && mag[k] >= mag[k + 1]) {
                        nextPeak = k
                    }
                    if (abs(nextPeak - k) < abs(k - nearestPeak[k])) {
                        nearestPeak[k] = nextPeak
                    }
                }

                synthMag.fill(0f)
                maxBinMag.fill(0f)
                synthPhase.fill(0f)

                for (k in 0 until bins) {
                    val target = (k * ratio).roundToInt()
                    if (target < 0 || target >= bins) continue
                    var m = mag[k]
                    if (formantPreserve) {
                        val formantScale = exp(envLog[target] - envLog[k]).coerceIn(0.25f, 4f)
                        m *= formantScale
                    }
                    if (m > maxBinMag[target]) {
                        maxBinMag[target] = m
                        val pk = nearestPeak[k]
                        val peakStep = instFreq[pk] * ratio
                        synthPhase[target] = wrapPi(sumPhase[pk] + peakStep + (phase[k] - phase[pk]))
                    }
                    synthMag[target] += m
                }

                for (k in 0 until bins) {
                    sumPhase[k] = wrapPi(sumPhase[k] + instFreq[k] * ratio)
                }

                fftRe[0] = synthMag[0] * cos(synthPhase[0])
                fftIm[0] = 0f
                for (k in 1 until bins - 1) {
                    val re = synthMag[k] * cos(synthPhase[k])
                    val im = synthMag[k] * sin(synthPhase[k])
                    fftRe[k] = re
                    fftIm[k] = im
                    fftRe[fftSize - k] = re
                    fftIm[fftSize - k] = -im
                }
                fftRe[bins - 1] = synthMag[bins - 1] * cos(synthPhase[bins - 1])
                fftIm[bins - 1] = 0f
            }

            fftRadix2(fftRe, fftIm, inverse = true)
            for (i in 0 until fftSize) {
                olaBuf[i] += fftRe[i] * window[i] * olaNorm
            }
            for (i in 0 until hopSize) {
                outHop[i] = olaBuf[i]
            }
            System.arraycopy(olaBuf, hopSize, olaBuf, 0, fftSize - hopSize)
            olaBuf.fill(0f, fftSize - hopSize, fftSize)
            System.arraycopy(inRing, hopSize, inRing, 0, fftSize - hopSize)
        }

        private fun fftRadix2(re: FloatArray, im: FloatArray, inverse: Boolean) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while ((j and bit) != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
            val sign = if (inverse) 1.0 else -1.0
            var len = 2
            while (len <= n) {
                val angle = sign * 2.0 * PI / len
                val wLenRe = cos(angle).toFloat()
                val wLenIm = sin(angle).toFloat()
                val half = len shr 1
                var i = 0
                while (i < n) {
                    var wRe = 1f
                    var wIm = 0f
                    for (k in 0 until half) {
                        val u = i + k
                        val v = u + half
                        val tRe = re[v] * wRe - im[v] * wIm
                        val tIm = re[v] * wIm + im[v] * wRe
                        re[v] = re[u] - tRe
                        im[v] = im[u] - tIm
                        re[u] += tRe
                        im[u] += tIm
                        val nextRe = wRe * wLenRe - wIm * wLenIm
                        wIm = wRe * wLenIm + wIm * wLenRe
                        wRe = nextRe
                    }
                    i += len
                }
                len = len shl 1
            }
            if (inverse) {
                val invN = 1f / n
                for (i in 0 until n) {
                    re[i] *= invN
                    im[i] *= invN
                }
            }
        }
    }

    companion object {
        private const val MAX_NATIVE_FRAMES_PER_CALL = 480_000

        private val nativeLibraryLoaded: Boolean = try {
            System.loadLibrary("mediapro_whisper")
            true
        } catch (_: Throwable) {
            false
        }

        @JvmStatic
        private external fun nativeCreate(sampleRate: Int, channelCount: Int): Long

        @JvmStatic
        private external fun nativeProcess(
            handle: Long,
            pcmInterleaved: FloatArray,
            frameCount: Int,
            semitones: Float,
            formantPreserve: Boolean,
        )

        @JvmStatic
        private external fun nativeReset(handle: Long)

        @JvmStatic
        private external fun nativeDestroy(handle: Long)
    }
}
