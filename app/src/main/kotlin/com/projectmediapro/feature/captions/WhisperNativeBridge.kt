package com.projectmediapro.feature.captions

import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class WhisperSegment(
    val text: String,
    val startMs: Long,
    val endMs: Long,
)

/**
 * Safe JNI wrapper around `libmediapro_whisper.so` (ggml-org/whisper.cpp).
 * Falls back gracefully ([isNativeAvailable] = false) on JVM unit tests or builds where native
 * whisper.cpp was not compiled.
 *
 * [nativeLock] is the ONE monitor shared by transcription and model deletion. Deletion must go
 * through [withNativeLock] so it can never unlink a model that C++ is actively reading.
 */
object WhisperNativeBridge {
    private val nativeLock = Any()
    private val abortRequested = AtomicBoolean(false)

    val isNativeAvailable: Boolean by lazy {
        try {
            System.loadLibrary("mediapro_whisper")
            true
        } catch (ignored: UnsatisfiedLinkError) {
            false
        } catch (ignored: SecurityException) {
            false
        }
    }

    /** Blocking form of the shared native critical section (used by transcription and tests). */
    fun <T> withNativeLockBlocking(block: () -> T): T = synchronized(nativeLock, block)

    /** Suspending form that always holds the native monitor on [ioDispatcher], never on Main. */
    suspend fun <T> withNativeLock(
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        block: () -> T,
    ): T = withContext(ioDispatcher) { withNativeLockBlocking(block) }

    /** Per-call abort token so timeouts/cancellations only abort their own Whisper job. */
    class AbortToken {
        internal val aborted = AtomicBoolean(false)
        internal val tokenLock = Any()
        internal var nativeFlagPtr: Long = 0L

        fun abort() {
            aborted.set(true)
            synchronized(tokenLock) {
                val ptr = nativeFlagPtr
                if (ptr != 0L && isNativeAvailable) {
                    nativeSetAbortFlag(ptr)
                }
            }
        }
    }

    /**
     * Transcribes 16 kHz mono float PCM in 30-second chunks, freeing the native context right
     * after completion to keep 4 GB RAM free for video export and vocal isolation.
     */
    fun transcribePcm16k(
        modelPath: String,
        samplesFloat: FloatArray,
        numThreads: Int = defaultThreadCount(),
        abortToken: AbortToken? = null,
        onProgress: ((Int) -> Unit)? = null,
    ): List<WhisperSegment>? {
        if (!isNativeAvailable || samplesFloat.isEmpty()) return null
        return transcribeChunkedInternal(
            modelPath = modelPath,
            totalSamples = samplesFloat.size,
            numThreads = numThreads,
            abortToken = abortToken,
            onProgress = onProgress,
        ) { start, end ->
            if (start == 0 && end == samplesFloat.size) samplesFloat else samplesFloat.copyOfRange(start, end)
        }
    }

    /**
     * Streaming ShortArray entry point: applies [chunkTransform] per 30-second chunk so long
     * audio never allocates a full-track FloatArray (~230 MB/hr) on 4 GB RAM devices.
     */
    fun transcribeShortPcm16k(
        modelPath: String,
        samplesShort: ShortArray,
        numThreads: Int = defaultThreadCount(),
        abortToken: AbortToken? = null,
        onProgress: ((Int) -> Unit)? = null,
        chunkTransform: (ShortArray) -> FloatArray = { VocalPreFilter.prepareForWhisper(it) },
    ): List<WhisperSegment>? {
        if (!isNativeAvailable || samplesShort.isEmpty()) return null
        return transcribeChunkedInternal(
            modelPath = modelPath,
            totalSamples = samplesShort.size,
            numThreads = numThreads,
            abortToken = abortToken,
            onProgress = onProgress,
        ) { start, end ->
            val slice = if (start == 0 && end == samplesShort.size) samplesShort else samplesShort.copyOfRange(start, end)
            chunkTransform(slice)
        }
    }

