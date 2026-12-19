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
import com.projectmediapro.core.model.OverlayBlendMode

/**
 * Broadcast-grade GPU chroma key (green / blue / custom) using BT.601 YCbCr (Cb/Cr) chroma
 * distance and premultiplied alpha output.
 *
 * Why YCbCr + premultiplied alpha:
 * - Raw normalized RGB breaks on shadowed or unevenly lit green screens; Cb/Cr separates
 *   chrominance from luminance cleanly across dark folds and bright highlights.
 * - Android TextureView(isOpaque = false) and Media3 overlay compositing expect premultiplied
 *   alpha (`vec4(rgb * a, a)`); straight alpha leaks solid black/green boxes on device.
 * - Preserves source alpha when disabled (`gl_FragColor = tex`) and applies zero spill
 *   suppression to distant foreground pixels or achromatic (gray/black/white) key colors.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class ChromaKeyGlEffect : GlEffect {

    @Volatile
    private var params: ChromaKeyParams = ChromaKeyParams()

    fun update(params: ChromaKeyParams) {
        this.params = params.sanitized()
    }

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(useHdr)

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

        private var texelW: Float = 1f / 1920f
        private var texelH: Float = 1f / 1080f

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            texelW = 1f / inputWidth.coerceAtLeast(1).toFloat()
            texelH = 1f / inputHeight.coerceAtLeast(1).toFloat()
            return Size(inputWidth, inputHeight)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                val p = params
                glProgram.use()
                glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                glProgram.setFloatUniform("uEnabled", if (p.enabled) 1f else 0f)
                glProgram.setFloatsUniform("uKeyColor", p.keyRgb())
                glProgram.setFloatUniform("uSimilarity", p.similarity)
                glProgram.setFloatUniform("uSmoothness", p.smoothness)
                glProgram.setFloatUniform("uSpill", p.spillSuppression)
                glProgram.setFloatUniform("uEdgeChoke", p.edgeChoke)
                glProgram.setFloatUniform("uEdgeFeather", p.edgeFeather)
                glProgram.setFloatsUniform("uTexelSize", floatArrayOf(texelW, texelH))
                val blendCode = when (p.blendMode) {
                    OverlayBlendMode.NORMAL -> 0f
                    OverlayBlendMode.SCREEN_LUMA -> 1f
                    OverlayBlendMode.LIGHTEN -> 2f
                    OverlayBlendMode.MULTIPLY -> 3f
                }
                glProgram.setFloatUniform("uBlendMode", blendCode)
                glProgram.bindAttributesAndUniforms()
                GlUtil.clearFocusedBuffers()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e, presentationTimeUs)
            }
        }

        override fun release() {
            glProgram.delete()
            super.release()
        }
    }

    companion object {
        const val FRAGMENT_SHADER: String =
            "precision mediump float;\n" +
                "varying vec2 vTexCoord;\n" +
                "uniform sampler2D uTexSampler;\n" +
                "uniform float uEnabled;\n" +
                "uniform vec3 uKeyColor;\n" +
                "uniform float uSimilarity;\n" +
                "uniform float uSmoothness;\n" +
                "uniform float uSpill;\n" +
                "uniform float uEdgeChoke;\n" +
                "uniform float uEdgeFeather;\n" +
                "uniform vec2 uTexelSize;\n" +
                "uniform float uBlendMode;\n" +
                // BT.601 Cb/Cr chroma coordinates (luminance-invariant for uneven screen lighting)
                "vec2 rgbToCbCr(vec3 c) {\n" +
                "  float cb = -0.168736 * c.r - 0.331264 * c.g + 0.500000 * c.b;\n" +
                "  float cr =  0.500000 * c.r - 0.418688 * c.g - 0.081312 * c.b;\n" +
                "  return vec2(cb, cr);\n" +
                "}\n" +
                "float evalKeyMask(vec3 rgb, vec2 keyCbCr, float sim, float smoothW) {\n" +
                "  float d = distance(rgbToCbCr(rgb), keyCbCr);\n" +
                "  return smoothstep(sim, sim + smoothW, d);\n" +
                "}\n" +
                "void main() {\n" +
                "  vec4 tex = texture2D(uTexSampler, vTexCoord);\n" +
                "  if (uEnabled < 0.5 && uBlendMode < 0.5) {\n" +
                "    gl_FragColor = tex;\n" +
                "    return;\n" +
                "  }\n" +
                "  vec3 c = tex.rgb;\n" +
                "  float outAlpha = tex.a;\n" +
                "  if (uEnabled >= 0.5) {\n" +
                "    vec2 keyCbCr = rgbToCbCr(uKeyColor);\n" +
                "    float dist = distance(rgbToCbCr(tex.rgb), keyCbCr);\n" +
                "    float sim = max(uSimilarity, 0.01);\n" +
                "    float smoothW = max(uSmoothness, 0.005);\n" +
                "    float mask = smoothstep(sim, sim + smoothW, dist);\n" +
                // Natron/OpenFX-Misc-inspired matte refinement: 4-tap choke (erode/dilate) + edge feather
                "    if (abs(uEdgeChoke) > 0.001 || uEdgeFeather > 0.001) {\n" +
                "      float rad = 1.0 + uEdgeFeather * 3.5 + abs(uEdgeChoke) * 2.0;\n" +
                "      vec2 stepUv = uTexelSize * rad;\n" +
                "      float m0 = evalKeyMask(texture2D(uTexSampler, clamp(vTexCoord + vec2( stepUv.x,  stepUv.y), 0.001, 0.999)).rgb, keyCbCr, sim, smoothW);\n" +
                "      float m1 = evalKeyMask(texture2D(uTexSampler, clamp(vTexCoord + vec2(-stepUv.x,  stepUv.y), 0.001, 0.999)).rgb, keyCbCr, sim, smoothW);\n" +
                "      float m2 = evalKeyMask(texture2D(uTexSampler, clamp(vTexCoord + vec2( stepUv.x, -stepUv.y), 0.001, 0.999)).rgb, keyCbCr, sim, smoothW);\n" +
                "      float m3 = evalKeyMask(texture2D(uTexSampler, clamp(vTexCoord + vec2(-stepUv.x, -stepUv.y), 0.001, 0.999)).rgb, keyCbCr, sim, smoothW);\n" +
                "      if (uEdgeChoke < -0.001) {\n" +
                "        float eroded = min(mask, min(min(m0, m1), min(m2, m3)));\n" +
                "        mask = mix(mask, eroded, clamp(-uEdgeChoke, 0.0, 1.0));\n" +
                "      } else if (uEdgeChoke > 0.001) {\n" +
                "        float dilated = max(mask, max(max(m0, m1), max(m2, m3)));\n" +
                "        mask = mix(mask, dilated, clamp(uEdgeChoke, 0.0, 1.0));\n" +
                "      }\n" +
                "      if (uEdgeFeather > 0.001) {\n" +
                "        float avgM = (mask * 2.0 + m0 + m1 + m2 + m3) * 0.1666667;\n" +
                "        mask = mix(mask, avgM, clamp(uEdgeFeather, 0.0, 1.0));\n" +
                "      }\n" +
                "    }\n" +
                "    float spillMask = clamp(1.0 - smoothstep(sim, sim + smoothW * 2.5 + 0.12, dist), 0.0, 1.0);\n" +
                "    float spillAmt = uSpill * spillMask;\n" +
                "    float keyChroma = max(uKeyColor.r, max(uKeyColor.g, uKeyColor.b)) - min(uKeyColor.r, min(uKeyColor.g, uKeyColor.b));\n" +
                "    if (keyChroma > 0.05 && spillAmt > 0.001) {\n" +
                "      float origLuma = dot(c, vec3(0.299, 0.587, 0.114));\n" +
                "      if (uKeyColor.g >= uKeyColor.r && uKeyColor.g >= uKeyColor.b) {\n" +
                "        float limit = max(c.r, c.b);\n" +
                "        c.g = mix(c.g, min(c.g, limit), spillAmt);\n" +
                "      } else if (uKeyColor.b >= uKeyColor.r && uKeyColor.b >= uKeyColor.g) {\n" +
                "        float limit = max(c.r, c.g);\n" +
                "        c.b = mix(c.b, min(c.b, limit), spillAmt);\n" +
                "      } else {\n" +
                "        float limit = max(c.g, c.b);\n" +
                "        c.r = mix(c.r, min(c.r, limit), spillAmt);\n" +
                "      }\n" +
                "      float newLuma = dot(c, vec3(0.299, 0.587, 0.114));\n" +
                "      c = clamp(c + vec3((origLuma - newLuma) * 0.55), 0.0, 1.0);\n" +
                "    }\n" +
                "    outAlpha = clamp(mask * tex.a, 0.0, 1.0);\n" +
                "  }\n" +
                "  if (uBlendMode > 0.5 && outAlpha > 0.001) {\n" +
                "    if (uBlendMode < 1.5) {\n" +
                "      float maxCh = max(c.r, max(c.g, c.b));\n" +
                "      if (maxCh <= 0.0235) {\n" +
                "        outAlpha = 0.0;\n" +
                "      } else {\n" +
                "        float lf = clamp((maxCh - 0.0235) / 0.9765, 0.0, 1.0);\n" +
                "        outAlpha *= lf;\n" +
                "        float lift = 1.0 / max(maxCh, 0.004);\n" +
                "        c = clamp(c * (1.0 + (lift - 1.0) * 0.45), 0.0, 1.0);\n" +
                "      }\n" +
                "    } else if (uBlendMode < 2.5) {\n" +
                "      float maxCh = max(c.r, max(c.g, c.b));\n" +
                "      if (maxCh <= 0.1098) {\n" +
                "        outAlpha = 0.0;\n" +
                "      } else {\n" +
                "        float norm = clamp((maxCh - 0.1098) / 0.8902, 0.0, 1.0);\n" +
                "        outAlpha *= norm * norm;\n" +
                "      }\n" +
                "    } else {\n" +
                "      float luma = dot(c, vec3(0.299, 0.587, 0.114));\n" +
                "      float darkness = clamp(1.0 - luma, 0.0, 1.0);\n" +
                "      outAlpha *= (0.20 + 0.80 * darkness);\n" +
                "      c *= 0.88;\n" +
                "    }\n" +
                "  }\n" +
                "  // Premultiplied alpha required for Android TextureView(isOpaque=false) & Media3 compositing\n" +
                "  gl_FragColor = vec4(c * outAlpha, outAlpha);\n" +
                "}\n"

        val FRAGMENT_UNIFORMS: Set<String> = setOf(
            "uTexSampler", "uEnabled", "uKeyColor", "uSimilarity", "uSmoothness", "uSpill",
            "uEdgeChoke", "uEdgeFeather", "uTexelSize", "uBlendMode",
        )
    }
}
