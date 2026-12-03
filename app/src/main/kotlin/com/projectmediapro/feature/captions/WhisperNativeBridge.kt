package com.projectmediapro.feature.captions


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


    fun transcribePcm16k(
        modelPath: String,
        samplesFloat: FloatArray,
        numThreads: Int = defaultThreadCount(),
    ): List<WhisperSegment>? {
        if (!isNativeAvailable || samplesFloat.isEmpty()) return null
        return withNativeLockBlocking {
            val ctx = nativeInitContext(modelPath)
            if (ctx == 0L) return@withNativeLockBlocking null
            try {
                val status = nativeFullTranscribe(ctx, numThreads.coerceIn(1, 4), samplesFloat)
                if (status != 0) return@withNativeLockBlocking null
                val count = nativeGetSegmentCount(ctx).coerceAtLeast(0)
                buildList(count) {
                    for (i in 0 until count) {
                        val rawText = String(nativeGetSegmentTextBytes(ctx, i), Charsets.UTF_8).trim()
                        if (rawText.isEmpty()) continue
                        val startMs = nativeGetSegmentT0Ms(ctx, i).coerceAtLeast(0L)
                        val endMs = nativeGetSegmentT1Ms(ctx, i).coerceAtLeast(startMs + MIN_SEGMENT_MS)
                        add(WhisperSegment(text = rawText, startMs = startMs, endMs = endMs))
                    }
                }
            } finally {
                nativeFreeContext(ctx)
            }
        }
    }


    /** Lock-free abort request: safe to call from any thread while native inference is running. */
    fun requestAbort() {
        if (isNativeAvailable) {
            nativeRequestAbort()
        }
    }


    private fun defaultThreadCount(): Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)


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
