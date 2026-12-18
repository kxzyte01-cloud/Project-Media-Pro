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
import com.projectmediapro.core.model.ClipMaskCombineMode
import com.projectmediapro.core.model.ClipMaskLayer
import com.projectmediapro.core.model.ClipMaskShape
import com.projectmediapro.core.model.ClipMaskStack
import kotlin.math.PI

/** Immutable per-clip GPU mask snapshot consumed at 60 FPS via @Volatile. */
data class ShapeMaskParams(
    val enabled: Boolean = false,
    val combineUnion: Boolean = false,
    val layers: List<ClipMaskLayer> = emptyList(),
) {
    companion object {
        val DISABLED = ShapeMaskParams()

        fun fromStack(stack: ClipMaskStack?): ShapeMaskParams {
            if (stack == null || stack.isIdentity) return DISABLED
            val safe = stack.sanitized()
            if (safe.layers.isEmpty()) return DISABLED
            return ShapeMaskParams(
                enabled = true,
                combineUnion = safe.combineMode == ClipMaskCombineMode.UNION,
                layers = safe.layers,
            )
        }
    }
}

/**
 * Single-pass GLES 2.0 stackable shape mask shader (up to 3 stacked layers).
 * Uses the exact same analytic SDFs as [com.projectmediapro.core.model.ClipMaskEvaluator]
 * with unrolled uniform slots (no dynamic array indexing, no derivatives) for budget GPUs.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class ShapeMaskGlEffect(
    initial: ShapeMaskParams = ShapeMaskParams.DISABLED,
    private val paramsProvider: ((Long) -> ShapeMaskParams)? = null,
) : GlEffect {

    @Volatile
    private var params: ShapeMaskParams = initial

    fun update(newParams: ShapeMaskParams) {
        params = newParams
    }

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(useHdr)

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false

    private inner class Program(useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {

        private val glProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER).apply {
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

        private var outputSize = Size(1, 1)
        private val rectBuf = FloatArray(4)
        private val cfgBuf = FloatArray(4)

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            outputSize = Size(inputWidth.coerceAtLeast(1), inputHeight.coerceAtLeast(1))
            return outputSize
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            val p = paramsProvider?.invoke(presentationTimeUs) ?: params
            val aspect = outputSize.width.toFloat() / outputSize.height.toFloat().coerceAtLeast(1f)
            try {
                glProgram.use()
                glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                glProgram.setFloatUniform("uMaskEnabled", if (p.enabled && p.layers.isNotEmpty()) 1f else 0f)
                glProgram.setFloatUniform("uMaskCombine", if (p.combineUnion) 1f else 0f)
                glProgram.setFloatUniform("uAspect", aspect)

                bindLayer(0, p.layers.getOrNull(0))
                bindLayer(1, p.layers.getOrNull(1))
                bindLayer(2, p.layers.getOrNull(2))

                glProgram.bindAttributesAndUniforms()
                GlUtil.clearFocusedBuffers()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e, presentationTimeUs)
            }
        }

        private fun bindLayer(slot: Int, layer: ClipMaskLayer?) {
            val rectName = "uM${slot}Rect"
            val cfgName = "uM${slot}Cfg"
            val shapeName = "uM${slot}Shape"
            if (layer == null || layer.shape == ClipMaskShape.NONE) {
                rectBuf[0] = 0.5f; rectBuf[1] = 0.5f; rectBuf[2] = 0.5f; rectBuf[3] = 0.5f
                cfgBuf[0] = 0f; cfgBuf[1] = 0f; cfgBuf[2] = 0.04f; cfgBuf[3] = 0f
                glProgram.setFloatsUniform(rectName, rectBuf)
                glProgram.setFloatsUniform(cfgName, cfgBuf)
                glProgram.setFloatUniform(shapeName, 0f)
                return
            }
            val safe = layer.sanitized()
            val rotRad = (safe.rotationDegrees.toDouble() * PI / 180.0).toFloat()
            rectBuf[0] = safe.centerX
            rectBuf[1] = safe.centerY
            rectBuf[2] = safe.widthFraction
            rectBuf[3] = safe.heightFraction
            cfgBuf[0] = rotRad
            cfgBuf[1] = safe.cornerRadius
            cfgBuf[2] = safe.feather
            cfgBuf[3] = if (safe.inverted) 1f else 0f
            glProgram.setFloatsUniform(rectName, rectBuf)
            glProgram.setFloatsUniform(cfgName, cfgBuf)
            glProgram.setFloatUniform(shapeName, shapeCode(safe.shape))
        }

        override fun release() {
            glProgram.delete()
            super.release()
        }
    }

    companion object {
        private fun shapeCode(shape: ClipMaskShape): Float = when (shape) {
            ClipMaskShape.NONE -> 0f
            ClipMaskShape.CIRCLE -> 1f
            ClipMaskShape.ROUNDED_RECT -> 2f
            ClipMaskShape.LINEAR_SPLIT -> 3f
            ClipMaskShape.DIAMOND -> 4f
            ClipMaskShape.HEART -> 5f
        }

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

        const val FRAGMENT_SHADER: String =
            "precision mediump float;\n" +
                "varying vec2 vTexCoord;\n" +
                "uniform sampler2D uTexSampler;\n" +
                "uniform float uMaskEnabled;\n" +
                "uniform float uMaskCombine;\n" +
                "uniform float uAspect;\n" +
                "uniform vec4 uM0Rect;\n" +
                "uniform vec4 uM0Cfg;\n" +
                "uniform float uM0Shape;\n" +
                "uniform vec4 uM1Rect;\n" +
                "uniform vec4 uM1Cfg;\n" +
                "uniform float uM1Shape;\n" +
                "uniform vec4 uM2Rect;\n" +
                "uniform vec4 uM2Cfg;\n" +
                "uniform float uM2Shape;\n" +
                "float heartSdf(float px, float py) {\n" +
                "  if (py + px > 1.0) {\n" +
                "    vec2 d = vec2(px - 0.25, py - 0.75);\n" +
                "    return length(d) - 0.35355338;\n" +
                "  }\n" +
                "  vec2 d1 = vec2(px, py - 1.0);\n" +
                "  float m = 0.5 * max(px + py, 0.0);\n" +
                "  vec2 d2 = vec2(px - m, py - m);\n" +
                "  float dist = sqrt(min(dot(d1, d1), dot(d2, d2)));\n" +
                "  return (px - py < 0.0) ? -dist : dist;\n" +
                "}\n" +
                "float evalLayer(vec2 screenUv, vec4 rect, vec4 cfg, float shapeCode) {\n" +
                "  if (shapeCode < 0.5) return (uMaskCombine > 0.5) ? 0.0 : 1.0;\n" +
                "  float dx = (screenUv.x - rect.x) * uAspect;\n" +
                "  float dy = screenUv.y - rect.y;\n" +
                "  float c = cos(cfg.x);\n" +
                "  float s = sin(cfg.x);\n" +
                "  float lx = dx * c + dy * s;\n" +
                "  float ly = -dx * s + dy * c;\n" +
                "  float hx = max(rect.z * 0.5 * uAspect, 0.005);\n" +
                "  float hy = max(rect.w * 0.5, 0.005);\n" +
                "  float minH = min(hx, hy);\n" +
                "  float sd = -1.0;\n" +
                "  if (shapeCode < 1.5) {\n" +
                "    sd = (length(vec2(lx / hx, ly / hy)) - 1.0) * minH;\n" +
                "  } else if (shapeCode < 2.5) {\n" +
                "    float r = cfg.y * minH * 2.0;\n" +
                "    vec2 q = abs(vec2(lx, ly)) - max(vec2(hx - r, hy - r), vec2(0.0));\n" +
                "    sd = length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n" +
                "  } else if (shapeCode < 3.5) {\n" +
                "    sd = ly;\n" +
                "  } else if (shapeCode < 4.5) {\n" +
                "    sd = (abs(lx) / hx + abs(ly) / hy - 1.0) * minH * 0.70710677;\n" +
                "  } else {\n" +
                "    float px = abs(lx / hx) * 1.15;\n" +
                "    float py = (-ly / hy) * 1.15 + 0.55;\n" +
                "    sd = heartSdf(px, py) * minH;\n" +
                "  }\n" +
                "  float halfF = max(cfg.z * 0.5, 0.002);\n" +
                "  float alpha = 1.0 - smoothstep(-halfF, halfF, sd);\n" +
                "  if (cfg.w > 0.5) alpha = 1.0 - alpha;\n" +
                "  return clamp(alpha, 0.0, 1.0);\n" +
                "}\n" +
                "void main() {\n" +
                "  vec4 tex = texture2D(uTexSampler, vTexCoord);\n" +
                "  if (uMaskEnabled < 0.5) {\n" +
                "    gl_FragColor = tex;\n" +
                "    return;\n" +
                "  }\n" +
                "  vec2 screenUv = vec2(vTexCoord.x, 1.0 - vTexCoord.y);\n" +
                "  float a0 = evalLayer(screenUv, uM0Rect, uM0Cfg, uM0Shape);\n" +
                "  float a1 = evalLayer(screenUv, uM1Rect, uM1Cfg, uM1Shape);\n" +
                "  float a2 = evalLayer(screenUv, uM2Rect, uM2Cfg, uM2Shape);\n" +
                "  float maskAlpha = (uMaskCombine > 0.5) ? max(a0, max(a1, a2)) : (a0 * a1 * a2);\n" +
                "  float m = clamp(maskAlpha, 0.0, 1.0);\n" +
                "  gl_FragColor = vec4(tex.rgb * m, tex.a * m);\n" +
                "}\n"

        val FRAGMENT_UNIFORMS: Set<String> = setOf(
            "uTexSampler", "uMaskEnabled", "uMaskCombine", "uAspect",
            "uM0Rect", "uM0Cfg", "uM0Shape",
            "uM1Rect", "uM1Cfg", "uM1Shape",
            "uM2Rect", "uM2Cfg", "uM2Shape",
        )
    }
}
