package com.projectmediapro.app.playback.effects

import com.projectmediapro.feature.captions.SherpaNativeLock
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-JVM mathematical reference for U-2-Netp (ailia-models) RGBA preprocessing,
 * saliency min-max normalization, and edge choke/feather matte shaping.
 * Matches `mediapro_auto_cutout_jni.cpp` and `AutoCutoutGlEffect.COMPOSITE_FRAGMENT_SHADER` 1:1.
 */
object AutoCutoutMath {
    const val INPUT_SIZE: Int = 320
    const val PIXEL_COUNT: Int = INPUT_SIZE * INPUT_SIZE
    const val RGBA_BYTE_COUNT: Int = PIXEL_COUNT * 4
    const val NCHW_FLOAT_COUNT: Int = PIXEL_COUNT * 3

    private const val MEAN_R: Float = 0.485f
    private const val MEAN_G: Float = 0.456f
    private const val MEAN_B: Float = 0.406f
    private const val INV_STD_R: Float = 1f / 0.229f
    private const val INV_STD_G: Float = 1f / 0.224f
    private const val INV_STD_B: Float = 1f / 0.225f

    /**
     * Converts RGBA8888 (320x320, row 0 = top) to NCHW float32 [1, 3, 320, 320] using the
     * exact ImageNet normalization from `ailia-ai/ailia-models` `u2net_utils.py`.
     * Returns `false` for all-black frames (avoiding division by zero).
     */
    fun rgba320ToNchw(rgbaBytes: ByteArray, outNchw: FloatArray): Boolean {
        require(rgbaBytes.size == RGBA_BYTE_COUNT) {
            "Expected $RGBA_BYTE_COUNT RGBA bytes, got ${rgbaBytes.size}"
        }
        require(outNchw.size == NCHW_FLOAT_COUNT) {
            "Expected $NCHW_FLOAT_COUNT NCHW floats, got ${outNchw.size}"
        }
        var maxByte = 0
        for (i in 0 until PIXEL_COUNT) {
            val base = i * 4
            val r = rgbaBytes[base].toInt() and 0xFF
            val g = rgbaBytes[base + 1].toInt() and 0xFF
            val b = rgbaBytes[base + 2].toInt() and 0xFF
            if (r > maxByte) maxByte = r
            if (g > maxByte) maxByte = g
            if (b > maxByte) maxByte = b
        }
        if (maxByte == 0) {
            outNchw.fill(0f)
            return false
        }
        val invMax = 1f / maxByte.toFloat()
        val gOffset = PIXEL_COUNT
        val bOffset = PIXEL_COUNT * 2
        for (i in 0 until PIXEL_COUNT) {
            val base = i * 4
            val r = (rgbaBytes[base].toInt() and 0xFF) * invMax
            val g = (rgbaBytes[base + 1].toInt() and 0xFF) * invMax
            val b = (rgbaBytes[base + 2].toInt() and 0xFF) * invMax
            outNchw[i] = (r - MEAN_R) * INV_STD_R
            outNchw[gOffset + i] = (g - MEAN_G) * INV_STD_G
            outNchw[bOffset + i] = (b - MEAN_B) * INV_STD_B
        }
        return true
    }

