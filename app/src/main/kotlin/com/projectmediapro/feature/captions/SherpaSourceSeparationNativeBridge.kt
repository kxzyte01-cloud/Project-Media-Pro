package com.projectmediapro.feature.captions

import android.util.Log
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Native JNI bridge into libsherpa-onnx-c-api.so's OfflineSourceSeparation C API
 * (already packaged inside sherpa-onnx-2.0.2.aar) compiled into libmediapro_whisper.so.
 */
object SherpaSourceSeparationNativeBridge {
    private const val TAG = "SherpaSourceSepBridge"

    private val nativeLoaded: Boolean by lazy {
        try {
            // Load sherpa-onnx-c-api first so dlopen(RTLD_NOLOAD) resolves its symbols immediately.
            runCatching { System.loadLibrary("onnxruntime") }
            System.loadLibrary("sherpa-onnx-c-api")
            System.loadLibrary("mediapro_whisper")
            nativeIsCApiAvailable()
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "Source separation native bridge unavailable: ${e.message}")
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "Source separation native bridge blocked: ${e.message}")
            false
        }
    }

    fun isAvailable(): Boolean = nativeLoaded

    fun createSpleeter(
        vocalsModelFile: File,
        accompanimentModelFile: File,
        numThreads: Int = 2,
    ): Long {
        if (!nativeLoaded || !vocalsModelFile.isFile || !accompanimentModelFile.isFile) return 0L
        return nativeCreateSpleeter(
            vocalsModelPath = vocalsModelFile.absolutePath,
            accompanimentModelPath = accompanimentModelFile.absolutePath,
            numThreads = numThreads.coerceIn(1, 4),
        )
    }

    fun createUvr(
        uvrModelFile: File,
        numThreads: Int = 2,
    ): Long {
        if (!nativeLoaded || !uvrModelFile.isFile) return 0L
        return nativeCreateUvr(
            uvrModelPath = uvrModelFile.absolutePath,
            numThreads = numThreads.coerceIn(1, 4),
        )
    }

    fun processStereoVocals(
        handle: Long,
        left: FloatArray,
        right: FloatArray,
        sampleRateHz: Int,
    ): StereoAudioBuffer? {
        if (!nativeLoaded || handle == 0L || left.isEmpty() || left.size != right.size || sampleRateHz <= 0) {
            return null
        }
        val outSrBox = IntArray(1) { sampleRateHz }
        val packed = nativeProcessStereoVocals(handle, left, right, sampleRateHz, outSrBox) ?: return null
        if (packed.size < 2 || packed.size % 2 != 0) return null
        val outLen = packed.size / 2
        val outLeft = packed.copyOfRange(0, outLen)
        val outRight = packed.copyOfRange(outLen, packed.size)
        val actualSr = if (outSrBox[0] > 0) outSrBox[0] else sampleRateHz
        return StereoAudioBuffer(left = outLeft, right = outRight, sampleRateHz = actualSr)
    }

    fun destroy(handle: Long) {
        if (!nativeLoaded || handle == 0L) return
        nativeDestroy(handle)
    }

    private external fun nativeIsCApiAvailable(): Boolean

    private external fun nativeCreateSpleeter(
        vocalsModelPath: String,
        accompanimentModelPath: String,
        numThreads: Int,
    ): Long

    private external fun nativeCreateUvr(
        uvrModelPath: String,
        numThreads: Int,
    ): Long

    private external fun nativeProcessStereoVocals(
        handle: Long,
        left: FloatArray,
        right: FloatArray,
        sampleRate: Int,
        outSampleRate: IntArray,
    ): FloatArray?

    private external fun nativeDestroy(handle: Long)
}

/**
 * Demucs- and UVR-inspired chunked stereo vocal isolation processor:
 * - Overlapped segment chunking (25% overlap) keeps peak RAM bounded on 4 GB Android devices.
 * - Analytical power-weighted crossfade (`wOld + wNew == 1.0`) eliminates both seam clicks and
 *   the ~53 MB full-track weight-accumulator buffer on 5-minute stereo songs.
 * - Symmetric reflection edge padding protects syllables right at chunk starts and ends.
 * - Automatic output-sample-rate resampling keeps timestamps locked even when input != 44.1 kHz.
 * - UVR `compensate` gain scaling + peak-safe soft limiting restores quiet vocal presence for Parakeet ASR.
 * - Cooperative coroutine cancellation and live per-chunk progress between every segment.
 */
