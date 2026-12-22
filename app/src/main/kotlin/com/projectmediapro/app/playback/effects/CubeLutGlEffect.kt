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
import com.projectmediapro.app.data.media.CubeLutStorage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single-pass GLES 2.0 3D `.cube` LUT GPU effect (1:1 live preview & export parity).
 *
 * Samples a compact `N*N x N` 2D strip RGBA atlas (`N <= 33`, `<= 144 KB`) on `GL_TEXTURE1`
 * using 2-tap hardware-bilinear + blue-slice trilinear interpolation (inspired by `mattdesl/glsl-lut`, MIT).
 */
@androidx.annotation.OptIn(UnstableApi::class)
class CubeLutGlEffect(
    context: Context,
    private val paramsProvider: ((Long) -> CubeLutParams)? = null,
    private val loadSynchronously: Boolean = false,
) : GlEffect {

    private val appContext = context.applicationContext

    @Volatile
    private var params: CubeLutParams = CubeLutParams.DISABLED

    fun update(params: CubeLutParams) {
        this.params = params.sanitized()
    }

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(useHdr)

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false

    private inner class Program(useHdr: Boolean) :
        BaseGlShaderProgram(useHdr, /* texturePoolCapacity= */ 1) {

        private val glProgram: GlProgram = GlProgram(
            LiveColorGradeGlEffect.VERTEX_SHADER,
            FRAGMENT_SHADER,
        ).apply {
            setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
            setBufferAttribute(
                "aTexCoords",
                LiveColorGradeGlEffect.TEXTURE_COORDS,
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
        }

        private val lutTexIds = IntArray(1)
        private var uploadedLutId: String = ""
        private var uploadedLutSize: Int = 0
        private var reusableUploadBuf: ByteBuffer? = null
        private val cacheLock = Any()
        private val decodedCache = object : LinkedHashMap<String, CubeLutData>(4, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CubeLutData>?): Boolean =
                size > 4
        }
        private val missingLutRetryAfterNs = ConcurrentHashMap<String, Long>()
        private val inFlightLuts = ConcurrentHashMap.newKeySet<String>()
        private val released = AtomicBoolean(false)
        private val loaderExecutor = if (loadSynchronously) {
            null
        } else {
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "CubeLutLoader").apply { isDaemon = true }
            }
        }

        init {
            GLES20.glGenTextures(1, lutTexIds, 0)
            uploadDummyTexture()
        }

        override fun configure(inputWidth: Int, inputHeight: Int): Size =
            Size(inputWidth.coerceAtLeast(1), inputHeight.coerceAtLeast(1))

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                val p = paramsProvider?.invoke(presentationTimeUs)?.sanitized() ?: params
                if (p.isActive && p.lutId != uploadedLutId) {
                    val cached = synchronized(cacheLock) { decodedCache[p.lutId] }
                    val retryAfterNs = missingLutRetryAfterNs[p.lutId]
                    val inCooldown = retryAfterNs != null && System.nanoTime() < retryAfterNs
                    if (cached != null) {
                        uploadDecodedLut(p.lutId, cached)
                    } else if (inCooldown) {
                        uploadedLutSize = 0
                    } else if (loadSynchronously) {
                        val loaded = CubeLutStorage.loadLut(appContext, p.lutId)
                        if (loaded != null && loaded.size >= CubeLutParser.MIN_LUT_DIM) {
                            synchronized(cacheLock) {
                                if (!released.get()) decodedCache[p.lutId] = loaded
                            }
                            missingLutRetryAfterNs.remove(p.lutId)
                            uploadDecodedLut(p.lutId, loaded)
                        } else {
                            missingLutRetryAfterNs[p.lutId] = System.nanoTime() + MISSING_LUT_RETRY_COOLDOWN_NS
                            uploadedLutId = p.lutId
                            uploadedLutSize = 0
                        }
                    } else {
                        scheduleLutLoad(p.lutId)
                    }
                }
                val activeLut = p.isActive && uploadedLutId == p.lutId && uploadedLutSize >= CubeLutParser.MIN_LUT_DIM
                glProgram.use()
                glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                glProgram.setSamplerTexIdUniform("uLutSampler", lutTexIds[0], 1)
                glProgram.setFloatUniform("uEnabled", if (activeLut) 1f else 0f)
                glProgram.setFloatUniform("uIntensity", if (activeLut) p.intensity else 0f)
                glProgram.setFloatUniform("uLutSize", if (activeLut) uploadedLutSize.toFloat() else 0f)
                glProgram.bindAttributesAndUniforms()
                GlUtil.clearFocusedBuffers()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e, presentationTimeUs)
            }
        }

        private fun uploadDummyTexture() {
            val buf = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
            buf.put(byteArrayOf(0, 0, 0, 255.toByte())).position(0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexIds[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES20.GL_RGBA,
                1,
                1,
                0,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                buf,
            )
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            uploadedLutId = ""
            uploadedLutSize = 0
        }

        private fun scheduleLutLoad(lutId: String) {
            val executor = loaderExecutor ?: return
            if (released.get() || !inFlightLuts.add(lutId)) return
            try {
                executor.execute {
                    try {
                        if (released.get()) return@execute
                        val data = CubeLutStorage.loadLut(appContext, lutId)
                        if (data != null && data.size >= CubeLutParser.MIN_LUT_DIM) {
                            synchronized(cacheLock) {
                                if (!released.get()) decodedCache[lutId] = data
                            }
                            missingLutRetryAfterNs.remove(lutId)
                        } else if (!released.get()) {
                            missingLutRetryAfterNs[lutId] = System.nanoTime() + MISSING_LUT_RETRY_COOLDOWN_NS
                        }
                    } finally {
                        inFlightLuts.remove(lutId)
                    }
                }
            } catch (_: RejectedExecutionException) {
                inFlightLuts.remove(lutId)
            }
        }

        private fun uploadDecodedLut(lutId: String, data: CubeLutData) {
            if (data.size < CubeLutParser.MIN_LUT_DIM) {
                uploadedLutId = lutId
                uploadedLutSize = 0
                return
            }
            val needed = data.rgbaBytes.size
            val buf = reusableUploadBuf?.takeIf { it.capacity() >= needed }
                ?: ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder()).also {
                    reusableUploadBuf = it
                }
            buf.clear()
            buf.put(data.rgbaBytes)
            buf.flip()
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexIds[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES20.GL_RGBA,
                data.atlasWidth,
                data.atlasHeight,
                0,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                buf,
            )
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            uploadedLutId = lutId
            uploadedLutSize = data.size
        }

        override fun release() {
            released.set(true)
            loaderExecutor?.shutdownNow()
            synchronized(cacheLock) { decodedCache.clear() }
            missingLutRetryAfterNs.clear()
            if (lutTexIds[0] != 0) {
                GLES20.glDeleteTextures(1, lutTexIds, 0)
                lutTexIds[0] = 0
            }
            reusableUploadBuf = null
            glProgram.delete()
            super.release()
        }
    }

    companion object {
        private const val MISSING_LUT_RETRY_COOLDOWN_NS = 2_000_000_000L

        const val FRAGMENT_SHADER: String =
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\n" +
                "precision highp float;\n" +
                "#else\n" +
                "precision mediump float;\n" +
                "#endif\n" +
                "varying vec2 vTexCoord;\n" +
                "uniform sampler2D uTexSampler;\n" +
                "uniform sampler2D uLutSampler;\n" +
                "uniform float uEnabled;\n" +
                "uniform float uIntensity;\n" +
                "uniform float uLutSize;\n" +
                "void main() {\n" +
                "  vec2 uv = clamp(vTexCoord, 0.001, 0.999);\n" +
                "  vec4 baseTex = texture2D(uTexSampler, uv);\n" +
                "  if (uEnabled < 0.5 || uIntensity <= 0.001 || uLutSize < 2.0) {\n" +
                "    gl_FragColor = baseTex;\n" +
                "    return;\n" +
                "  }\n" +
                "  vec3 rgb = clamp(baseTex.rgb, 0.0, 1.0);\n" +
                "  float maxIdx = uLutSize - 1.0;\n" +
                "  float bScaled = rgb.b * maxIdx;\n" +
                "  float b0 = floor(bScaled);\n" +
                "  float b1 = min(b0 + 1.0, maxIdx);\n" +
                "  float bFrac = bScaled - b0;\n" +
                "  float rCoord = rgb.r * maxIdx + 0.5;\n" +
                "  float invWidth = 1.0 / max(uLutSize * uLutSize, 4.0);\n" +
                "  float u0 = (b0 * uLutSize + rCoord) * invWidth;\n" +
                "  float u1 = (b1 * uLutSize + rCoord) * invWidth;\n" +
                "  float v = (rgb.g * maxIdx + 0.5) / max(uLutSize, 2.0);\n" +
                "  vec3 c0 = texture2D(uLutSampler, vec2(u0, v)).rgb;\n" +
                "  vec3 c1 = texture2D(uLutSampler, vec2(u1, v)).rgb;\n" +
                "  vec3 graded = mix(c0, c1, bFrac);\n" +
                "  vec3 outRgb = mix(baseTex.rgb, graded, clamp(uIntensity, 0.0, 1.0));\n" +
                "  gl_FragColor = vec4(clamp(outRgb, 0.0, 1.0), baseTex.a);\n" +
                "}\n"

        val FRAGMENT_UNIFORMS: Set<String> = setOf(
            "uTexSampler", "uLutSampler", "uEnabled", "uIntensity", "uLutSize",
        )
    }
}
