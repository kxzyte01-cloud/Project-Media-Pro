package com.projectmediapro.app.playback.effects

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.projectmediapro.core.model.DepthBlurConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Immutable per-clip GPU Depth Blur & 2.5D Parallax snapshot consumed at 60 FPS via @Volatile. */
data class DepthBlurParams(
    val enabled: Boolean = false,
    val blurStrength: Float = DepthBlurConfig.DEFAULT_BLUR_STRENGTH,
    val focalDepth: Float = DepthBlurConfig.DEFAULT_FOCAL_DEPTH,
    val focusRange: Float = DepthBlurConfig.DEFAULT_FOCUS_RANGE,
    val parallaxStrength: Float = 0f,
    val parallaxSpeed: Float = DepthBlurConfig.DEFAULT_PARALLAX_SPEED,
    val invertFocus: Boolean = false,
) {
    val isActive: Boolean
        get() = enabled && (blurStrength > 0.001f || parallaxStrength > 0.001f)

    fun sanitized(): DepthBlurParams = DepthBlurParams(
        enabled = enabled,
        blurStrength = if (blurStrength.isFinite()) blurStrength.coerceIn(0f, 1f) else DepthBlurConfig.DEFAULT_BLUR_STRENGTH,
        focalDepth = if (focalDepth.isFinite()) focalDepth.coerceIn(0f, 1f) else DepthBlurConfig.DEFAULT_FOCAL_DEPTH,
        focusRange = if (focusRange.isFinite()) {
            focusRange.coerceIn(DepthBlurConfig.MIN_FOCUS_RANGE, DepthBlurConfig.MAX_FOCUS_RANGE)
        } else {
            DepthBlurConfig.DEFAULT_FOCUS_RANGE
        },
        parallaxStrength = if (parallaxStrength.isFinite()) parallaxStrength.coerceIn(0f, 1f) else 0f,
        parallaxSpeed = if (parallaxSpeed.isFinite()) {
            parallaxSpeed.coerceIn(DepthBlurConfig.MIN_PARALLAX_SPEED, DepthBlurConfig.MAX_PARALLAX_SPEED)
        } else {
            DepthBlurConfig.DEFAULT_PARALLAX_SPEED
        },
        invertFocus = invertFocus,
    )

    companion object {
        val DISABLED = DepthBlurParams(enabled = false)

        fun fromConfig(config: DepthBlurConfig?): DepthBlurParams {
            if (config == null || config.isIdentity) return DISABLED
            val safe = config.sanitized()
            if (safe.isIdentity) return DISABLED
            return DepthBlurParams(
                enabled = true,
                blurStrength = safe.blurStrength,
                focalDepth = safe.focalDepth,
                focusRange = safe.focusRange,
                parallaxStrength = safe.parallaxStrength,
                parallaxSpeed = safe.parallaxSpeed,
                invertFocus = safe.invertFocus,
            )
        }
    }
}

