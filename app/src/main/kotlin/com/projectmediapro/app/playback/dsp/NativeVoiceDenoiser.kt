package com.projectmediapro.app.playback.dsp

import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Offline Voice Denoiser backed by the `-O3` native C++17 spectral denoiser in `libmediapro_whisper.so`
 * (Ephraim-Malah / Wiener decision-directed gain with adaptive minimum-statistics noise floor and
 * independent per-channel state), with an identical pure-JVM fallback for host unit tests.
 */
class NativeVoiceDenoiser(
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
    private val fallbackChannels: Array<JvmChannelState>? = if (nativeHandle.get() == 0L) {
        Array(safeChannels) { JvmChannelState(safeSampleRate) }
    } else {
        null
    }

    val isUsingNative: Boolean
        get() = nativeHandle.get() != 0L

    fun processInterleaved(pcm: FloatArray, frameCount: Int, strength: Float) {
        if (frameCount <= 0) return
        val required = frameCount.toLong() * safeChannels.toLong()
        if (required <= 0L || required > pcm.size.toLong()) return
        val safeStrength = if (strength.isFinite()) strength.coerceIn(0f, 1f) else 0f
        synchronized(lock) {
            val handle = nativeHandle.get()
            if (handle != 0L) {
                if (frameCount <= MAX_NATIVE_FRAMES_PER_CALL) {
                    nativeProcess(handle, pcm, frameCount, safeStrength)
                } else {
                    val chunk = FloatArray(MAX_NATIVE_FRAMES_PER_CALL * safeChannels)
                    var offsetFrames = 0
                    while (offsetFrames < frameCount) {
                        val n = minOf(MAX_NATIVE_FRAMES_PER_CALL, frameCount - offsetFrames)
                        val sampleOffset = offsetFrames * safeChannels
                        val sampleCount = n * safeChannels
                        System.arraycopy(pcm, sampleOffset, chunk, 0, sampleCount)
                        nativeProcess(handle, chunk, n, safeStrength)
                        System.arraycopy(chunk, 0, pcm, sampleOffset, sampleCount)
                        offsetFrames += n
                    }
                }
                return
            }
            val fb = fallbackChannels ?: return
            for (f in 0 until frameCount) {
                val base = f * safeChannels
                for (c in 0 until safeChannels) {
                    pcm[base + c] = fb[c].processSample(pcm[base + c], safeStrength)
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

    private class JvmChannelState(private val sampleRate: Int) {
        private val fftSize = if (sampleRate <= 24_000) 512 else 1024
        private val hopSize = fftSize / 2
        private val bins = hopSize + 1
        private val window = FloatArray(fftSize) { i ->
            val h = 0.5 * (1.0 - cos(2.0 * PI * i / fftSize))
            sqrt(max(0.0, h)).toFloat()
        }
        private val inRing = FloatArray(fftSize)
        private val olaTail = FloatArray(hopSize)
        private val outHop = FloatArray(hopSize)
        private val fftRe = FloatArray(fftSize)
        private val fftIm = FloatArray(fftSize)
        private val noisePsd = FloatArray(bins) { 1e-6f }
        private val prevGain = FloatArray(bins) { 1f }
        private val prevPostSnr = FloatArray(bins) { 1f }
        private var inCursor = 0
        private var framesSeen = 0

        fun reset() {
            inRing.fill(0f)
            olaTail.fill(0f)
            outHop.fill(0f)
            noisePsd.fill(1e-6f)
            prevGain.fill(1f)
            prevPostSnr.fill(1f)
            inCursor = 0
            framesSeen = 0
        }

        fun processSample(raw: Float, strength: Float): Float {
            val x = if (raw.isFinite()) raw.coerceIn(-16f, 16f) else 0f
            inRing[hopSize + inCursor] = x
            val y = outHop[inCursor]
            inCursor++
            if (inCursor >= hopSize) {
                processHop(strength)
                inCursor = 0
            }
            return if (y.isFinite()) y else 0f
        }

        private fun processHop(strength: Float) {
            val s = strength.coerceIn(0f, 1f)
            for (i in 0 until fftSize) {
                fftRe[i] = inRing[i] * window[i]
                fftIm[i] = 0f
            }
            fftRadix2(fftRe, fftIm, inverse = false)

            val minGain = 10.0.pow((-18.0 * s) / 20.0).toFloat()
            val overSub = 1f + 1.15f * s
            val alphaDd = 0.96f
            val binHz = sampleRate.toFloat() / fftSize.toFloat()

            for (k in 0 until bins) {
                val re = fftRe[k]
                val im = fftIm[k]
                val mag2 = re * re + im * im
                if (framesSeen < 4) {
                    noisePsd[k] = if (framesSeen == 0) max(mag2, 1e-8f) else (0.65f * noisePsd[k] + 0.35f * mag2)
                } else {
                    val ratio = mag2 / max(noisePsd[k], 1e-10f)
                    noisePsd[k] = when {
                        mag2 < noisePsd[k] -> 0.82f * noisePsd[k] + 0.18f * mag2
                        ratio < 2.2f -> 0.985f * noisePsd[k] + 0.015f * mag2
                        else -> 0.9985f * noisePsd[k] + 0.0015f * mag2
                    }
                }
                noisePsd[k] = max(noisePsd[k], 1e-10f)

                val postSnr = min(mag2 / (noisePsd[k] * overSub), 100f)
                val priorTerm = prevGain[k] * prevGain[k] * prevPostSnr[k]
                val instTerm = max(postSnr - 1f, 0f)
                val xi = max(0f, alphaDd * priorTerm + (1f - alphaDd) * instTerm)

                val freq = k * binHz
                val voiceWeight = if (freq in 85f..4500f) 1.15f else 0.92f
                val rawGain = (xi * voiceWeight) / (1f + xi * voiceWeight)
                val clampedGain = rawGain.coerceIn(minGain, 1f)
                val finalGain = 1f + (clampedGain - 1f) * s

                prevGain[k] = finalGain
                prevPostSnr[k] = postSnr

                fftRe[k] *= finalGain
                fftIm[k] *= finalGain
                if (k in 1 until hopSize) {
                    val mirror = fftSize - k
                    fftRe[mirror] = fftRe[k]
                    fftIm[mirror] = -fftIm[k]
                }
            }
            framesSeen++

            fftRadix2(fftRe, fftIm, inverse = true)
            for (i in 0 until hopSize) {
                outHop[i] = olaTail[i] + fftRe[i] * window[i]
                olaTail[i] = fftRe[i + hopSize] * window[i + hopSize]
            }
            inRing.copyInto(inRing, destinationOffset = 0, startIndex = hopSize, endIndex = fftSize)
        }
    }

    companion object {
        private const val MAX_NATIVE_FRAMES_PER_CALL: Int = 16_384
        private val nativeLibraryLoaded: Boolean = try {
            System.loadLibrary("mediapro_whisper")
            true
        } catch (_: Throwable) {
            false
        }

        @JvmStatic
        private external fun nativeCreate(sampleRate: Int, channelCount: Int): Long

        @JvmStatic
        private external fun nativeProcess(handle: Long, pcmInterleaved: FloatArray, frameCount: Int, strength: Float)

        @JvmStatic
        private external fun nativeReset(handle: Long)

        @JvmStatic
        private external fun nativeDestroy(handle: Long)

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
                val ang = sign * (2.0 * PI / len)
                val wLenRe = cos(ang).toFloat()
                val wLenIm = sin(ang).toFloat()
                val half = len shr 1
                var i = 0
                while (i < n) {
                    var wRe = 1f
                    var wIm = 0f
                    for (k in 0 until half) {
                        val uIdx = i + k
                        val vIdx = uIdx + half
                        val vRe = re[vIdx] * wRe - im[vIdx] * wIm
                        val vIm = re[vIdx] * wIm + im[vIdx] * wRe
                        re[vIdx] = re[uIdx] - vRe
                        im[vIdx] = im[uIdx] - vIm
                        re[uIdx] += vRe
                        im[uIdx] += vIm
                        val nextWRe = wRe * wLenRe - wIm * wLenIm
                        wIm = wRe * wLenIm + wIm * wLenRe
                        wRe = nextWRe
                    }
                    i += len
                }
                len = len shl 1
            }
            if (inverse) {
                val invN = 1f / n.toFloat()
                for (i in 0 until n) {
                    re[i] *= invN
                    im[i] *= invN
                }
            }
        }
    }
}