    /**
     * Min-max normalizes raw U-2-Netp saliency floats into `[0..255]` alpha bytes.
     * Non-finite values clamp to 0; flat/constant maps return all zeros cleanly.
     */
    fun normalizeSaliencyToMaskBytes(raw: FloatArray, outMask: ByteArray): Boolean {
        require(raw.size >= outMask.size) {
            "Raw saliency buffer (${raw.size}) smaller than mask (${outMask.size})"
        }
        var minVal = Float.POSITIVE_INFINITY
        var maxVal = Float.NEGATIVE_INFINITY
        for (i in outMask.indices) {
            val v = raw[i]
            if (v.isFinite()) {
                if (v < minVal) minVal = v
                if (v > maxVal) maxVal = v
            }
        }
        val span = maxVal - minVal
        if (!span.isFinite() || span < 1e-6f) {
            outMask.fill(0)
            return false
        }
        val invSpan = 1f / span
        for (i in outMask.indices) {
            val v = raw[i]
            val norm = if (v.isFinite()) ((v - minVal) * invSpan).coerceIn(0f, 1f) else 0f
            outMask[i] = (norm * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
        return true
    }

    /**
     * Shapes a raw `[0..1]` neural matte value using edge choke, edge feather, and invert.
     * Matches `AutoCutoutGlEffect.COMPOSITE_FRAGMENT_SHADER` 1:1.
     */
    fun shapeMatteAlpha(
        rawAlpha: Float,
        edgeChoke: Float,
        edgeFeather: Float,
        inverted: Boolean,
    ): Float {
        val safeRaw = if (rawAlpha.isFinite()) rawAlpha.coerceIn(0f, 1f) else 0f
        val safeChoke = if (edgeChoke.isFinite()) edgeChoke.coerceIn(-0.35f, 0.35f) else 0f
        val safeFeather = if (edgeFeather.isFinite()) edgeFeather.coerceIn(0f, 0.45f) else 0.08f
        val threshold = (0.5f + safeChoke).coerceIn(0.05f, 0.95f)
        val halfFeather = max(safeFeather * 0.5f, 0.01f)
        val edge0 = max(0f, threshold - halfFeather)
        val edge1 = min(1f, threshold + halfFeather)
        val denom = max(edge1 - edge0, 1e-4f)
        val t = ((safeRaw - edge0) / denom).coerceIn(0f, 1f)
        val smooth = t * t * (3f - 2f * t)
        return (if (inverted) 1f - smooth else smooth).coerceIn(0f, 1f)
    }
}

/**
 * JNI bridge into `libmediapro_whisper.so` (`mediapro_auto_cutout_jni.cpp`), which dynamically
 * resolves `OrtGetApiBase` from the already-bundled `libonnxruntime.so` (zero extra AARs).
 */
object AutoCutoutNativeBridge {
    private val libraryLoaded: Boolean by lazy {
        try {
            System.loadLibrary("mediapro_whisper")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun isAvailable(): Boolean = libraryLoaded && runCatching { nativeIsAvailable() }.getOrDefault(false)

    fun create(modelPath: String, numThreads: Int): Long {
        if (!libraryLoaded || modelPath.isBlank()) return 0L
        return runCatching { nativeCreate(modelPath, numThreads.coerceIn(1, 4)) }.getOrDefault(0L)
    }

    fun segmentRgba320(handle: Long, rgbaBytes: ByteArray): ByteArray? {
        if (!libraryLoaded || handle <= 0L || rgbaBytes.size != AutoCutoutMath.RGBA_BYTE_COUNT) {
            return null
        }
        return runCatching { nativeSegmentRgba320(handle, rgbaBytes) }.getOrNull()
    }

    fun destroy(handle: Long) {
        if (!libraryLoaded || handle <= 0L) return
        runCatching { nativeDestroy(handle) }
    }

    private external fun nativeIsAvailable(): Boolean
    private external fun nativeCreate(modelPath: String, numThreads: Int): Long
    private external fun nativeSegmentRgba320(handle: Long, rgbaBytes: ByteArray): ByteArray?
    private external fun nativeDestroy(handle: Long)
}

/**
 * Process-wide reactive registry tracking the installed U-2-Netp ONNX model file and
 * recommended intra-op thread count for offline Auto Cutout.
 */
object AutoCutoutRegistry {
    @Volatile
    private var modelFile: File? = null

    @Volatile
    private var intraOpThreads: Int = 2

    private val _isModelAvailableFlow = MutableStateFlow(false)
    val isModelAvailableFlow: StateFlow<Boolean> = _isModelAvailableFlow.asStateFlow()

    fun setModelFile(file: File?) {
        val valid = file?.takeIf { it.isFile && it.length() > 0L }
        modelFile = valid
        _isModelAvailableFlow.value = valid != null
    }

    fun setIntraOpThreads(threads: Int) {
        intraOpThreads = threads.coerceIn(1, 4)
    }

    fun currentModelFile(): File? = modelFile?.takeIf { it.isFile && it.length() > 0L }

    fun currentIntraOpThreads(): Int = intraOpThreads
}

/**
 * Stateful, thread-safe offline U-2-Netp segmentation engine for a single preview or export
 * pipeline instance. Lazily initializes the native ONNX Runtime session on first frame and
 * coordinates safely with [SherpaNativeLock] so model deletion never races with inference.
 */
class AutoCutoutEngine(
    private val modelFileProvider: () -> File? = { AutoCutoutRegistry.currentModelFile() },
    private val threadsProvider: () -> Int = { AutoCutoutRegistry.currentIntraOpThreads() },
) {
    private val lock = Any()
    private val released = AtomicBoolean(false)
    private var nativeHandle: Long = 0L
    private var loadedModelPath: String? = null

    /**
     * Segments a 320x320 upright RGBA8888 frame and returns a 320x320 single-byte alpha mask
     * (`102,400` bytes, row 0 = top), or `null` if the model is unavailable, aborted, or released.
     */
    fun segmentRgba320(rgbaBytes: ByteArray): ByteArray? {
        if (released.get() || rgbaBytes.size != AutoCutoutMath.RGBA_BYTE_COUNT) return null
        if (SherpaNativeLock.isAbortRequested()) return null
        return SherpaNativeLock.withInferenceLock {
            if (released.get() || SherpaNativeLock.isAbortRequested()) return@withInferenceLock null
            val file = modelFileProvider() ?: run {
                releaseSessionLocked()
                return@withInferenceLock null
            }
            val targetPath = file.absolutePath
            synchronized(lock) {
                if (released.get()) return@withInferenceLock null
                if (nativeHandle != 0L && loadedModelPath != targetPath) {
                    AutoCutoutNativeBridge.destroy(nativeHandle)
                    nativeHandle = 0L
                    loadedModelPath = null
                }
                if (nativeHandle == 0L) {
                    if (!AutoCutoutNativeBridge.isAvailable()) return@withInferenceLock null
                    val created = AutoCutoutNativeBridge.create(targetPath, threadsProvider())
                    if (created <= 0L) return@withInferenceLock null
                    nativeHandle = created
                    loadedModelPath = targetPath
                }
                val mask = AutoCutoutNativeBridge.segmentRgba320(nativeHandle, rgbaBytes)
                if (mask != null && mask.size == AutoCutoutMath.PIXEL_COUNT) mask else null
            }
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        synchronized(lock) {
            if (nativeHandle != 0L) {
                AutoCutoutNativeBridge.destroy(nativeHandle)
                nativeHandle = 0L
                loadedModelPath = null
            }
        }
    }

    private fun releaseSessionLocked() {
        synchronized(lock) {
            if (nativeHandle != 0L) {
                AutoCutoutNativeBridge.destroy(nativeHandle)
                nativeHandle = 0L
                loadedModelPath = null
            }
        }
    }
}
