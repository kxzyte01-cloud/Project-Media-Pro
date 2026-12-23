package com.projectmediapro.app.playback.effects

import com.projectmediapro.core.model.DepthBlurConfig
import com.projectmediapro.feature.captions.SherpaNativeLock
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Pure-JVM mathematical reference for Depth Anything V2 Small (ailia-models) RGBA preprocessing,
 * relative depth min-max normalization, Circle of Confusion (CoC), and 2.5D parallax displacement.
 * Matches `mediapro_depth_blur_jni.cpp` and `DepthBlurGlEffect.COMPOSITE_FRAGMENT_SHADER` 1:1.
 */
object DepthBlurMath {
    const val INPUT_SIZE: Int = 252
    const val PIXEL_COUNT: Int = INPUT_SIZE * INPUT_SIZE
    const val RGBA_BYTE_COUNT: Int = PIXEL_COUNT * 4
    const val NCHW_FLOAT_COUNT: Int = PIXEL_COUNT * 3

    // Maximum UV displacement at full parallax strength (2.8% of frame), paired with 6.2% safety zoom (2.92% margin > 2.8%).
    const val MAX_PARALLAX_UV: Float = 0.028f
    const val MAX_PARALLAX_ZOOM: Float = 0.062f

    private const val INV_255: Float = 1f / 255f
    private const val MEAN_R: Float = 0.485f
    private const val MEAN_G: Float = 0.456f
    private const val MEAN_B: Float = 0.406f
    private const val INV_STD_R: Float = 1f / 0.229f
    private const val INV_STD_G: Float = 1f / 0.224f
    private const val INV_STD_B: Float = 1f / 0.225f

    /**
     * Converts RGBA8888 (252x252, row 0 = top) to NCHW float32 [1, 3, 252, 252] using the
     * exact ImageNet normalization from `ailia-ai/ailia-models` `depth_anything_v2.py` (`image / 255.0`).
     */
    fun rgba252ToNchw(rgbaBytes: ByteArray, outNchw: FloatArray) {
        require(rgbaBytes.size == RGBA_BYTE_COUNT) {
            "Expected $RGBA_BYTE_COUNT RGBA bytes, got ${rgbaBytes.size}"
        }
        require(outNchw.size == NCHW_FLOAT_COUNT) {
            "Expected $NCHW_FLOAT_COUNT NCHW floats, got ${outNchw.size}"
        }
        val gOffset = PIXEL_COUNT
        val bOffset = PIXEL_COUNT * 2
        for (i in 0 until PIXEL_COUNT) {
            val base = i * 4
            val r = (rgbaBytes[base].toInt() and 0xFF) * INV_255
            val g = (rgbaBytes[base + 1].toInt() and 0xFF) * INV_255
            val b = (rgbaBytes[base + 2].toInt() and 0xFF) * INV_255
            outNchw[i] = (r - MEAN_R) * INV_STD_R
            outNchw[gOffset + i] = (g - MEAN_G) * INV_STD_G
            outNchw[bOffset + i] = (b - MEAN_B) * INV_STD_B
        }
    }