object VocalIsolationChunkedProcessor {

    data class ChunkConfig(
        val segmentSeconds: Float,
        val overlapRatio: Float = 0.25f,
        val transitionPower: Float = 1.5f,
        val edgePadSeconds: Float = 0.5f,
        val vocalGainCompensation: Float = 1.035f,
        val enablePolarityDenoise: Boolean = false,
        val enableShiftPass: Boolean = false,
    )

    val SPLEETER_DEFAULT = ChunkConfig(
        segmentSeconds = 12f,
        overlapRatio = 0.25f,
        transitionPower = 1.5f,
        edgePadSeconds = 0.5f,
        vocalGainCompensation = 1.04f,
    )

    val UVR_MDXNET_DEFAULT = ChunkConfig(
        segmentSeconds = 10f,
        overlapRatio = 0.25f,
        transitionPower = 1.5f,
        edgePadSeconds = 0.5f,
        vocalGainCompensation = 1.035f,
    )

    fun separateStereoChunked(
        stereo: StereoAudioBuffer,
        config: ChunkConfig,
        onProgress: ((Int) -> Unit)? = null,
        checkCancelled: () -> Unit = {},
        processChunk: (left: FloatArray, right: FloatArray, sampleRateHz: Int) -> StereoAudioBuffer?,
    ): StereoAudioBuffer? {
        val totalSamples = min(stereo.left.size, stereo.right.size)
        val sr = stereo.sampleRateHz
        if (totalSamples <= 0 || sr <= 0) return null

        val segmentSamples = max(sr, (sr * config.segmentSeconds).toInt()).coerceAtMost(totalSamples)
        // Cap overlap at 0.5 so at most two consecutive chunks overlap at any sample index.
        val overlapRatio = config.overlapRatio.coerceIn(0f, 0.5f)
        val stride = max(1, ((1f - overlapRatio) * segmentSamples).toInt())
        val padSamples = max(0, (sr * config.edgePadSeconds).toInt()).coerceAtMost(segmentSamples / 2)
        val power = config.transitionPower.coerceAtLeast(1f)
        val gain = config.vocalGainCompensation.coerceIn(0.5f, 2.0f)

        val outLeft = FloatArray(totalSamples)
        val outRight = FloatArray(totalSamples)

        // Compute deterministic chunk start offsets so the final chunk always reaches totalSamples.
        val offsets = ArrayList<Int>()
        var pos = 0
        while (pos < totalSamples) {
            offsets.add(pos)
            if (pos + segmentSamples >= totalSamples) break
            pos += stride
        }
        val totalChunks = max(1, offsets.size)

        // Reusable padded chunk buffers for full-length chunks to minimize GC churn on 4 GB RAM.
        val fullPaddedLen = segmentSamples + 2 * padSamples
        val reusableLeft = FloatArray(fullPaddedLen)
        val reusableRight = FloatArray(fullPaddedLen)
        var writtenUpTo = 0

        for ((chunkIdx, start) in offsets.withIndex()) {
            checkCancelled()
            val end = min(totalSamples, start + segmentSamples)
            val chunkLen = end - start
            if (chunkLen <= 0) continue

            val paddedLen = chunkLen + 2 * padSamples
            val chunkLeft = if (paddedLen == fullPaddedLen) reusableLeft else FloatArray(paddedLen)
            val chunkRight = if (paddedLen == fullPaddedLen) reusableRight else FloatArray(paddedLen)
            fillReflectedPaddedSlice(stereo.left, totalSamples, start, padSamples, chunkLeft)
            fillReflectedPaddedSlice(stereo.right, totalSamples, start, padSamples, chunkRight)

            val rawSeparated = runChunkWithOptionalPasses(
                chunkLeft = chunkLeft,
                chunkRight = chunkRight,
                sampleRateHz = sr,
                enablePolarityDenoise = config.enablePolarityDenoise,
                enableShiftPass = config.enableShiftPass,
                checkCancelled = checkCancelled,
                processChunk = processChunk,
            ) ?: return null
            val separated = if (rawSeparated.sampleRateHz > 0 && rawSeparated.sampleRateHz != sr) {
                resampleStereoLinear(rawSeparated, targetSampleRateHz = sr, targetLength = paddedLen)
            } else {
                rawSeparated
            }
            val sepLen = min(separated.left.size, separated.right.size)
            if (sepLen <= padSamples) return null

            // Always anchor coreStart at padSamples so tail truncation never pulls reflected pad audio.
            val coreStart = padSamples
            val usableLen = min(chunkLen, sepLen - coreStart)
            if (usableLen <= 0) return null

            val overlapLen = max(0, min(usableLen, writtenUpTo - start))
            for (i in 0 until usableLen) {
                val dstIdx = start + i
                val sL = softLimitSample(separated.left[coreStart + i] * gain)
                val sR = softLimitSample(separated.right[coreStart + i] * gain)
                if (i < overlapLen && overlapLen > 0) {
                    // Demucs power-weighted crossfade normalized analytically (wOld + wNew == 1.0).
                    val t = ((i + 0.5f) / overlapLen.toFloat()).coerceIn(0f, 1f)
                    val a = t.pow(power)
                    val b = (1f - t).pow(power)
                    val wNew = a / (a + b)
                    val wOld = 1f - wNew
                    outLeft[dstIdx] = outLeft[dstIdx] * wOld + sL * wNew
                    outRight[dstIdx] = outRight[dstIdx] * wOld + sR * wNew
                } else {
                    outLeft[dstIdx] = sL
                    outRight[dstIdx] = sR
                }
            }
            writtenUpTo = max(writtenUpTo, start + usableLen)

            val pct = (((chunkIdx + 1) * 100) / totalChunks).coerceIn(1, 100)
            onProgress?.invoke(pct)
        }

        return StereoAudioBuffer(left = outLeft, right = outRight, sampleRateHz = sr)
    }

