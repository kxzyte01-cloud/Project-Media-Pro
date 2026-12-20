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
import com.projectmediapro.core.model.RainBlurType

/**
 * Optical Raindrop-on-Glass v7 GLES 2.0 fragment shader (zero derivatives, highp-preferred
 * with mod-128 hashing, real-time on budget and flagship GPUs):
 * - Photorealistic NodeVideo-style transparent glass-lens drops (zero milky white fill):
 *   strong convex refraction of the sharp underlying video, crisp meniscus contact shadow,
 *   subtle scene-driven bottom caustic, and pinpoint specular glint.
 * - Multi-scale organic rain: 2 stick-slip meandering gravity rivulet layers with dense
 *   world-anchored pinch-off micro-bead trails + 2 fine organic condensation droplet layers.
 * - Dual blur modes: [RainBlurType.GLASS] (8-tap frosted glass scatter) vs
 *   [RainBlurType.GAUSSIAN] (12-tap smooth Vogel bokeh) wiped crystal clear behind rivulets.
 * - Optional [paramsProvider] for composition-level export across multi-clip timelines.
 *
 * Timebase is strictly presentationTimeUs so scrubbing and exported MP4 match frame-for-frame.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class RainGlassGlEffect(
    private val paramsProvider: ((Long) -> RainGlassParams)? = null,
) : GlEffect {

    @Volatile
    private var params: RainGlassParams = RainGlassParams()

    fun update(params: RainGlassParams) {
        this.params = params.sanitized()
    }

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(useHdr)

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false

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
            frameAspect = if (inputWidth > 0 && inputHeight > 0) inputHeight.toFloat() / inputWidth.toFloat() else 1f
            return Size(inputWidth, inputHeight)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                val p = paramsProvider?.invoke(presentationTimeUs)?.sanitized() ?: params
                glProgram.use()
                glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                glProgram.setFloatUniform("uEnabled", if (p.enabled) 1f else 0f)
                glProgram.setFloatUniform("uDensity", p.density)
                glProgram.setFloatUniform("uDropSize", p.dropSize)
                glProgram.setFloatUniform("uFallSpeed", p.fallSpeed)
                glProgram.setFloatUniform("uRefraction", p.refraction * 0.085f)
                glProgram.setFloatUniform("uFogBlur", p.fogBlur)
                glProgram.setFloatUniform("uBlurType", if (p.blurType == RainBlurType.GAUSSIAN) 1f else 0f)
                glProgram.setFloatUniform("uGloss", p.gloss)
                glProgram.setFloatUniform("uAspect", frameAspect)
                glProgram.setFloatUniform("uTimeSec", RainGlassTimeline.shaderTimeSeconds(presentationTimeUs))
                glProgram.setFloatUniform("uWindSlant", p.windSlant())
                glProgram.setFloatUniform("uStreakBoost", p.streakBoost())
                glProgram.setFloatUniform("uMicroBoost", p.microBoost())
                glProgram.setFloatsUniform("uFogTint", p.fogTint())
                glProgram.bindAttributesAndUniforms()
                GlUtil.clearFocusedBuffers()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e, presentationTimeUs)
            }
        }

        override fun release() {
            try {
                glProgram.delete()
            } finally {
                super.release()
            }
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
                "uniform float uBlurType;\n" +
                "uniform float uGloss;\n" +
                "uniform float uAspect;\n" +
                "uniform float uTimeSec;\n" +
                "uniform float uWindSlant;\n" +
                "uniform float uStreakBoost;\n" +
                "uniform float uMicroBoost;\n" +
                "uniform vec3 uFogTint;\n" +
                "#define TAU 6.28318531\n" +
                "vec3 hash32(vec2 p) {\n" +
                "  p = mod(p, 128.0);\n" +
                "  vec3 p3 = fract(vec3(p.x, p.y, p.x) * vec3(0.1031, 0.1030, 0.0973));\n" +
                "  p3 += dot(p3, p3.yxz + 33.33);\n" +
                "  return fract((p3.xxy + p3.yzz) * p3.zyx);\n" +
                "}\n" +
                "vec2 toScreen(vec2 g, float A, float W) {\n" +
                "  return vec2(A * (g.x - W * (g.y - 0.5)), g.y);\n" +
                "}\n" +
                "vec3 texel(vec2 st) {\n" +
                "  return texture2D(uTexSampler, clamp(st, 0.001, 0.999)).rgb;\n" +
                "}\n" +
                "void pick(inout vec3 best, vec2 q, float amp) {\n" +
                "  float m = (1.0 - smoothstep(0.88, 1.0, length(q))) * amp;\n" +
                "  if (m > best.z) best = vec3(q, m);\n" +
                "}\n" +
                "float meander(float y, float wAmp, float wPh) {\n" +
                "  return wAmp * (sin(TAU * 0.75 * y + wPh) + 0.45 * sin(TAU * 1.625 * y + wPh * 1.7));\n" +
                "}\n" +
                "void slideLayer(vec2 g, float W, float cw, float ch, float baseR, float sizeK,\n" +
                "                float seed, float prob, inout vec3 best, inout float clearMask, inout float wakeMask) {\n" +
                "  float col = floor(g.x / cw);\n" +
                "  float lx = (fract(g.x / cw) - 0.5) * cw;\n" +
                "  vec3 hc = hash32(vec2(col + seed, 91.0));\n" +
                "  float rate = max(uFallSpeed, 0.0) * (0.62 + 0.58 * hc.x);\n" +
                "  float v = g.y / ch + mod(uTimeSec * rate, 128.0) + hc.y * 31.0;\n" +
                "  float rowId = mod(floor(v), 128.0);\n" +
                "  float ly = fract(v) - 0.5;\n" +
                "  vec2 id = vec2(col + seed, rowId);\n" +
                "  vec3 h = hash32(id);\n" +
                "  if (h.x >= prob) return;\n" +
                "  float k = hash32(id.yx + 47.0).x;\n" +
                "  float maxHorizR = (0.28 * cw) / (1.0 + abs(W) * 1.48);\n" +
                "  float rad = min(baseR * (0.76 + 0.44 * k) * sizeK, 0.99 * min(maxHorizR, ch * 0.16));\n" +
                "  float ph = TAU * (fract(uTimeSec * rate * 0.45) + h.y);\n" +
                "  float yc = (h.z - 0.5) * 0.16 + 0.16 * sin(ph + 0.5 * sin(ph));\n" +
                "  float jx = (h.y - 0.5) * 0.22 * cw;\n" +
                "  float wAmp = 0.075 * cw;\n" +
                "  float wPh = TAU * hc.z;\n" +
                "  float wr = rowId + 0.5 + ly;\n" +
                "  float wrc = rowId + 0.5 + yc;\n" +
                "  float spd = clamp(uFallSpeed * 0.45, 0.0, 1.0);\n" +
                "  float elong = mix(1.18, 1.48, spd);\n" +
                "  float neckTaper = mix(0.16, 0.30, spd);\n" +
                "  float dy = (ly - yc) * ch;\n" +
                "  float dx = lx - jx - meander(wrc, wAmp, wPh);\n" +
                "  vec2 q = vec2(dx - W * dy, dy) / rad;\n" +
                "  q.y /= elong;\n" +
                "  q.x /= 1.0 - neckTaper * clamp(q.y, 0.0, 1.0);\n" +
                "  pick(best, q, 1.0);\n" +
                "  clearMask = max(clearMask, 1.0 - smoothstep(0.84, 1.08, length(q)));\n" +
                "  float t = ly - yc;\n" +
                "  float len = min(0.52 * uStreakBoost, max(0.49 - yc, 0.0));\n" +
                "  float pathX = lx - jx - meander(wr, wAmp, wPh);\n" +
                "  float wake = smoothstep(0.0, rad / ch, t)\n" +
                "             * (1.0 - smoothstep(0.40 * len, len, t))\n" +
                "             * (1.0 - smoothstep(0.32, 0.88, abs(pathX) / rad));\n" +
                "  clearMask = max(clearMask, wake);\n" +
                "  wakeMask = max(wakeMask, wake);\n" +
                "  float bi = floor(wr * 11.0);\n" +
                "  vec3 hb = hash32(vec2(bi + seed * 3.0, col + seed));\n" +
                "  float bwr = (bi + 0.5 + (hb.y - 0.5) * 0.38) / 11.0;\n" +
                "  float tc = bwr - wrc;\n" +
                "  float ry0 = elong * rad / ch;\n" +
                "  float trailFade = 1.0 - smoothstep(0.45 * len, len, tc);\n" +
                "  float amp = smoothstep(ry0 * 0.85, ry0 + 0.04, tc) * trailFade;\n" +
                "  if (hb.z < 0.84 && amp > 0.0) {\n" +
                "    float shrink = mix(0.65, 1.0, trailFade);\n" +
                "    float br = rad * (0.14 + 0.14 * hb.x) * shrink;\n" +
                "    float bdy = (wr - bwr) * ch;\n" +
                "    float bdx = lx - jx - meander(bwr, wAmp, wPh) - (hb.x - 0.5) * 0.34 * rad;\n" +
                "    pick(best, vec2(bdx - W * bdy, bdy) / br, amp);\n" +
                "  }\n" +
                "}\n" +
                "void staticLayer(vec2 g, float W, float cs, float seed, float prob, float baseR,\n" +
                "                 float sizeK, float keep, inout vec3 best) {\n" +
                "  float col = floor(g.x / cs);\n" +
                "  float v = g.y / cs + hash32(vec2(col + seed, 17.0)).x;\n" +
                "  vec2 f = vec2(fract(g.x / cs), fract(v));\n" +
                "  vec2 id = vec2(col + seed, floor(v));\n" +
                "  vec3 h = hash32(id);\n" +
                "  if (h.x >= prob) return;\n" +
                "  vec3 k = hash32(id.yx + 63.0);\n" +
                "  float w = TAU * (60.0 + floor(k.x * 40.0)) / 512.0;\n" +
                "  float breathe = 1.0 + 0.03 * sin(mod(uTimeSec, 512.0) * w + TAU * k.y);\n" +
                "  float r = min(baseR * (0.55 + 0.72 * h.y) * sizeK * breathe, 0.36);\n" +
                "  float sx = sqrt(1.0 + W * W);\n" +
                "  vec2 ext = vec2(r * sx, r / 0.94);\n" +
                "  vec2 c = clamp(vec2(h.z, k.z), ext, 1.0 - ext);\n" +
                "  vec2 d = f - c;\n" +
                "  vec2 qs = vec2(d.x - W * d.y, d.y * 0.94) / r;\n" +
                "  qs.x *= 1.0 + 0.07 * sin(qs.y * 3.1 + h.y * TAU);\n" +
                "  pick(best, qs, keep);\n" +
                "  if (k.x < 0.65) {\n" +
                "    float r2 = r * (0.42 + 0.24 * k.y);\n" +
                "    float a = TAU * k.y;\n" +
                "    vec2 ext2 = vec2(r2 * sx, r2);\n" +
                "    vec2 c2 = clamp(c + (r + r2) * 1.12 * vec2(cos(a), sin(a)), ext2, 1.0 - ext2);\n" +
                "    vec2 d2 = f - c2;\n" +
                "    pick(best, vec2(d2.x - W * d2.y, d2.y) / r2, keep);\n" +
                "  }\n" +
                "}\n" +
                "void main() {\n" +
                "  vec2 uv = vTexCoord;\n" +
                "  if (uEnabled < 0.5 || (uDensity <= 0.001 && uFogBlur <= 0.001)) {\n" +
                "    gl_FragColor = texture2D(uTexSampler, uv);\n" +
                "    return;\n" +
                "  }\n" +
                "  float A = max(uAspect, 0.001);\n" +
                "  float W = uWindSlant;\n" +
                "  vec2 g = vec2(uv.x / A + W * (uv.y - 0.5), uv.y);\n" +
                "  vec3 LUMA = vec3(0.299, 0.587, 0.114);\n" +
                "  vec4 baseTex = texture2D(uTexSampler, clamp(uv, 0.001, 0.999));\n" +
                "  vec3 colSharp = baseTex.rgb;\n" +
                "  vec3 best = vec3(0.0);\n" +
                "  float clearMask = 0.0;\n" +
                "  float wakeMask = 0.0;\n" +
                "  if (uDensity > 0.001) {\n" +
                "    float dens = clamp(uDensity, 0.0, 1.0);\n" +
                "    float DS = clamp(uDropSize, 0.5, 2.0);\n" +
                "    float sizeK = mix(0.60, 1.32, (DS - 0.5) / 1.5);\n" +
                "    slideLayer(g, W, 0.084, 0.280, 0.0155, sizeK, 3.0, dens * 0.85, best, clearMask, wakeMask);\n" +
                "    slideLayer(g, W, 0.052, 0.200, 0.0098, sizeK, 41.0, dens * 0.72, best, clearMask, wakeMask);\n" +
                "    float keep = 1.0 - clamp(clearMask * 1.65, 0.0, 1.0);\n" +
                "    staticLayer(g, W, 0.032, 11.0, dens * 0.58, 0.19, sizeK, keep, best);\n" +
                "    staticLayer(g, W, 0.017, 73.0, clamp(dens * uMicroBoost * 0.48, 0.0, 0.85), 0.21, sizeK, keep, best);\n" +
                "  }\n" +
                "  float dm = best.z;\n" +
                "  vec3 col = colSharp;\n" +
                "  float blurAmt = clamp(uFogBlur, 0.0, 2.0);\n" +
                "  if (blurAmt > 0.004 && dm < 0.99) {\n" +
                "    float wetClear = 1.0 - clearMask * 0.95;\n" +
                "    if (uBlurType < 0.5) {\n" +
                "      // GLASS: clean frosted-glass scatter with crisp wiped trails.\n" +
                "      float radius = (0.0025 + 0.018 * blurAmt) * wetClear;\n" +
                "      if (radius > 0.0005) {\n" +
                "        float ang = TAU * fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));\n" +
                "        vec2 dir = vec2(cos(ang), sin(ang));\n" +
                "        vec3 acc = colSharp * 1.15;\n" +
                "        float wsum = 1.15;\n" +
                "        for (int i = 0; i < 8; i++) {\n" +
                "          dir = vec2(dir.x * -0.73736888 - dir.y * 0.67549029, dir.x * 0.67549029 + dir.y * -0.73736888);\n" +
                "          float rTap = (0.30 + 0.70 * sqrt((float(i) + 0.5) / 8.0)) * radius;\n" +
                "          vec2 o = dir * rTap;\n" +
                "          vec3 s = texel(uv + vec2(o.x * A, o.y));\n" +
                "          float wt = 0.85 + 0.65 * dot(s, LUMA);\n" +
                "          acc += s * wt;\n" +
                "          wsum += wt;\n" +
                "        }\n" +
                "        col = acc / max(wsum, 1e-4);\n" +
                "        col = mix(col, col * uFogTint, clamp(0.08 * blurAmt, 0.0, 0.16) * wetClear);\n" +
                "      }\n" +
                "    } else {\n" +
                "      // GAUSSIAN: silky 12-tap weighted bokeh behind crystal-clear refracted drops.\n" +
                "      float radius = (0.0035 + 0.024 * blurAmt) * wetClear;\n" +
                "      if (radius > 0.0005) {\n" +
                "        float w0 = 1.30 + 0.65 * dot(colSharp, LUMA);\n" +
                "        vec3 acc = colSharp * w0;\n" +
                "        float wsum = w0;\n" +
                "        float ang = TAU * fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));\n" +
                "        vec2 dir = vec2(cos(ang), sin(ang));\n" +
                "        for (int i = 0; i < 12; i++) {\n" +
                "          dir = vec2(dir.x * -0.73736888 - dir.y * 0.67549029, dir.x * 0.67549029 + dir.y * -0.73736888);\n" +
                "          float rf = sqrt((float(i) + 0.5) / 12.0);\n" +
                "          vec2 o = dir * rf * radius;\n" +
                "          vec3 s = texel(uv + vec2(o.x * A, o.y));\n" +
                "          float gauss = exp(-rf * rf * 2.1);\n" +
                "          float wt = gauss * (1.0 + 0.85 * dot(s, LUMA));\n" +
                "          acc += s * wt;\n" +
                "          wsum += wt;\n" +
                "        }\n" +
                "        col = acc / max(wsum, 1e-4);\n" +
                "        col = mix(col, col * uFogTint, clamp(0.06 * blurAmt, 0.0, 0.14) * wetClear);\n" +
                "      }\n" +
                "    }\n" +
                "  }\n" +
                "  if (wakeMask > 0.02 && dm < 0.85) {\n" +
                "    float lumaTrail = dot(col, LUMA);\n" +
                "    col += vec3(0.016, 0.018, 0.022) * wakeMask * (1.0 - dm) * uGloss * smoothstep(0.20, 0.90, lumaTrail);\n" +
                "  }\n" +
                "  if (dm > 0.02) {\n" +
                "    vec2 q = best.xy;\n" +
                "    float d = clamp(length(q), 0.0, 1.0);\n" +
                "    vec3 N = normalize(vec3(q, sqrt(max(1.0 - d * d, 0.05))));\n" +
                "    vec2 o = -clamp(N.xy * (uRefraction * 2.55), -0.34, 0.34);\n" +
                "    vec2 og = vec2(o.x + W * o.y, o.y);\n" +
                "    vec3 water;\n" +
                "    water.r = texel(toScreen(g + og * 0.95, A, W)).r;\n" +
                "    water.g = texel(toScreen(g + og, A, W)).g;\n" +
                "    water.b = texel(toScreen(g + og * 1.05, A, W)).b;\n" +
                "    float lowerArc = smoothstep(0.36, 0.90, d) * clamp(0.38 - 0.95 * q.y, 0.0, 1.0);\n" +
                "    water += water * 0.24 * lowerArc * uGloss;\n" +
                "    float rimShadow = smoothstep(0.76, 0.98, d) * (1.0 - 0.55 * lowerArc);\n" +
                "    water *= 1.0 - 0.28 * rimShadow;\n" +
                "    float nl = max(dot(N, normalize(vec3(-0.38105, 0.55153, 0.74203))), 0.0);\n" +
                "    water += 0.52 * pow(max(nl, 1e-4), 64.0) * uGloss;\n" +
                "    water += pow(max(1.0 - N.z, 1e-4), 4.2) * 0.09 * uGloss * mix(vec3(1.0), uFogTint, 0.30);\n" +
                "    col = mix(col, water, dm);\n" +
                "  }\n" +
                "  gl_FragColor = vec4(clamp(col, 0.0, 1.0), baseTex.a);\n" +
                "}\n"

        val FRAGMENT_UNIFORMS: Set<String> = setOf(
            "uTexSampler", "uEnabled", "uDensity", "uDropSize", "uFallSpeed",
            "uRefraction", "uFogBlur", "uBlurType", "uGloss", "uAspect", "uTimeSec",
            "uWindSlant", "uStreakBoost", "uMicroBoost", "uFogTint",
        )
    }
}