    /**
     * Min-max normalizes raw Depth Anything V2 relative disparity floats into `[0..255]` bytes
     * (`255` = nearest foreground, `0` = farthest background). Flat/constant maps fill with mid-depth `128`.
     */
    fun normalizeDepthToBytes(raw: FloatArray, outDepth: ByteArray): Boolean {
        require(raw.size >= outDepth.size) {
            "Raw depth buffer (${raw.size}) smaller than output (${outDepth.size})"
        }
        var minVal = Float.POSITIVE_INFINITY
        var maxVal = Float.NEGATIVE_INFINITY
        for (i in outDepth.indices) {
            val v = raw[i]
            if (v.isFinite()) {
                if (v < minVal) minVal = v
                if (v > maxVal) maxVal = v
            }
        }
        val span = maxVal - minVal
        if (!span.isFinite() || span < 1e-6f) {
            outDepth.fill(128.toByte())
            return false
        }
        val invSpan = 1f / span
        for (i in outDepth.indices) {
            val v = raw[i]
            val norm = if (v.isFinite()) ((v - minVal) * invSpan).coerceIn(0f, 1f) else 0.5f
            outDepth[i] = (norm * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
        return true
    }

    /**
     * Computes normalized Circle of Confusion `[0..1]` for a pixel at [depth] (`1.0` = nearest, `0.0` = farthest).
     * Matches `DepthBlurGlEffect.COMPOSITE_FRAGMENT_SHADER` 1:1.
     */
    fun computeCircleOfConfusion(
        depth: Float,
        focalDepth: Float,
        focusRange: Float,
        blurStrength: Float,
        invertFocus: Boolean,
    ): Float {
        val safeDepth = if (depth.isFinite()) depth.coerceIn(0f, 1f) else 0.5f
        val safeFocal = if (focalDepth.isFinite()) focalDepth.coerceIn(0f, 1f) else DepthBlurConfig.DEFAULT_FOCAL_DEPTH
        val safeRange = if (focusRange.isFinite()) {
            focusRange.coerceIn(DepthBlurConfig.MIN_FOCUS_RANGE, DepthBlurConfig.MAX_FOCUS_RANGE)
        } else {
            DepthBlurConfig.DEFAULT_FOCUS_RANGE
        }
        val safeBlur = if (blurStrength.isFinite()) blurStrength.coerceIn(0f, 1f) else 0f
        if (safeBlur <= 0.001f) return 0f
        val dist = abs(safeDepth - safeFocal)
        val raw = ((dist - safeRange) / max(1f - safeRange, 0.05f)).coerceIn(0f, 1f)
        val shaped = if (invertFocus) 1f - raw else raw
        return (shaped * safeBlur).coerceIn(0f, 1f)
    }

    /**
     * Computes 2.5D depth parallax UV offset `(dx, dy)` pivoted at [focalDepth] so in-focus subjects
     * remain stationary while foreground and background shift in opposite directions.
     * Matches `DepthBlurGlEffect.COMPOSITE_FRAGMENT_SHADER` 1:1.
     */
    fun computeParallaxOffset(
        depth: Float,
        focalDepth: Float,
        parallaxStrength: Float,
        parallaxSpeed: Float,
        timeSec: Float,
    ): Pair<Float, Float> {
        val safeStrength = if (parallaxStrength.isFinite()) parallaxStrength.coerceIn(0f, 1f) else 0f
        if (safeStrength <= 0.001f) return 0f to 0f
        val safeDepth = if (depth.isFinite()) depth.coerceIn(0f, 1f) else 0.5f
        val safeFocal = if (focalDepth.isFinite()) focalDepth.coerceIn(0f, 1f) else DepthBlurConfig.DEFAULT_FOCAL_DEPTH
        val safeSpeed = if (parallaxSpeed.isFinite()) {
            parallaxSpeed.coerceIn(DepthBlurConfig.MIN_PARALLAX_SPEED, DepthBlurConfig.MAX_PARALLAX_SPEED)
        } else {
            DepthBlurConfig.DEFAULT_PARALLAX_SPEED
        }
        val safeTime = if (timeSec.isFinite()) timeSec else 0f
        val fracCycle = (((safeTime.toDouble() * safeSpeed.toDouble()) % 1.0) + 1.0) % 1.0
        val phase = fracCycle * (2.0 * PI)
        val swayX = sin(phase).toFloat()
        val swayY = (0.45 * cos(phase)).toFloat()
        val scale = (safeDepth - safeFocal) * safeStrength * MAX_PARALLAX_UV
        return (swayX * scale) to (swayY * scale)
    }
}

/**
 * JNI bridge into `libmediapro_whisper.so` (`mediapro_depth_blur_jni.cpp`), dynamically resolving
 * `OrtGetApiBase` from the already-bundled `libonnxruntime.so` (zero extra AARs).
 */
object DepthBlurNativeBridge {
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

    fun estimateDepthRgba252(handle: Long, rgbaBytes: ByteArray): ByteArray? {
        if (!libraryLoaded || handle <= 0L || rgbaBytes.size != DepthBlurMath.RGBA_BYTE_COUNT) {
            return null
        }
        return runCatching { nativeEstimateDepthRgba252(handle, rgbaBytes) }.getOrNull()
    }

    fun destroy(handle: Long) {
        if (!libraryLoaded || handle <= 0L) return
        runCatching { nativeDestroy(handle) }
    }

    private external fun nativeIsAvailable(): Boolean
    private external fun nativeCreate(modelPath: String, numThreads: Int): Long
    private external fun nativeEstimateDepthRgba252(handle: Long, rgbaBytes: ByteArray): ByteArray?
    private external fun nativeDestroy(handle: Long)
}

/**
 * Process-wide reactive registry tracking the installed Depth Anything V2 Small ONNX model file
 * and recommended intra-op thread count for offline Depth Blur & Parallax.
 */
object DepthBlurRegistry {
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
 * Stateful, thread-safe offline Depth Anything V2 Small estimator for a single preview or export
 * pipeline instance. Lazily initializes the native ONNX Runtime session on first frame and
 * coordinates safely with [SherpaNativeLock] so model deletion never races with inference.
 */
class DepthBlurEngine(
    private val modelFileProvider: () -> File? = { DepthBlurRegistry.currentModelFile() },
    private val threadsProvider: () -> Int = { DepthBlurRegistry.currentIntraOpThreads() },
) {
    private val lock = Any()
    private val released = AtomicBoolean(false)
    private var nativeHandle: Long = 0L
    private var loadedModelPath: String? = null

    /**
     * Estimates a 252x252 normalized relative depth map (`63,504` bytes, row 0 = top,
     * `255` = nearest foreground, `0` = farthest background), or `null` if unavailable/released.
     */
    fun estimateDepthRgba252(rgbaBytes: ByteArray): ByteArray? {
        if (released.get() || rgbaBytes.size != DepthBlurMath.RGBA_BYTE_COUNT) return null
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
                    DepthBlurNativeBridge.destroy(nativeHandle)
                    nativeHandle = 0L
                    loadedModelPath = null
                }
                if (nativeHandle == 0L) {
                    if (!DepthBlurNativeBridge.isAvailable()) return@withInferenceLock null
                    val created = DepthBlurNativeBridge.create(targetPath, threadsProvider())
                    if (created <= 0L) return@withInferenceLock null
                    nativeHandle = created
                    loadedModelPath = targetPath
                }
                val depth = DepthBlurNativeBridge.estimateDepthRgba252(nativeHandle, rgbaBytes)
                if (depth != null && depth.size == DepthBlurMath.PIXEL_COUNT) depth else null
            }
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        synchronized(lock) {
            if (nativeHandle != 0L) {
                DepthBlurNativeBridge.destroy(nativeHandle)
                nativeHandle = 0L
                loadedModelPath = null
            }
        }
    }

    private fun releaseSessionLocked() {
        synchronized(lock) {
            if (nativeHandle != 0L) {
                DepthBlurNativeBridge.destroy(nativeHandle)
                nativeHandle = 0L
                loadedModelPath = null
            }
        }
    }
}