    private fun runChunkWithOptionalPasses(
        chunkLeft: FloatArray,
        chunkRight: FloatArray,
        sampleRateHz: Int,
        enablePolarityDenoise: Boolean,
        enableShiftPass: Boolean,
        checkCancelled: () -> Unit,
        processChunk: (left: FloatArray, right: FloatArray, sampleRateHz: Int) -> StereoAudioBuffer?,
    ): StereoAudioBuffer? {
        val base = runPolarityAwarePass(
            left = chunkLeft,
            right = chunkRight,
            sampleRateHz = sampleRateHz,
            enablePolarityDenoise = enablePolarityDenoise,
            checkCancelled = checkCancelled,
            processChunk = processChunk,
        ) ?: return null

        if (!enableShiftPass || chunkLeft.size <= sampleRateHz / 2) return base
        checkCancelled()
        // Demucs shift trick: circularly shift by 0.25s, separate, unshift, and average to reduce phase artifacts.
        val shift = (sampleRateHz / 4).coerceIn(1, chunkLeft.size / 4)
        val shiftedL = FloatArray(chunkLeft.size) { i -> chunkLeft[(i + shift) % chunkLeft.size] }
        val shiftedR = FloatArray(chunkRight.size) { i -> chunkRight[(i + shift) % chunkRight.size] }
        val shiftedOut = runPolarityAwarePass(
            left = shiftedL,
            right = shiftedR,
            sampleRateHz = sampleRateHz,
            enablePolarityDenoise = enablePolarityDenoise,
            checkCancelled = checkCancelled,
            processChunk = processChunk,
        ) ?: return base

        val n = min(base.left.size, shiftedOut.left.size)
        if (n <= 0 || base.sampleRateHz != shiftedOut.sampleRateHz) return base
        val unshift = if (base.sampleRateHz == sampleRateHz) shift else ((shift.toLong() * base.sampleRateHz) / sampleRateHz).toInt().coerceIn(0, n - 1)
        val avgL = FloatArray(n)
        val avgR = FloatArray(n)
        for (i in 0 until n) {
            val sIdx = (i - unshift + n) % n
            avgL[i] = 0.5f * (base.left[i] + shiftedOut.left[sIdx])
            avgR[i] = 0.5f * (base.right[i] + shiftedOut.right[sIdx])
        }
        return StereoAudioBuffer(avgL, avgR, base.sampleRateHz)
    }

