package com.projectmediapro.app.playback.effects

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/**
 * Cinema-grade procedural Raindrop-on-Glass refraction shader (100% GLES 2.0, zero derivatives,
 * fp16 mediump-safe hashing with mod-128 wrapping). Upgrades beyond basic sliding rain with:
 * - Continuous nested-sine stick-slip gravity progression (zero mid-screen teleportation).
 * - Aspect-corrected staggered multi-cell gravity-sagged teardrops (no column lines or stretching).
 * - Physical refracting micro-beads with outward analytic sphere normals along wiped fog trails.
 * - Convex-lens refraction with chromatic dispersion, upper-left glass specular, dark meniscus rim,
 *   and internal bottom caustic bounce light.
 * - 12-tap Vogel-disk bokeh fog blur that clears behind falling drops and re-fogs behind them.
 *
 * Timebase is strictly presentationTimeUs so scrubbing and exported MP4 match frame-for-frame.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class RainGlassGlEffect : GlEffect {

    @Volatile
    private var params: RainGlassParams = RainGlassParams()

    fun update(params: RainGlassParams) {
        this.params = params.sanitized()
    }

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(useHdr)

    private inner class Program(useHdr: Boolean) :
        BaseGlShaderProgram(useHdr, /* texturePoolCapacity= */ 1) {

        private var frameAspect: Float = 1f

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
            frameAspect = if (inputWidth > 0) inputHeight.toFloat() / inputWidth.toFloat() else 1f
            return Size(inputWidth, inputHeight)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            val p = params
            glProgram.use()
            glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            glProgram.setFloatUniform("uEnabled", if (p.enabled) 1f else 0f)
            glProgram.setFloatUniform("uDensity", p.density)
            glProgram.setFloatUniform("uDropSize", p.dropSize)
            glProgram.setFloatUniform("uFallSpeed", p.fallSpeed)
            glProgram.setFloatUniform("uRefraction", p.refraction * 0.075f)
            glProgram.setFloatUniform("uFogBlur", p.fogBlur)
            glProgram.setFloatUniform("uGloss", p.gloss)
            glProgram.setFloatUniform("uAspect", frameAspect)
            glProgram.setFloatUniform("uTimeSec", RainGlassTimeline.shaderTimeSeconds(presentationTimeUs))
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
        const val FRAGMENT_SHADER: String =
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\n" +
                "precision highp float;\n" +
                "#else\n" +
                "precision mediump float;\n" +
                "#endif\n" +
                "varying vec2 vTexCoord;\n" +
                "uniform sampler2D uTexSampler;\n" +
                "uniform float uEnabled;\n" +
                "uniform float uDensity;\n" +
                "uniform float uDropSize;\n" +
                "uniform float uFallSpeed;\n" +
                "uniform float uRefraction;\n" +
                "uniform float uFogBlur;\n" +
                "uniform float uGloss;\n" +
                "uniform float uAspect;\n" +
                "uniform float uTimeSec;\n" +
                // fp16 mediump-safe hash: mod(p, 128.0) prevents Inf/NaN overflow during long playback
                "float hash21(vec2 p) {\n" +
                "  p = mod(p, 128.0);\n" +
                "  p = fract(p * vec2(123.34, 456.21));\n" +
                "  p += dot(p, p + 45.32);\n" +
                "  return fract(p.x * p.y);\n" +
                "}\n" +
                "vec3 sharp(vec2 uv) {\n" +
                "  return texture2D(uTexSampler, clamp(uv, 0.001, 0.999)).rgb;\n" +
                "}\n" +
                // 12-tap Vogel-disk bokeh blur for condensation fog (uAspect = H/W keeps circles round)
                "vec3 fogged(vec2 uv, float radius) {\n" +
                "  vec3 acc = vec3(0.0);\n" +
                "  for (int i = 0; i < 12; i++) {\n" +
                "    float fi = float(i);\n" +
                "    float ang = fi * 2.39996;\n" +
                "    float r = sqrt((fi + 0.5) / 12.0) * radius;\n" +
                "    vec2 off = vec2(cos(ang) * uAspect, sin(ang)) * r;\n" +
                "    acc += sharp(uv + off);\n" +
                "  }\n" +
                "  return acc / 12.0;\n" +
                "}\n" +
                // Static micro-condensation beads with slight gravity sag & outward sphere normals
                "vec4 microLayer(vec2 uv) {\n" +
                "  float invAspect = 1.0 / max(uAspect, 0.001);\n" +
                "  vec2 grid = uv * vec2(58.0 * invAspect, 58.0);\n" +
                "  vec2 cell = floor(grid);\n" +
                "  vec2 f = fract(grid) - 0.5;\n" +
                "  float h1 = hash21(cell);\n" +
                "  float h2 = hash21(cell + 17.3);\n" +
                "  vec2 jitter = (vec2(h1, h2) - 0.5) * 0.58;\n" +
                "  float rad = (0.09 + 0.18 * h1 * h1) * uDropSize;\n" +
                "  vec2 p = f - jitter;\n" +
                "  p.y *= 0.86;\n" +
                "  float d = length(p) / max(rad, 0.02);\n" +
                "  float mask = smoothstep(1.0, 0.68, d) * step(h2, uDensity * 0.88);\n" +
                "  float nz = sqrt(max(0.0, 1.0 - min(d * d, 1.0)));\n" +
                "  vec2 grad = (p / max(rad, 0.02)) * mask;\n" +
                "  return vec4(mask * nz * 0.42, grad.x, grad.y, 0.0);\n" +
                "}\n" +
                // Aspect-corrected staggered multi-cell teardrop layer with continuous stick-slip & trail beads
                "vec4 slideLayer(vec2 uv, float t, vec2 cellScale, float seed) {\n" +
                "  float invAspect = 1.0 / max(uAspect, 0.001);\n" +
                "  vec2 st = uv * vec2(cellScale.x * invAspect, cellScale.y);\n" +
                "  float colId = floor(st.x);\n" +
                "  float colHash = hash21(vec2(colId, seed));\n" +
                "  float speed = (0.14 + 0.24 * colHash) * uFallSpeed;\n" +
                "  float scroll = mod(t * speed + colHash * 9.73, 64.0);\n" +
                "  vec2 cell = vec2(colId, floor(st.y + scroll));\n" +
                "  float h = hash21(cell + seed * 3.1);\n" +
                "  float h2 = hash21(cell + seed * 11.7 + 5.3);\n" +
                "  float isActive = step(h, uDensity);\n" +
                "  vec2 gv = vec2(fract(st.x) - 0.5, fract(st.y + scroll) - 0.5);\n" +
                "  // Organic horizontal S-wiggle driven by vertical position\n" +
                "  float yWorld = st.y;\n" +
                "  float wiggle = sin(yWorld * 2.4 + colHash * 6.28318) * 0.22 + sin(yWorld * 6.3 + seed) * 0.07;\n" +
                "  float dropX = wiggle * (0.45 + 0.55 * h2);\n" +
                "  // Continuous nested-sine stick-slip wave: clings, darts, slows — zero mid-screen teleportation\n" +
                "  float w = scroll * 2.8 + h2 * 6.28318;\n" +
                "  float dropY = -0.34 * sin(w + 0.55 * sin(w + 0.35 * sin(w)));\n" +
                "  // Gravity-sagged teardrop: fuller rounded belly at bottom, tapered upper tail\n" +
                "  vec2 dp = gv - vec2(dropX, dropY);\n" +
                "  float size = (0.16 + 0.13 * h2) * uDropSize;\n" +
                "  float yStretch = dp.y > 0.0 ? 0.58 : 0.92;\n" +
                "  vec2 shaped = vec2(dp.x / max(size, 0.02), (dp.y * yStretch) / max(size, 0.02));\n" +
                "  float r = length(shaped);\n" +
                "  float dropMask = smoothstep(1.0, 0.62, r) * isActive;\n" +
                "  float dropNz = sqrt(max(0.0, 1.0 - min(r * r, 1.0)));\n" +
                "  vec2 dropGrad = shaped * dropMask;\n" +
                "  // Physical refracting micro-beads left along the S-curve trail above the drop\n" +
                "  float trailY = fract(st.y * 5.0 + colHash * 3.7) - 0.5;\n" +
                "  vec2 beadPos = vec2((gv.x - dropX) / max(size * 0.44, 0.015), trailY / 0.34);\n" +
                "  float beadR = length(beadPos);\n" +
                "  float aboveDrop = smoothstep(dropY, dropY + 0.06, gv.y);\n" +
                "  float fadeTrail = clamp(1.0 - (gv.y - dropY) * 1.15, 0.0, 1.0) * aboveDrop;\n" +
                "  float beadMask = smoothstep(1.0, 0.55, beadR) * fadeTrail * isActive * 0.75;\n" +
                "  float beadNz = sqrt(max(0.0, 1.0 - min(beadR * beadR, 1.0)));\n" +
                "  vec2 beadGrad = beadPos * beadMask * 0.65;\n" +
                "  // Wiped clear fog wake behind the sliding drop\n" +
                "  float wakeWidth = smoothstep(size * 1.05, size * 0.25, abs(gv.x - dropX));\n" +
                "  float wake = wakeWidth * fadeTrail * isActive;\n" +
                "  float height = dropMask * dropNz + beadMask * beadNz * 0.55;\n" +
                "  vec2 grad = dropGrad + beadGrad;\n" +
                "  return vec4(height, grad.x, grad.y, clamp(wake + beadMask, 0.0, 1.0));\n" +
                "}\n" +
                "void main() {\n" +
                "  vec2 uv = vTexCoord;\n" +
                "  if (uEnabled < 0.5 || (uDensity <= 0.001 && uFogBlur <= 0.001)) {\n" +
                "    gl_FragColor = vec4(sharp(uv), 1.0);\n" +
                "    return;\n" +
                "  }\n" +
                "  float t = uTimeSec;\n" +
                "  vec4 micro = microLayer(uv);\n" +
                "  vec4 slideA = slideLayer(uv, t, vec2(11.0, 4.5), 3.7);\n" +
                "  vec4 slideB = slideLayer(uv + vec2(0.37, 0.19), t * 0.82, vec2(19.0, 7.5), 9.1);\n" +
                "  float height = micro.x + slideA.x + slideB.x;\n" +
                "  vec2 grad = micro.yz + slideA.yz + slideB.yz;\n" +
                "  float trail = clamp(slideA.w + slideB.w, 0.0, 1.0);\n" +
                "  vec3 n = normalize(vec3(grad * 0.75, 1.0));\n" +
                "  float dropMask = clamp(height * 2.4, 0.0, 1.0);\n" +
                "  float clearMask = clamp(max(dropMask, trail), 0.0, 1.0);\n" +
                "  float fogRadius = uFogBlur * 0.015 * (1.0 - clearMask);\n" +
                "  vec3 base = fogRadius > 0.0004 ? fogged(uv, fogRadius) : sharp(uv);\n" +
                "  // Convex-lens refraction with magnification & chromatic dispersion\n" +
                "  vec2 refractOffset = n.xy * uRefraction * (1.0 + height * 0.45);\n" +
                "  vec2 refractedUv = clamp(uv - refractOffset, 0.001, 0.999);\n" +
                "  float disp = 0.0022 * (uRefraction / 0.075);\n" +
                "  vec3 refracted;\n" +
                "  refracted.r = sharp(refractedUv + vec2(disp, 0.0)).r;\n" +
                "  refracted.g = sharp(refractedUv).g;\n" +
                "  refracted.b = sharp(refractedUv - vec2(disp, 0.0)).b;\n" +
                "  vec3 c = mix(base, refracted, dropMask);\n" +
                "  c = mix(c, sharp(uv), trail * (1.0 - dropMask) * 0.82);\n" +
                "  // Upper-left glass specular + bottom internal caustic bounce + dark meniscus rim\n" +
                "  vec3 lightDir = normalize(vec3(-0.45, 0.55, 0.72));\n" +
                "  float spec = pow(max(dot(n, lightDir), 0.0), 32.0) * uGloss * dropMask;\n" +
                "  float caustic = smoothstep(0.15, 0.75, -n.y) * smoothstep(0.08, 0.45, height) * uGloss * 0.22 * dropMask;\n" +
                "  float rim = smoothstep(0.04, 0.18, height) * (1.0 - smoothstep(0.18, 0.48, height));\n" +
                "  c *= 1.0 - rim * 0.26 * dropMask;\n" +
                "  c += vec3(spec) + vec3(caustic * 0.95, caustic * 0.98, caustic);\n" +
                "  c = mix(c, c * vec3(0.91, 0.95, 1.03), uFogBlur * (1.0 - clearMask) * 0.55);\n" +
                "  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);\n" +
                "}\n"

        val FRAGMENT_UNIFORMS: Set<String> = setOf(
            "uTexSampler", "uEnabled", "uDensity", "uDropSize", "uFallSpeed",
            "uRefraction", "uFogBlur", "uGloss", "uAspect", "uTimeSec",
        )
    }
}
