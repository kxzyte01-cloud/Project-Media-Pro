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
import com.projectmediapro.core.model.AutoCutoutConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Immutable per-clip GPU auto-cutout snapshot consumed at 60 FPS via @Volatile. */
data class AutoCutoutParams(
    val enabled: Boolean = false,
    val edgeFeather: Float = AutoCutoutConfig.DEFAULT_EDGE_FEATHER,
    val edgeChoke: Float = 0f,
    val inverted: Boolean = false,
) {
    val isActive: Boolean
        get() = enabled

    fun sanitized(): AutoCutoutParams = AutoCutoutParams(
        enabled = enabled,
        edgeFeather = if (edgeFeather.isFinite()) {
            edgeFeather.coerceIn(0f, AutoCutoutConfig.MAX_EDGE_FEATHER)
        } else {
            AutoCutoutConfig.DEFAULT_EDGE_FEATHER
        },
        edgeChoke = if (edgeChoke.isFinite()) {
            edgeChoke.coerceIn(AutoCutoutConfig.MIN_EDGE_CHOKE, AutoCutoutConfig.MAX_EDGE_CHOKE)
        } else {
            0f
        },
        inverted = inverted,
    )

    companion object {
        val DISABLED = AutoCutoutParams(enabled = false)

        fun fromConfig(config: AutoCutoutConfig?): AutoCutoutParams {
            if (config == null || config.isIdentity) return DISABLED
            val safe = config.sanitized()
            if (safe.isIdentity) return DISABLED
            return AutoCutoutParams(
                enabled = true,
                edgeFeather = safe.edgeFeather,
                edgeChoke = safe.edgeChoke,
                inverted = safe.inverted,
            )
        }
    }
}