    private fun runPolarityAwarePass(
        left: FloatArray,
        right: FloatArray,
        sampleRateHz: Int,
        enablePolarityDenoise: Boolean,
        checkCancelled: () -> Unit,
        processChunk: (left: FloatArray, right: FloatArray, sampleRateHz: Int) -> StereoAudioBuffer?,
    ): StereoAudioBuffer? {
        val pos = processChunk(left, right, sampleRateHz) ?: return null
        if (!enablePolarityDenoise) return pos
        checkCancelled()
        // UVR polarity-flip denoise: (out(+x) - out(-x)) / 2 cancels DC/polarity-asymmetric ringing.
        val negL = FloatArray(left.size) { i -> -left[i] }
        val negR = FloatArray(right.size) { i -> -right[i] }
        val neg = processChunk(negL, negR, sampleRateHz) ?: return pos
        val n = min(pos.left.size, neg.left.size)
        if (n <= 0 || pos.sampleRateHz != neg.sampleRateHz) return pos
        val outL = FloatArray(n) { i -> 0.5f * (pos.left[i] - neg.left[i]) }
        val outR = FloatArray(n) { i -> 0.5f * (pos.right[i] - neg.right[i]) }
        return StereoAudioBuffer(outL, outR, pos.sampleRateHz)
    }

    internal fun softLimitSample(value: Float): Float {
        if (!value.isFinite()) return 0f
        val knee = 0.92f
        val absVal = abs(value)
        if (absVal <= knee) return value
        val sign = if (value >= 0f) 1f else -1f
        val headroom = 1f - knee
        return sign * (knee + headroom * tanh(((absVal - knee) / headroom).toDouble()).toFloat())
    }

    private fun resampleStereoLinear(
        input: StereoAudioBuffer,
        targetSampleRateHz: Int,
        targetLength: Int,
    ): StereoAudioBuffer {
        val srcLen = min(input.left.size, input.right.size)
        if (srcLen <= 1 || targetLength <= 0) {
            return StereoAudioBuffer(FloatArray(0), FloatArray(0), targetSampleRateHz)
        }
        val ratio = input.sampleRateHz.toDouble() / targetSampleRateHz.toDouble()
        val dstLen = min(targetLength, max(1, (srcLen / ratio).roundToInt()))
        val outL = FloatArray(dstLen)
        val outR = FloatArray(dstLen)
        val lastSrc = srcLen - 1
        for (i in 0 until dstLen) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, lastSrc)
            val idx1 = min(idx0 + 1, lastSrc)
            val frac = (srcPos - idx0).toFloat().coerceIn(0f, 1f)
            outL[i] = input.left[idx0] * (1f - frac) + input.left[idx1] * frac
            outR[i] = input.right[idx0] * (1f - frac) + input.right[idx1] * frac
        }
        return StereoAudioBuffer(left = outL, right = outR, sampleRateHz = targetSampleRateHz)
    }

    private fun fillReflectedPaddedSlice(
        source: FloatArray,
        totalLen: Int,
        start: Int,
        padSamples: Int,
        dest: FloatArray,
    ) {
        for (i in dest.indices) {
            val srcPos = start + (i - padSamples)
            val reflected = reflectIndex(srcPos, totalLen)
            dest[i] = source[reflected]
        }
    }

    private fun reflectIndex(idx: Int, length: Int): Int {
        if (length <= 1) return 0
        var p = idx
        while (p < 0 || p >= length) {
            if (p < 0) p = -p
            if (p >= length) p = (2 * length - 2) - p
        }
        return p.coerceIn(0, length - 1)
    }
}
