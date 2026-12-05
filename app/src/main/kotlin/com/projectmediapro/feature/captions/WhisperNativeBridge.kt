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

    /**
     * Transcribes 16 kHz mono float PCM in 30-second chunks while keeping a single Whisper context
     * loaded (zero model reload cost), emitting real 0..100 progress after each chunk and exiting
     * cleanly between chunks on [requestAbort] or thread interruption.
     */
    fun transcribePcm16k(
        modelPath: String,
        samplesFloat: FloatArray,
        numThreads: Int = defaultThreadCount(),
        onProgress: ((Int) -> Unit)? = null,
    ): List<WhisperSegment>? {
        if (!isNativeAvailable || samplesFloat.isEmpty()) return null
        return withNativeLockBlocking {
            abortRequested.set(false)
            val ctx = nativeInitContext(modelPath)
            if (ctx == 0L) return@withNativeLockBlocking null
            try {
                val safeThreads = numThreads.coerceIn(1, 6)
                val totalSamples = samplesFloat.size
                val totalChunks = ((totalSamples + CHUNK_SAMPLES - 1) / CHUNK_SAMPLES).coerceAtLeast(1)
                val out = ArrayList<WhisperSegment>(totalChunks * 4)
                var offsetSamples = 0
                var chunkIndex = 0
                while (offsetSamples < totalSamples) {
                    if (abortRequested.get() || Thread.currentThread().isInterrupted) {
                        return@withNativeLockBlocking null
                    }
                    val endSamples = minOf(totalSamples, offsetSamples + CHUNK_SAMPLES)
                    val chunk = if (offsetSamples == 0 && endSamples == totalSamples) {
                        samplesFloat
                    } else {
                        samplesFloat.copyOfRange(offsetSamples, endSamples)
                    }
                    val status = nativeFullTranscribe(ctx, safeThreads, chunk)
                    if (status != 0 || abortRequested.get()) {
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
                nativeFreeContext(ctx)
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
    private external fun nativeInitContext(modelPath: String): Long
    private external fun nativeFreeContext(contextPtr: Long)
    private external fun nativeFullTranscribe(contextPtr: Long, numThreads: Int, audioData: FloatArray): Int
    private external fun nativeGetSegmentCount(contextPtr: Long): Int
    private external fun nativeGetSegmentTextBytes(contextPtr: Long, index: Int): ByteArray
    private external fun nativeGetSegmentT0Ms(contextPtr: Long, index: Int): Long
    private external fun nativeGetSegmentT1Ms(contextPtr: Long, index: Int): Long
}