/**
 * Offline neural salient-subject background removal shader (U-2-Netp ONNX + GLES 2.0 alpha matte).
 *
 * Architecture:
 * - Downsamples each active frame on GPU into a tiny 320x320 RGBA offscreen FBO (~400 KB readback,
 *   Y-flipped so row 0 = top of subject for U-2-Netp) with strict FBO/viewport save+restore.
 * - In Export (`runSynchronously = true`), runs U-2-Netp synchronously per frame for frame-exact
 *   cutout mattes.
 * - In Live Preview (`runSynchronously = false`), dispatches U-2-Netp asynchronously on a single
 *   worker thread (~15 Hz cadence) while compositing the latest ready alpha mask at full 60 FPS
 *   with zero GL-thread stalls.
 * - Outputs premultiplied alpha (`vec4(tex.rgb * m, tex.a * m)`) matching [ShapeMaskGlEffect]
 *   and [ChromaKeyGlEffect] 1:1. Passes through cleanly when the ONNX model is not installed.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class AutoCutoutGlEffect(
    initial: AutoCutoutParams = AutoCutoutParams.DISABLED,
    private val paramsProvider: ((Long) -> AutoCutoutParams)? = null,
    private val runSynchronously: Boolean = false,
) : GlEffect {

    @Volatile
    private var params: AutoCutoutParams = initial.sanitized()

    fun update(newParams: AutoCutoutParams) {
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

        private val engine = AutoCutoutEngine()
        private val previewExecutor: ExecutorService? = if (runSynchronously) {
            null
        } else {
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "MediaProAutoCutout").apply { isDaemon = true }
            }
        }

        private val savedFboBuf = IntArray(1)
        private val savedViewportBuf = IntArray(4)
        private val readbackBuf: ByteBuffer = ByteBuffer
            .allocateDirect(AutoCutoutMath.RGBA_BYTE_COUNT)
            .order(ByteOrder.nativeOrder())
        private val rgbaCopy = ByteArray(AutoCutoutMath.RGBA_BYTE_COUNT)
        private val maskUploadBuf: ByteBuffer = ByteBuffer
            .allocateDirect(AutoCutoutMath.PIXEL_COUNT)
            .order(ByteOrder.nativeOrder())

        private var downsampleFboId: Int = 0
        private var downsampleTexId: Int = 0
        private var maskTexId: Int = 0
        private var fboReady: Boolean = false
        private var hasValidMask: Boolean = false

        private val inferenceBusy = AtomicBoolean(false)
        private val latestMaskRef = AtomicReference<ByteArray?>(null)
        private val latestMaskVersion = AtomicLong(0L)
        private var uploadedMaskVersion: Long = 0L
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
                maskTexId = texIds[1]

                // 320x320 RGBA downsample render target
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, downsampleTexId)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D,
                    0,
                    GLES20.GL_RGBA,
                    AutoCutoutMath.INPUT_SIZE,
                    AutoCutoutMath.INPUT_SIZE,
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

                // 320x320 single-channel GL_LUMINANCE matte texture (default opaque white)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexId)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
                val opaqueInit = ByteArray(AutoCutoutMath.PIXEL_COUNT) { 0xFF.toByte() }
                maskUploadBuf.clear()
                maskUploadBuf.put(opaqueInit)
                maskUploadBuf.flip()
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D,
                    0,
                    GLES20.GL_LUMINANCE,
                    AutoCutoutMath.INPUT_SIZE,
                    AutoCutoutMath.INPUT_SIZE,
                    0,
                    GLES20.GL_LUMINANCE,
                    GLES20.GL_UNSIGNED_BYTE,
                    maskUploadBuf,
                )
                GlUtil.checkGlError()
            } finally {
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, savedUnpack[0])
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, savedFbo[0])
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, savedTex[0])
            }
        }

        override fun configure(inputWidth: Int, inputHeight: Int): Size =
            Size(inputWidth.coerceAtLeast(1), inputHeight.coerceAtLeast(1))

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            val p = (paramsProvider?.invoke(presentationTimeUs) ?: params).sanitized()
            val modelReady = AutoCutoutRegistry.isModelAvailableFlow.value
            try {
                if (p.enabled && modelReady && fboReady) {
                    if (runSynchronously) {
                        readbackDownsample320(inputTexId, rgbaCopy)
                        val mask = engine.segmentRgba320(rgbaCopy)
                        if (mask != null) {
                            uploadMaskTexture(mask)
                            hasValidMask = true
                        }
                    } else {
                        val ver = latestMaskVersion.get()
                        if (ver != uploadedMaskVersion) {
                            val readyMask = latestMaskRef.get()
                            if (readyMask != null && readyMask.size == AutoCutoutMath.PIXEL_COUNT) {
                                uploadMaskTexture(readyMask)
                                uploadedMaskVersion = ver
                                hasValidMask = true
                            }
                        }
                        maybeDispatchAsyncSegmentation(inputTexId)
                    }
                } else {
                    if (hasValidMask || latestMaskRef.get() != null) {
                        hasValidMask = false
                        lastDispatchNs = 0L
                        latestMaskRef.set(null)
                        uploadedMaskVersion = latestMaskVersion.get()
                    }
                }

                compositeProgram.use()
                compositeProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                compositeProgram.setSamplerTexIdUniform("uMaskSampler", maskTexId, 1)
                compositeProgram.setFloatUniform(
                    "uCutoutEnabled",
                    if (p.enabled && modelReady && hasValidMask) 1f else 0f,
                )
                compositeProgram.setFloatUniform("uEdgeChoke", p.edgeChoke)
                compositeProgram.setFloatUniform("uEdgeFeather", p.edgeFeather)
                compositeProgram.setFloatUniform("uInverted", if (p.inverted) 1f else 0f)
                compositeProgram.bindAttributesAndUniforms()
                GlUtil.clearFocusedBuffers()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e, presentationTimeUs)
            }
        }

        private fun maybeDispatchAsyncSegmentation(inputTexId: Int) {
            val executor = previewExecutor ?: return
            if (released.get() || executor.isShutdown) return
            val nowNs = System.nanoTime()
            if (hasValidMask && (nowNs - lastDispatchNs) < PREVIEW_INFERENCE_INTERVAL_NS) return
            if (!inferenceBusy.compareAndSet(false, true)) return
            try {
                readbackDownsample320(inputTexId, rgbaCopy)
                lastDispatchNs = nowNs
                executor.execute {
                    try {
                        if (!released.get()) {
                            val mask = engine.segmentRgba320(rgbaCopy)
                            if (mask != null && !released.get()) {
                                latestMaskRef.set(mask)
                                latestMaskVersion.incrementAndGet()
                            }
                        }
                    } finally {
                        inferenceBusy.set(false)
                    }
                }
            } catch (_: RejectedExecutionException) {
                inferenceBusy.set(false)
            } catch (e: GlUtil.GlException) {
                inferenceBusy.set(false)
                throw e
            }
        }

        private fun readbackDownsample320(inputTexId: Int, destRgba: ByteArray) {
            val savedPack = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, savedFboBuf, 0)
            GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, savedViewportBuf, 0)
            GLES20.glGetIntegerv(GLES20.GL_PACK_ALIGNMENT, savedPack, 0)
            try {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, downsampleFboId)
                GLES20.glViewport(0, 0, AutoCutoutMath.INPUT_SIZE, AutoCutoutMath.INPUT_SIZE)
                downsampleProgram.use()
                downsampleProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                downsampleProgram.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

                readbackBuf.clear()
                GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 1)
                GLES20.glReadPixels(
                    0,
                    0,
                    AutoCutoutMath.INPUT_SIZE,
                    AutoCutoutMath.INPUT_SIZE,
                    GLES20.GL_RGBA,
                    GLES20.GL_UNSIGNED_BYTE,
                    readbackBuf,
                )
                readbackBuf.rewind()
                readbackBuf.get(destRgba, 0, AutoCutoutMath.RGBA_BYTE_COUNT)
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

        private fun uploadMaskTexture(maskBytes: ByteArray) {
            val savedTex = IntArray(1)
            val savedUnpack = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D, savedTex, 0)
            GLES20.glGetIntegerv(GLES20.GL_UNPACK_ALIGNMENT, savedUnpack, 0)
            try {
                maskUploadBuf.clear()
                maskUploadBuf.put(maskBytes, 0, AutoCutoutMath.PIXEL_COUNT)
                maskUploadBuf.flip()
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexId)
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
                GLES20.glTexSubImage2D(
                    GLES20.GL_TEXTURE_2D,
                    0,
                    0,
                    0,
                    AutoCutoutMath.INPUT_SIZE,
                    AutoCutoutMath.INPUT_SIZE,
                    GLES20.GL_LUMINANCE,
                    GLES20.GL_UNSIGNED_BYTE,
                    maskUploadBuf,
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
            if (downsampleTexId != 0 || maskTexId != 0) {
                val ids = intArrayOf(downsampleTexId, maskTexId)
                GLES20.glDeleteTextures(ids.size, ids, 0)
                downsampleTexId = 0
                maskTexId = 0
            }
            downsampleProgram.delete()
            compositeProgram.delete()
            super.release()
        }
    }

    companion object {
        // ~15 Hz neural matte refresh in live preview keeps 60 FPS playback fluid on 4 GB phones.
        private const val PREVIEW_INFERENCE_INTERVAL_NS: Long = 66_000_000L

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

        // Composites bilinearly upsampled neural alpha matte with edge choke, feather, and invert.
        const val COMPOSITE_FRAGMENT_SHADER: String =
            "precision mediump float;\n" +
                "varying vec2 vTexCoord;\n" +
                "uniform sampler2D uTexSampler;\n" +
                "uniform sampler2D uMaskSampler;\n" +
                "uniform float uCutoutEnabled;\n" +
                "uniform float uEdgeChoke;\n" +
                "uniform float uEdgeFeather;\n" +
                "uniform float uInverted;\n" +
                "void main() {\n" +
                "  vec4 tex = texture2D(uTexSampler, vTexCoord);\n" +
                "  if (uCutoutEnabled < 0.5) {\n" +
                "    gl_FragColor = tex;\n" +
                "    return;\n" +
                "  }\n" +
                "  float rawAlpha = texture2D(uMaskSampler, vec2(vTexCoord.x, 1.0 - vTexCoord.y)).r;\n" +
                "  float threshold = clamp(0.5 + uEdgeChoke, 0.05, 0.95);\n" +
                "  float halfF = max(uEdgeFeather * 0.5, 0.01);\n" +
                "  float edge0 = max(0.0, threshold - halfF);\n" +
                "  float edge1 = min(1.0, threshold + halfF);\n" +
                "  float m = smoothstep(edge0, max(edge1, edge0 + 0.0001), rawAlpha);\n" +
                "  if (uInverted > 0.5) m = 1.0 - m;\n" +
                "  m = clamp(m, 0.0, 1.0);\n" +
                "  gl_FragColor = vec4(tex.rgb * m, tex.a * m);\n" +
                "}\n"

        val COMPOSITE_UNIFORMS: Set<String> = setOf(
            "uTexSampler",
            "uMaskSampler",
            "uCutoutEnabled",
            "uEdgeChoke",
            "uEdgeFeather",
            "uInverted",
        )
    }
}
