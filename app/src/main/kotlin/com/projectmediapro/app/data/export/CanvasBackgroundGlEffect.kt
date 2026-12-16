package com.projectmediapro.app.data.export

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.projectmediapro.app.playback.effects.LiveColorGradeGlEffect
import com.projectmediapro.core.model.CanvasBackground

/**
 * Media3 1.4.1 GLES 2.0 canvas aspect-fit + background-fill effect for export.
 *
 * Fits any source frame cleanly into [targetWidth] x [targetHeight] without stretching and fills
 * letterbox/pillarbox bars with:
 * - Solid color (`BLACK`, `WHITE`, `GREY`, or `CUSTOM` ARGB), or
 * - `BLURRED_FILL`: 12-tap Vogel-disk blurred, subtly darkened cover-cropped source video
 *   (sampling offsets applied in output aspect space before cover UV mapping so bokeh is circular).
 */
@androidx.annotation.OptIn(UnstableApi::class)
class CanvasBackgroundGlEffect(
    private val targetWidth: Int,
    private val targetHeight: Int,
    private val background: CanvasBackground,
    private val customColorArgb: Long = 0xFF000000L,
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(useHdr)

    private inner class Program(useHdr: Boolean) :
        BaseGlShaderProgram(useHdr, /* texturePoolCapacity= */ 1) {

        private val fitScaleVec = FloatArray(2) { 1f }
        private val coverScaleVec = FloatArray(2) { 1f }
        private val bgRgb = resolveBackgroundRgb(background, customColorArgb)
        private val isBlurredFloat = if (background == CanvasBackground.BLURRED_FILL) 1f else 0f
        private var outAspect: Float = 1f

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
            val safeOutW = targetWidth.coerceAtLeast(2)
            val safeOutH = targetHeight.coerceAtLeast(2)
            val inAspect = inputWidth.toFloat().coerceAtLeast(1f) / inputHeight.toFloat().coerceAtLeast(1f)
            val dstAspect = safeOutW.toFloat() / safeOutH.toFloat()
            outAspect = safeOutH.toFloat() / safeOutW.toFloat()

            // Aspect-fit (contain) scale for foreground video
            if (inAspect > dstAspect) {
                fitScaleVec[0] = 1f
                fitScaleVec[1] = dstAspect / inAspect
            } else {
                fitScaleVec[0] = inAspect / dstAspect
                fitScaleVec[1] = 1f
            }

            // Aspect-fill (cover) scale for blurred background
            if (inAspect > dstAspect) {
                coverScaleVec[0] = inAspect / dstAspect
                coverScaleVec[1] = 1f
            } else {
                coverScaleVec[0] = 1f
                coverScaleVec[1] = dstAspect / inAspect
            }

            return Size(safeOutW, safeOutH)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            glProgram.use()
            glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            glProgram.setFloatsUniform("uFitScale", fitScaleVec)
            glProgram.setFloatsUniform("uCoverScale", coverScaleVec)
            glProgram.setFloatsUniform("uBgColor", bgRgb)
            glProgram.setFloatUniform("uBlurredFill", isBlurredFloat)
            glProgram.setFloatUniform("uOutAspect", outAspect)
            glProgram.bindAttributesAndUniforms()
            GlUtil.clearFocusedBuffers()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        }

        override fun release() {
            glProgram.delete()
            super.release()
        }
    }

    companion object {
        private fun resolveBackgroundRgb(bg: CanvasBackground, customArgb: Long): FloatArray = when (bg) {
            CanvasBackground.BLACK -> floatArrayOf(0f, 0f, 0f)
            CanvasBackground.WHITE -> floatArrayOf(1f, 1f, 1f)
            CanvasBackground.GREY -> floatArrayOf(0.118f, 0.141f, 0.188f)
            CanvasBackground.BLURRED_FILL -> floatArrayOf(0.04f, 0.055f, 0.09f)
            CanvasBackground.CUSTOM -> floatArrayOf(
                ((customArgb shr 16) and 0xFFL).toFloat() / 255f,
                ((customArgb shr 8) and 0xFFL).toFloat() / 255f,
                (customArgb and 0xFFL).toFloat() / 255f,
            )
        }

        const val FRAGMENT_SHADER: String =
            "precision mediump float;\n" +
                "varying vec2 vTexCoord;\n" +
                "uniform sampler2D uTexSampler;\n" +
                "uniform vec2 uFitScale;\n" +
                "uniform vec2 uCoverScale;\n" +
                "uniform vec3 uBgColor;\n" +
                "uniform float uBlurredFill;\n" +
                "uniform float uOutAspect;\n" +
                "vec3 blurredCover(vec2 uv) {\n" +
                "  vec3 acc = vec3(0.0);\n" +
                "  for (int i = 0; i < 12; i++) {\n" +
                "    float fi = float(i);\n" +
                "    float ang = fi * 2.39996;\n" +
                "    float r = sqrt((fi + 0.5) / 12.0) * 0.028;\n" +
                "    vec2 off = vec2(cos(ang) * uOutAspect, sin(ang)) * r;\n" +
                "    vec2 sampleUv = (uv + off - 0.5) / max(uCoverScale, vec2(0.001)) + 0.5;\n" +
                "    acc += texture2D(uTexSampler, clamp(sampleUv, 0.001, 0.999)).rgb;\n" +
                "  }\n" +
                "  return (acc / 12.0) * 0.68;\n" +
                "}\n" +
                "void main() {\n" +
                "  vec2 fitUv = (vTexCoord - 0.5) / max(uFitScale, vec2(0.001)) + 0.5;\n" +
                "  if (fitUv.x >= 0.0 && fitUv.x <= 1.0 && fitUv.y >= 0.0 && fitUv.y <= 1.0) {\n" +
                "    vec4 fg = texture2D(uTexSampler, clamp(fitUv, 0.001, 0.999));\n" +
                "    if (fg.a < 0.999) {\n" +
                "      vec3 bg = (uBlurredFill > 0.5) ? blurredCover(vTexCoord) : uBgColor;\n" +
                "      gl_FragColor = vec4(fg.rgb + bg * (1.0 - fg.a), 1.0);\n" +
                "    } else {\n" +
                "      gl_FragColor = vec4(fg.rgb, 1.0);\n" +
                "    }\n" +
                "  } else if (uBlurredFill > 0.5) {\n" +
                "    gl_FragColor = vec4(blurredCover(vTexCoord), 1.0);\n" +
                "  } else {\n" +
                "    gl_FragColor = vec4(uBgColor, 1.0);\n" +
                "  }\n" +
                "}\n"
    }
}