/**
 * Offline neural monocular Depth Blur (bokeh DoF) & 2.5D Parallax GLES 2.0 effect powered by
 * Depth Anything V2 Small ONNX via `libonnxruntime.so` C API v17.
 *
 * Architecture:
 * - Downsamples each active frame on GPU into a 252x252 RGBA offscreen FBO (~248 KB readback,
 *   Y-flipped so row 0 = top of frame) with strict FBO/viewport/pack-alignment save+restore.
 * - In Export (`runSynchronously = true`), runs Depth Anything V2 Small synchronously per frame
 *   for frame-exact depth blur & parallax.
 * - In Live Preview (`runSynchronously = false`), dispatches inference asynchronously on a single
 *   worker thread (~12 Hz cadence) while compositing the latest ready depth map at full 60 FPS.
 * - Passes through cleanly when disabled or when the ONNX model is not installed.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class DepthBlurGlEffect(
    initial: DepthBlurParams = DepthBlurParams.DISABLED,
    private val paramsProvider: ((Long) -> DepthBlurParams)? = null,
    private val runSynchronously: Boolean = false,
) : GlEffect {

    @Volatile
    private var params: DepthBlurParams = initial.sanitized()

    fun update(newParams: DepthBlurParams) {
        params = newParams.sanitized()
    }

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(useHdr)

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false

    private inner class Program(useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {

        private val downsampleProgram = GlProgram(VERTEX_SHADER, DOWNSAMPLE_FRAGMENT_SHADER).apply {
            setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
            setBufferAttribute(
                "aTexCoords",
                TEXTURE_COORDS,
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
        }

        private val compositeProgram = GlProgram(VERTEX_SHADER, COMPOSITE_FRAGMENT_SHADER).apply {
            setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
            setBufferAttribute(
                "aTexCoords",
                TEXTURE_COORDS,
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
        }

        private val engine = DepthBlurEngine()
        private val previewExecutor: ExecutorService? = if (runSynchronously) {
            null
        } else {
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "MediaProDepthBlur").apply { isDaemon = true }
            }
        }

        private val savedFboBuf = IntArray(1)
        private val savedViewportBuf = IntArray(4)
        private val readbackBuf: ByteBuffer = ByteBuffer
            .allocateDirect(DepthBlurMath.RGBA_BYTE_COUNT)
            .order(ByteOrder.nativeOrder())
        private val rgbaCopy = ByteArray(DepthBlurMath.RGBA_BYTE_COUNT)
        private val depthUploadBuf: ByteBuffer = ByteBuffer
            .allocateDirect(DepthBlurMath.PIXEL_COUNT)
            .order(ByteOrder.nativeOrder())

        private var downsampleFboId: Int = 0
        private var downsampleTexId: Int = 0
        private var depthTexId: Int = 0
        private var fboReady: Boolean = false
        private var hasValidDepth: Boolean = false
        private var texelW: Float = 1f / 1080f
        private var texelH: Float = 1f / 1920f

        private val inferenceBusy = AtomicBoolean(false)
        private val depthGeneration = AtomicLong(0L)
        private val latestDepthRef = AtomicReference<ByteArray?>(null)
        private val latestDepthVersion = AtomicLong(0L)
        private var uploadedDepthVersion: Long = 0L
        private var lastDispatchNs: Long = 0L
        private val released = AtomicBoolean(false)

        init {
            initOffscreenResources()
        }

        private fun initOffscreenResources() {
            val savedFbo = IntArray(1)
            val savedTex = IntArray(1)
            val savedUnpack = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, savedFbo, 0)
            GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D, savedTex, 0)
            GLES20.glGetIntegerv(GLES20.GL_UNPACK_ALIGNMENT, savedUnpack, 0)
            try {
                val texIds = IntArray(2)
                GLES20.glGenTextures(2, texIds, 0)
                downsampleTexId = texIds[0]
                depthTexId = texIds[1]

                // 252x252 RGBA downsample render target
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, downsampleTexId)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D,
                    0,
                    GLES20.GL_RGBA,
                    DepthBlurMath.INPUT_SIZE,
                    DepthBlurMath.INPUT_SIZE,
                    0,
                    GLES20.GL_RGBA,
                    GLES20.GL_UNSIGNED_BYTE,
                    null,
                )

                val fboIds = IntArray(1)
                GLES20.glGenFramebuffers(1, fboIds, 0)
                downsampleFboId = fboIds[0]
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, downsampleFboId)
                GLES20.glFramebufferTexture2D(
                    GLES20.GL_FRAMEBUFFER,
                    GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D,
                    downsampleTexId,
                    0,
                )
                fboReady = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) ==
                    GLES20.GL_FRAMEBUFFER_COMPLETE

                // 252x252 single-channel GL_LUMINANCE depth texture (default neutral mid-depth 128)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTexId)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
                val midDepthInit = ByteArray(DepthBlurMath.PIXEL_COUNT) { 128.toByte() }
                depthUploadBuf.clear()
                depthUploadBuf.put(midDepthInit)
                depthUploadBuf.flip()
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D,
                    0,
                    GLES20.GL_LUMINANCE,
                    DepthBlurMath.INPUT_SIZE,
                    DepthBlurMath.INPUT_SIZE,
                    0,
                    GLES20.GL_LUMINANCE,
                    GLES20.GL_UNSIGNED_BYTE,
                    depthUploadBuf,
                )
                GlUtil.checkGlError()
            } finally {
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, savedUnpack[0])
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, savedFbo[0])
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, savedTex[0])
            }
        }

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            val w = inputWidth.coerceAtLeast(1)
            val h = inputHeight.coerceAtLeast(1)
            texelW = 1f / w.toFloat()
            texelH = 1f / h.toFloat()
            return Size(w, h)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            val p = (paramsProvider?.invoke(presentationTimeUs) ?: params).sanitized()
            val modelReady = DepthBlurRegistry.isModelAvailableFlow.value
            val active = p.isActive && modelReady && fboReady
            try {
                if (active) {
                    if (runSynchronously) {
                        readbackDownsample252(inputTexId, rgbaCopy)
                        val depth = engine.estimateDepthRgba252(rgbaCopy)
                        if (depth != null) {
                            uploadDepthTexture(depth)
                            hasValidDepth = true
                        }
                    } else {
                        val ver = latestDepthVersion.get()
                        if (ver != uploadedDepthVersion) {
                            val readyDepth = latestDepthRef.get()
                            if (readyDepth != null && readyDepth.size == DepthBlurMath.PIXEL_COUNT) {
                                uploadDepthTexture(readyDepth)
                                uploadedDepthVersion = ver
                                hasValidDepth = true
                            }
                        }
                        maybeDispatchAsyncDepth(inputTexId)
                    }
                } else {
                    if (hasValidDepth || latestDepthRef.get() != null) {
                        depthGeneration.incrementAndGet()
                        hasValidDepth = false
                        lastDispatchNs = 0L
                        latestDepthRef.set(null)
                        uploadedDepthVersion = latestDepthVersion.get()
                    }
                }

                // Wrap parallax phase into [0, 2*PI) in Double on CPU so binary16 mediump sin/cos never quantizes.
                val rawCycles = (presentationTimeUs.coerceAtLeast(0L) / 1_000_000.0) * p.parallaxSpeed.toDouble()
                val parallaxPhase = ((((rawCycles % 1.0) + 1.0) % 1.0) * (2.0 * Math.PI)).toFloat()

                compositeProgram.use()
                compositeProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                compositeProgram.setSamplerTexIdUniform("uDepthSampler", depthTexId, 1)
                compositeProgram.setFloatUniform(
                    "uDepthEnabled",
                    if (active && hasValidDepth) 1f else 0f,
                )
                compositeProgram.setFloatUniform("uBlurStrength", p.blurStrength)
                compositeProgram.setFloatUniform("uFocalDepth", p.focalDepth)
                compositeProgram.setFloatUniform("uFocusRange", p.focusRange)
                compositeProgram.setFloatUniform("uParallaxStrength", p.parallaxStrength)
                compositeProgram.setFloatUniform("uParallaxPhase", parallaxPhase)
                compositeProgram.setFloatUniform("uInvertFocus", if (p.invertFocus) 1f else 0f)
                compositeProgram.setFloatsUniform("uTexelSize", floatArrayOf(texelW, texelH))
                compositeProgram.bindAttributesAndUniforms()
                GlUtil.clearFocusedBuffers()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e, presentationTimeUs)
            }
        }

        private fun maybeDispatchAsyncDepth(inputTexId: Int) {
            val executor = previewExecutor ?: return
            if (released.get() || executor.isShutdown) return
            val nowNs = System.nanoTime()
            if (hasValidDepth && (nowNs - lastDispatchNs) < PREVIEW_INFERENCE_INTERVAL_NS) return
            if (!inferenceBusy.compareAndSet(false, true)) return
            var dispatched = false
            val dispatchGen = depthGeneration.get()
            try {
                readbackDownsample252(inputTexId, rgbaCopy)
                lastDispatchNs = nowNs
                executor.execute {
                    try {
                        if (!released.get() && depthGeneration.get() == dispatchGen) {
                            val depth = engine.estimateDepthRgba252(rgbaCopy)
                            if (depth != null && !released.get() && depthGeneration.get() == dispatchGen) {
                                latestDepthRef.set(depth)
                                latestDepthVersion.incrementAndGet()
                            }
                        }
                    } finally {
                        inferenceBusy.set(false)
                    }
                }
                dispatched = true
            } catch (_: RejectedExecutionException) {
                // Cleared in finally because dispatched remains false.
            } finally {
                if (!dispatched) {
                    inferenceBusy.set(false)
                }
            }
        }

        private fun readbackDownsample252(inputTexId: Int, destRgba: ByteArray) {
            val savedPack = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, savedFboBuf, 0)
            GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, savedViewportBuf, 0)
            GLES20.glGetIntegerv(GLES20.GL_PACK_ALIGNMENT, savedPack, 0)
            try {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, downsampleFboId)
                GLES20.glViewport(0, 0, DepthBlurMath.INPUT_SIZE, DepthBlurMath.INPUT_SIZE)
                downsampleProgram.use()
                downsampleProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                downsampleProgram.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

                readbackBuf.clear()
                GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 1)
                GLES20.glReadPixels(
                    0,
                    0,
                    DepthBlurMath.INPUT_SIZE,
                    DepthBlurMath.INPUT_SIZE,
                    GLES20.GL_RGBA,
                    GLES20.GL_UNSIGNED_BYTE,
                    readbackBuf,
                )
                readbackBuf.rewind()
                readbackBuf.get(destRgba, 0, DepthBlurMath.RGBA_BYTE_COUNT)
            } finally {
                GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, savedPack[0])
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, savedFboBuf[0])
                GLES20.glViewport(
                    savedViewportBuf[0],
                    savedViewportBuf[1],
                    savedViewportBuf[2],
                    savedViewportBuf[3],
                )
            }
        }

        private fun uploadDepthTexture(depthBytes: ByteArray) {
            val savedTex = IntArray(1)
            val savedUnpack = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D, savedTex, 0)
            GLES20.glGetIntegerv(GLES20.GL_UNPACK_ALIGNMENT, savedUnpack, 0)
            try {
                depthUploadBuf.clear()
                depthUploadBuf.put(depthBytes, 0, DepthBlurMath.PIXEL_COUNT)
                depthUploadBuf.flip()
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTexId)
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
                GLES20.glTexSubImage2D(
                    GLES20.GL_TEXTURE_2D,
                    0,
                    0,
                    0,
                    DepthBlurMath.INPUT_SIZE,
                    DepthBlurMath.INPUT_SIZE,
                    GLES20.GL_LUMINANCE,
                    GLES20.GL_UNSIGNED_BYTE,
                    depthUploadBuf,
                )
            } finally {
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, savedUnpack[0])
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, savedTex[0])
            }
        }

        override fun release() {
            released.set(true)
            val executor = previewExecutor
            if (executor != null) {
                try {
                    executor.execute { engine.release() }
                } catch (_: RejectedExecutionException) {
                    engine.release()
                } finally {
                    executor.shutdown()
                }
            } else {
                engine.release()
            }
            if (downsampleFboId != 0) {
                GLES20.glDeleteFramebuffers(1, intArrayOf(downsampleFboId), 0)
                downsampleFboId = 0
            }
            if (downsampleTexId != 0 || depthTexId != 0) {
                val ids = intArrayOf(downsampleTexId, depthTexId)
                GLES20.glDeleteTextures(ids.size, ids, 0)
                downsampleTexId = 0
                depthTexId = 0
            }
            downsampleProgram.delete()
            compositeProgram.delete()
            super.release()
        }
    }

    companion object {
        // ~12.5 Hz depth refresh in live preview keeps 60 FPS playback fluid on 4 GB phones.
        private const val PREVIEW_INFERENCE_INTERVAL_NS: Long = 80_000_000L

        internal val TEXTURE_COORDS: FloatArray = floatArrayOf(
            0f, 0f, 0f, 1f,
            1f, 0f, 0f, 1f,
            0f, 1f, 0f, 1f,
            1f, 1f, 0f, 1f,
        )

        const val VERTEX_SHADER: String =
            "attribute vec4 aFramePosition;\n" +
                "attribute vec4 aTexCoords;\n" +
                "varying vec2 vTexCoord;\n" +
                "void main() {\n" +
                "  gl_Position = aFramePosition;\n" +
                "  vTexCoord = aTexCoords.xy;\n" +
                "}\n"

        // Flips Y during downsample so glReadPixels row 0 corresponds to the top of the frame.
        const val DOWNSAMPLE_FRAGMENT_SHADER: String =
            "precision mediump float;\n" +
                "varying vec2 vTexCoord;\n" +
                "uniform sampler2D uTexSampler;\n" +
                "void main() {\n" +
                "  gl_FragColor = texture2D(uTexSampler, vec2(vTexCoord.x, 1.0 - vTexCoord.y));\n" +
                "}\n"

        // Composites 2.5D depth parallax displacement + 12-tap Golden-Angle bokeh DoF blur.
        const val COMPOSITE_FRAGMENT_SHADER: String =
            "precision mediump float;\n" +
                "varying vec2 vTexCoord;\n" +
                "uniform sampler2D uTexSampler;\n" +
                "uniform sampler2D uDepthSampler;\n" +
                "uniform float uDepthEnabled;\n" +
                "uniform float uBlurStrength;\n" +
                "uniform float uFocalDepth;\n" +
                "uniform float uFocusRange;\n" +
                "uniform float uParallaxStrength;\n" +
                "uniform float uParallaxPhase;\n" +
                "uniform float uInvertFocus;\n" +
                "uniform vec2 uTexelSize;\n" +
                "float computeCoc(float d) {\n" +
                "  float dist = abs(d - uFocalDepth);\n" +
                "  float raw = clamp((dist - uFocusRange) / max(1.0 - uFocusRange, 0.05), 0.0, 1.0);\n" +
                "  float shaped = (uInvertFocus > 0.5) ? (1.0 - raw) : raw;\n" +
                "  return clamp(shaped * uBlurStrength, 0.0, 1.0);\n" +
                "}\n" +
                "void main() {\n" +
                "  if (uDepthEnabled < 0.5) {\n" +
                "    gl_FragColor = texture2D(uTexSampler, vTexCoord);\n" +
                "    return;\n" +
                "  }\n" +
                "  vec2 sampleUv = vTexCoord;\n" +
                "  if (uParallaxStrength > 0.001) {\n" +
                "    float zoom = 1.0 + uParallaxStrength * 0.062;\n" +
                "    vec2 zoomedUv = (vTexCoord - 0.5) / zoom + 0.5;\n" +
                "    float d0 = texture2D(uDepthSampler, vec2(zoomedUv.x, 1.0 - zoomedUv.y)).r;\n" +
                "    vec2 sway = vec2(sin(uParallaxPhase), 0.45 * cos(uParallaxPhase));\n" +
                "    vec2 offset = sway * (d0 - uFocalDepth) * (uParallaxStrength * 0.028);\n" +
                "    sampleUv = clamp(zoomedUv - offset, vec2(0.001), vec2(0.999));\n" +
                "  }\n" +
                "  float centerDepth = texture2D(uDepthSampler, vec2(sampleUv.x, 1.0 - sampleUv.y)).r;\n" +
                "  float centerCoc = computeCoc(centerDepth);\n" +
                "  vec4 centerCol = texture2D(uTexSampler, sampleUv);\n" +
                "  if (centerCoc < 0.01) {\n" +
                "    gl_FragColor = centerCol;\n" +
                "    return;\n" +
                "  }\n" +
                "  vec2 radiusUv = uTexelSize * (centerCoc * 14.0);\n" +
                "  vec4 acc = centerCol;\n" +
                "  float weightSum = 1.0;\n" +
                "  for (int i = 0; i < 12; i++) {\n" +
                "    float fi = float(i);\n" +
                "    float r = sqrt((fi + 0.5) / 12.0);\n" +
                "    float theta = fi * 2.39996323;\n" +
                "    vec2 tapUv = clamp(sampleUv + vec2(cos(theta), sin(theta)) * r * radiusUv, vec2(0.001), vec2(0.999));\n" +
                "    float nDepth = texture2D(uDepthSampler, vec2(tapUv.x, 1.0 - tapUv.y)).r;\n" +
                "    float nCoc = computeCoc(nDepth);\n" +
                "    float w = mix(0.15, 1.0, smoothstep(0.0, 0.35, nCoc));\n" +
                "    acc += texture2D(uTexSampler, tapUv) * w;\n" +
                "    weightSum += w;\n" +
                "  }\n" +
                "  gl_FragColor = acc / max(weightSum, 0.0001);\n" +
                "}\n"

        val COMPOSITE_UNIFORMS: Set<String> = setOf(
            "uTexSampler",
            "uDepthSampler",
            "uDepthEnabled",
            "uBlurStrength",
            "uFocalDepth",
            "uFocusRange",
            "uParallaxStrength",
            "uParallaxPhase",
            "uInvertFocus",
            "uTexelSize",
        )
    }
}
