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

/**
 * Single-pass real-time GPU Highlight Bloom / Glow GLES 2.0 effect (1:1 preview & export parity).
 *
 * Matches NodeVideo's Glow controls:
 * - [GlowParams.threshold] (`0.00`..`1.00`): soft-knee highlight cutoff (`1.00` = no glow).
 * - [GlowParams.scattering] (`0.0`..`15.0`): dual-ring bloom radius (`0` = tight neon halo,
 *   `7` = dreamy halation, `15` = wide atmospheric haze) with per-pixel IGN rotation to prevent
 *   ring banding without extra render targets.
 * - [GlowParams.intensity] (`0.0`..`100.0`): lush halation at `0.5`..`5.0` and full white-out
 *   flash transitions at `30.0`..`100.0`.
 * - [GlowParams.glowColorArgb]: custom RGB tint multiplied into extracted highlights.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class GlowGlEffect(
    private val paramsProvider: ((Long) -> GlowParams)? = null,
) : GlEffect {

    @Volatile
    private var params: GlowParams = GlowParams()

    fun update(params: GlowParams) {
        this.params = params.sanitized()
    }

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(useHdr)

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false

    private inner class Program(useHdr: Boolean) :
        BaseGlShaderProgram(useHdr, /* texturePoolCapacity= */ 1) {

        private val texelSize = FloatArray(2) { 1f / 1080f }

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

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            val w = inputWidth.coerceAtLeast(1)
            val h = inputHeight.coerceAtLeast(1)
            texelSize[0] = 1f / w.toFloat()
            texelSize[1] = 1f / h.toFloat()
            return Size(w, h)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                val p = paramsProvider?.invoke(presentationTimeUs)?.sanitized() ?: params
                glProgram.use()
                glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                glProgram.setFloatUniform("uEnabled", if (p.enabled) 1f else 0f)
                glProgram.setFloatUniform("uScattering", p.scattering)
                glProgram.setFloatUniform("uThreshold", p.threshold)
                glProgram.setFloatUniform("uIntensity", p.intensity)
                glProgram.setFloatsUniform("uGlowColor", p.colorRgb())
                glProgram.setFloatsUniform("uTexelSize", texelSize)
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
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\n" +
                "precision highp float;\n" +
                "#else\n" +
                "precision mediump float;\n" +
                "#endif\n" +
                "varying vec2 vTexCoord;\n" +
                "uniform sampler2D uTexSampler;\n" +
                "uniform float uEnabled;\n" +
                "uniform float uScattering;\n" +
                "uniform float uThreshold;\n" +
                "uniform float uIntensity;\n" +
                "uniform vec3 uGlowColor;\n" +
                "uniform vec2 uTexelSize;\n" +
                "#define TAU 6.28318531\n" +
                "vec3 extractHighlight(vec3 c, float thresh) {\n" +
                "  float peak = max(c.r, max(c.g, c.b));\n" +
                "  float knee = 0.14;\n" +
                "  float soft = clamp((peak - thresh + knee) / (2.0 * knee), 0.0, 1.0);\n" +
                "  float weight = max(peak - thresh, 0.0) + soft * soft * knee * 0.5;\n" +
                "  float scale = weight / max(peak, 0.0001);\n" +
                "  return c * clamp(scale, 0.0, 2.0);\n" +
                "}\n" +
                "void main() {\n" +
                "  vec2 uv = clamp(vTexCoord, 0.001, 0.999);\n" +
                "  vec4 baseTex = texture2D(uTexSampler, uv);\n" +
                "  if (uEnabled < 0.5 || uIntensity <= 0.001 || uThreshold >= 0.999) {\n" +
                "    gl_FragColor = baseTex;\n" +
                "    return;\n" +
                "  }\n" +
                "  float scat = clamp(uScattering, 0.0, 15.0);\n" +
                "  float ang = TAU * fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));\n" +
                "  vec2 dir = vec2(cos(ang), sin(ang));\n" +
                "  vec2 coreStep = (1.5 + scat * 1.45) * uTexelSize;\n" +
                "  vec2 outerStep = (3.5 + scat * 5.20) * uTexelSize;\n" +
                "  vec3 bloom = extractHighlight(baseTex.rgb, uThreshold) * 1.35;\n" +
                "  float wSum = 1.35;\n" +
                "  for (int i = 0; i < 8; i++) {\n" +
                "    dir = vec2(dir.x * -0.73736888 - dir.y * 0.67549029, dir.x * 0.67549029 + dir.y * -0.73736888);\n" +
                "    float f = sqrt((float(i) + 0.5) / 8.0);\n" +
                "    vec2 cUv = clamp(uv + dir * f * coreStep, 0.001, 0.999);\n" +
                "    float wc = 1.15 - 0.35 * f;\n" +
                "    bloom += extractHighlight(texture2D(uTexSampler, cUv).rgb, uThreshold) * wc;\n" +
                "    wSum += wc;\n" +
                "    vec2 oUv = clamp(uv + dir * f * outerStep, 0.001, 0.999);\n" +
                "    float wo = (0.72 - 0.32 * f) * (0.25 + 0.75 * clamp(scat / 7.0, 0.0, 1.0));\n" +
                "    bloom += extractHighlight(texture2D(uTexSampler, oUv).rgb, uThreshold) * wo;\n" +
                "    wSum += wo;\n" +
                "  }\n" +
                "  vec3 avgBloom = (bloom / max(wSum, 0.0001)) * uGlowColor;\n" +
                "  // Smooth halation curve at 0..5, scaling cleanly into white-out flash transitions at 30..100.\n" +
                "  float gain = uIntensity * 0.85;\n" +
                "  vec3 outRgb = baseTex.rgb + avgBloom * gain;\n" +
                "  gl_FragColor = vec4(clamp(outRgb, 0.0, 1.0), baseTex.a);\n" +
                "}\n"

        val FRAGMENT_UNIFORMS: Set<String> = setOf(
            "uTexSampler", "uEnabled", "uScattering", "uThreshold",
            "uIntensity", "uGlowColor", "uTexelSize",
        )
    }
}