    private fun transcribeChunkedInternal(
        modelPath: String,
        totalSamples: Int,
        numThreads: Int,
        abortToken: AbortToken?,
        onProgress: ((Int) -> Unit)?,
        prepareChunk: (start: Int, end: Int) -> FloatArray,
    ): List<WhisperSegment>? {
        if (abortToken?.aborted?.get() == true) return null
        return withNativeLockBlocking {
            // Re-check per-call abort after acquiring nativeLock so timed-out queued jobs exit immediately.
            if (abortToken?.aborted?.get() == true || Thread.currentThread().isInterrupted) {
                return@withNativeLockBlocking null
            }
            abortRequested.set(false)
            val flagPtr = nativeCreateAbortFlag()
            if (abortToken != null) {
                synchronized(abortToken.tokenLock) {
                    abortToken.nativeFlagPtr = flagPtr
                    if (abortToken.aborted.get() && flagPtr != 0L) {
                        nativeSetAbortFlag(flagPtr)
                    }
                }
            }
            var ctx = 0L
            try {
                if (abortToken?.aborted?.get() == true) return@withNativeLockBlocking null
                ctx = nativeInitContext(modelPath)
                if (ctx == 0L) return@withNativeLockBlocking null
                val safeThreads = numThreads.coerceIn(1, 6)
                val totalChunks = ((totalSamples + CHUNK_SAMPLES - 1) / CHUNK_SAMPLES).coerceAtLeast(1)
                val out = ArrayList<WhisperSegment>(totalChunks * 4)
                var offsetSamples = 0
                var chunkIndex = 0
                while (offsetSamples < totalSamples) {
                    if (abortToken?.aborted?.get() == true || abortRequested.get() || Thread.currentThread().isInterrupted) {
                        return@withNativeLockBlocking null
                    }
                    val endSamples = minOf(totalSamples, offsetSamples + CHUNK_SAMPLES)
                    val chunk = prepareChunk(offsetSamples, endSamples)
                    val status = nativeFullTranscribe(ctx, safeThreads, chunk, flagPtr)
                    if (status != 0 || abortToken?.aborted?.get() == true || abortRequested.get()) {
                        return@withNativeLockBlocking null
                    }
                    val chunkOffsetMs = (offsetSamples.toLong() * 1_000L) / SAMPLE_RATE_HZ
                    val count = nativeGetSegmentCount(ctx).coerceAtLeast(0)
                    for (i in 0 until count) {
                        val rawText = String(nativeGetSegmentTextBytes(ctx, i), Charsets.UTF_8).trim()
                        if (rawText.isEmpty()) continue
                        val startMs = chunkOffsetMs + nativeGetSegmentT0Ms(ctx, i).coerceAtLeast(0L)
                        val endMs = (chunkOffsetMs + nativeGetSegmentT1Ms(ctx, i)).coerceAtLeast(startMs + MIN_SEGMENT_MS)
                        out.add(WhisperSegment(text = rawText, startMs = startMs, endMs = endMs))
                    }
                    chunkIndex++
                    onProgress?.invoke(((chunkIndex * 100) / totalChunks).coerceIn(0, 100))
                    offsetSamples = endSamples
                }
                out
            } finally {
                if (ctx != 0L) nativeFreeContext(ctx)
                if (abortToken != null) {
                    synchronized(abortToken.tokenLock) {
                        abortToken.nativeFlagPtr = 0L
                        if (flagPtr != 0L) nativeDestroyAbortFlag(flagPtr)
                    }
                } else if (flagPtr != 0L) {
                    nativeDestroyAbortFlag(flagPtr)
                }
            }
        }
    }

    /** Lock-free abort request: safe to call from any thread while native inference is running. */
    fun requestAbort() {
        abortRequested.set(true)
        if (isNativeAvailable) {
            nativeRequestAbort()
        }
    }

    /**
     * Detects big performance CPU core count on Android big.LITTLE SoCs so whisper.cpp does not
     * stall fast performance cores waiting on slow efficiency cores at barrier syncs.
     */
    internal fun defaultThreadCount(): Int {
        val totalCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val fallback = (totalCores / 2).coerceIn(1, 4).coerceAtMost(totalCores)
        return try {
            val maxFreqs = ArrayList<Long>(totalCores)
            for (cpu in 0 until totalCores) {
                val freqFile = File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq")
                if (!freqFile.isFile) continue
                val khz = freqFile.readText().trim().toLongOrNull() ?: continue
                if (khz > 0L) maxFreqs.add(khz)
            }
            if (maxFreqs.isEmpty()) return fallback
            val peak = maxFreqs.maxOrNull() ?: return fallback
            val threshold = (peak * 4L) / 5L
            val bigCores = maxFreqs.count { it >= threshold }
            bigCores.coerceIn(2, 6).coerceAtMost(totalCores)
        } catch (ignored: IOException) {
            fallback
        } catch (ignored: SecurityException) {
            fallback
        }
    }

    private const val SAMPLE_RATE_HZ = 16_000L
    private const val CHUNK_SAMPLES = 16_000 * 30
    private const val MIN_SEGMENT_MS = 80L

    private external fun nativeRequestAbort()
    private external fun nativeCreateAbortFlag(): Long
    private external fun nativeSetAbortFlag(flagPtr: Long)
    private external fun nativeDestroyAbortFlag(flagPtr: Long)
    private external fun nativeInitContext(modelPath: String): Long
    private external fun nativeFreeContext(contextPtr: Long)
    private external fun nativeFullTranscribe(contextPtr: Long, numThreads: Int, audioData: FloatArray, abortFlagPtr: Long): Int
    private external fun nativeGetSegmentCount(contextPtr: Long): Int
    private external fun nativeGetSegmentTextBytes(contextPtr: Long, index: Int): ByteArray
    private external fun nativeGetSegmentT0Ms(contextPtr: Long, index: Int): Long
    private external fun nativeGetSegmentT1Ms(contextPtr: Long, index: Int): Long
}
