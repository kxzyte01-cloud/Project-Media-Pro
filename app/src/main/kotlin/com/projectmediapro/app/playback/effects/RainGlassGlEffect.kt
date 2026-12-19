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
 * Optical Raindrop-on-Glass v6 GLES 2.0 fragment shader (zero derivatives, highp-preferred
 * with mod-128 hashing, real-time on budget and flagship GPUs):
 * - NodeVideo-parity Blur range `0.00`..`2.00`: razor-sharp clear glass at `0.00`, scaling
 *   up to deep opaque condensation at `2.00` while raindrops and wet trails stay crystal clear.
 * - Dual blur modes: [RainBlurType.GLASS] (crystalline per-pixel frosted scatter) vs
 *   [RainBlurType.GAUSSIAN] (smooth 12-tap weighted bokeh behind sharp drops).
 * - True convex-lens UV refraction & magnification with RGB chromatic prism dispersion.
 * - Cut-proof serpentine meandering stick-slip gravity drops with speed-reactive teardrop
 *   elongation, world-anchored pinch-off micro-beads, and subtle wet-wake film sheen.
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
            frameAspect = if (inputWidth > 0) inputHeight.toFloat() / inputWidth.toFloat() else 1f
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
                glProgram.setFloatUniform("uRefraction", p.refraction * 0.075f)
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
                "void slideLayer(vec2 g, float W, float cw, float ch, float baseR, float sizeK,\n" +
                "                float seed, float prob, inout vec3 best, inout float clearMask, inout float wakeMask) {\n" +
                "  float col = floor(g.x / cw);\n" +
                "  float lx = (fract(g.x / cw) - 0.5) * cw;\n" +
                "  vec3 hc = hash32(vec2(col + seed, 91.0));\n" +
                "  float rate = max(uFallSpeed, 0.0) * (0.66 + 0.54 * hc.x);\n" +
                "  float v = g.y / ch + mod(uTimeSec * rate, 128.0) + hc.y * 31.0;\n" +
                "  float rowId = mod(floor(v), 128.0);\n" +
                "  float ly = fract(v) - 0.5;\n" +
                "  vec2 id = vec2(col + seed, rowId);\n" +
                "  vec3 h = hash32(id);\n" +
                "  if (h.x >= prob) return;\n" +
                "  float k = hash32(id.yx + 47.0).x;\n" +
                "  float rad = min(baseR * (0.78 + 0.40 * k) * sizeK, 0.99 * min(cw * 0.28, ch * 0.18));\n" +
                "  float ph = TAU * (fract(uTimeSec * rate * 0.5) + h.y);\n" +
                "  float yc = (h.z - 0.5) * 0.14 + 0.15 * sin(ph + 0.85 * sin(ph));\n" +
                "  float jx = (h.y - 0.5) * 0.18 * cw;\n" +
                "  float wAmp = 0.075 * cw;\n" +
                "  float wPh = TAU * hc.z;\n" +
                "  float wr = rowId + 0.5 + ly;\n" +
                "  float wrc = rowId + 0.5 + yc;\n" +
                "  float spd = clamp(uFallSpeed * 0.42, 0.0, 1.0);\n" +
                "  float elong = mix(1.18, 1.48, spd);\n" +
                "  float neckTaper = mix(0.16, 0.30, spd);\n" +
                "  float dy = (ly - yc) * ch;\n" +
                "  float wobC = wAmp * (0.70 * sin(TAU * 0.65 * wrc + wPh) + 0.30 * sin(TAU * 1.35 * wrc + wPh * 1.7));\n" +
                "  float dx = lx - jx - wobC;\n" +
                "  vec2 q = vec2(dx - W * dy, dy) / rad;\n" +
                "  q.y /= elong;\n" +
                "  q.x /= 1.0 - neckTaper * clamp(q.y, 0.0, 1.0);\n" +
                "  pick(best, q, 1.0);\n" +
                "  clearMask = max(clearMask, 1.0 - smoothstep(0.86, 1.08, length(q)));\n" +
                "  float t = ly - yc;\n" +
                "  float len = min(0.40 * uStreakBoost, 0.48 - yc);\n" +
                "  float wobR = wAmp * (0.70 * sin(TAU * 0.65 * wr + wPh) + 0.30 * sin(TAU * 1.35 * wr + wPh * 1.7));\n" +
                "  float pathX = lx - jx - wobR;\n" +
                "  float wake = smoothstep(0.0, rad / ch, t)\n" +
                "             * (1.0 - smoothstep(0.32 * len, len, t))\n" +
                "             * (1.0 - smoothstep(0.36, 0.88, abs(pathX) / rad));\n" +
                "  clearMask = max(clearMask, wake);\n" +
                "  wakeMask = max(wakeMask, wake);\n" +
                "  float bi = floor(wr * 11.0);\n" +
                "  vec3 hb = hash32(vec2(bi + seed * 3.0, col + seed));\n" +
                "  float bwr = (bi + 0.5 + (hb.y - 0.5) * 0.32) / 11.0;\n" +
                "  float tc = bwr - wrc;\n" +
                "  float ry0 = elong * rad / ch;\n" +
                "  float amp = smoothstep(ry0, ry0 + 0.05, tc) * (1.0 - smoothstep(0.55 * len, len, tc));\n" +
                "  if (hb.z < 0.80 && amp > 0.0) {\n" +
                "    float shrink = mix(1.0, 0.42, clamp(tc / max(len, 0.01), 0.0, 1.0));\n" +
                "    float br = rad * (0.14 + 0.08 * hb.x) * shrink;\n" +
                "    float bdy = (wr - bwr) * ch;\n" +
                "    float wobB = wAmp * (0.70 * sin(TAU * 0.65 * bwr + wPh) + 0.30 * sin(TAU * 1.35 * bwr + wPh * 1.7));\n" +
                "    float bdx = lx - jx - wobB - (hb.x - 0.5) * 0.36 * rad;\n" +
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
                "  float r = min(baseR * (0.58 + 0.64 * h.y) * sizeK * breathe, 0.32);\n" +
                "  float sx = sqrt(1.0 + W * W);\n" +
                "  vec2 ext = vec2(r * sx, r);\n" +
                "  vec2 c = clamp(vec2(h.z, k.z), ext, 1.0 - ext);\n" +
                "  vec2 d = f - c;\n" +
                "  vec2 q = vec2(d.x - W * d.y, d.y) / r;\n" +
                "  q.x *= 0.88 + 0.26 * k.y;\n" +
                "  q.y *= 0.90 + 0.22 * h.y;\n" +
                "  pick(best, q, keep);\n" +
                "  if (k.x < 0.58) {\n" +
                "    float r2 = r * 0.48;\n" +
                "    float a = TAU * k.y;\n" +
                "    vec2 ext2 = vec2(r2 * sx, r2);\n" +
                "    vec2 c2 = clamp(c + (r + r2) * 1.05 * vec2(cos(a), sin(a)), ext2, 1.0 - ext2);\n" +
                "    vec2 d2 = f - c2;\n" +
                "    vec2 q2 = vec2(d2.x - W * d2.y, d2.y) / r2;\n" +
                "    q2.x *= 0.90 + 0.22 * h.z;\n" +
                "    q2.y *= 0.88 + 0.24 * k.z;\n" +
                "    pick(best, q2, keep);\n" +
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
                "    float sizeK = mix(0.62, 1.30, (DS - 0.5) / 1.5);\n" +
                "    slideLayer(g, W, 0.084, 0.235, 0.0145, sizeK, 3.0, dens * 0.82, best, clearMask, wakeMask);\n" +
                "    slideLayer(g, W, 0.052, 0.160, 0.0088, sizeK, 41.0, dens * 0.68, best, clearMask, wakeMask);\n" +
                "    float keep = 1.0 - clamp(clearMask * 1.60, 0.0, 1.0);\n" +
                "    staticLayer(g, W, 0.036, 11.0, dens * 0.58, 0.16, sizeK, keep, best);\n" +
                "    staticLayer(g, W, 0.0175, 73.0, clamp(dens * uMicroBoost * 0.34, 0.0, 0.78), 0.13, sizeK, keep, best);\n" +
                "  }\n" +
                "  float dm = best.z;\n" +
                "  vec3 col = colSharp;\n" +
                "  float blurAmt = clamp(uFogBlur, 0.0, 2.0);\n" +
                "  if (blurAmt > 0.004 && dm < 0.99) {\n" +
                "    float wetClear = 1.0 - clearMask * 0.95;\n" +
                "    if (uBlurType < 0.5) {\n" +
                "      // GLASS: crystalline frosted-glass micro-scatter (zero milky dark-scene lift).\n" +
                "      float radius = (0.003 + 0.021 * blurAmt) * wetClear;\n" +
                "      if (radius > 0.0005) {\n" +
                "        vec3 frostHash = hash32(floor(gl_FragCoord.xy * 0.75));\n" +
                "        vec2 baseJitter = (frostHash.xy - 0.5) * radius * 0.85;\n" +
                "        vec3 acc = texel(uv + vec2(baseJitter.x * A, baseJitter.y));\n" +
                "        float wsum = 1.0;\n" +
                "        float ang = TAU * frostHash.z;\n" +
                "        vec2 dir = vec2(cos(ang), sin(ang));\n" +
                "        for (int i = 0; i < 8; i++) {\n" +
                "          dir = vec2(dir.x * -0.73736888 - dir.y * 0.67549029, dir.x * 0.67549029 + dir.y * -0.73736888);\n" +
                "          float rTap = (0.35 + 0.65 * sqrt((float(i) + 0.5) / 8.0)) * radius;\n" +
                "          vec2 o = dir * rTap + baseJitter * 0.35;\n" +
                "          vec3 s = texel(uv + vec2(o.x * A, o.y));\n" +
                "          float wt = 0.85 + 0.75 * dot(s, LUMA);\n" +
                "          acc += s * wt;\n" +
                "          wsum += wt;\n" +
                "        }\n" +
                "        col = acc / max(wsum, 1e-4);\n" +
                "        float grain = (frostHash.z - 0.5) * 0.024 * min(blurAmt, 1.5) * wetClear;\n" +
                "        col += vec3(grain);\n" +
                "        vec3 haze = uFogTint * (dot(col, LUMA) * 0.92);\n" +
                "        col = mix(col, haze, clamp(0.12 * blurAmt, 0.0, 0.24) * wetClear);\n" +
                "      }\n" +
                "    } else {\n" +
                "      // GAUSSIAN: silky 12-tap weighted bokeh behind crystal-clear refracted drops.\n" +
                "      float radius = (0.004 + 0.025 * blurAmt) * wetClear;\n" +
                "      if (radius > 0.0005) {\n" +
                "        float w0 = 1.35 + 0.65 * dot(colSharp, LUMA);\n" +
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
                "        vec3 haze = uFogTint * (dot(col, LUMA) * 0.94);\n" +
                "        col = mix(col, haze, clamp(0.10 * blurAmt, 0.0, 0.20) * wetClear);\n" +
                "      }\n" +
                "    }\n" +
                "  }\n" +
                "  if (wakeMask > 0.02 && dm < 0.85) {\n" +
                "    float lumaTrail = dot(col, LUMA);\n" +
                "    col += col * 0.035 * wakeMask * (1.0 - dm) * uGloss * smoothstep(0.15, 0.85, lumaTrail);\n" +
                "  }\n" +
                "  if (dm > 0.02) {\n" +
                "    vec2 q = best.xy;\n" +
                "    float d = clamp(length(q), 0.0, 1.0);\n" +
                "    vec3 N = normalize(vec3(q, sqrt(max(1.0 - d * d, 0.04))));\n" +
                "    vec2 o = -clamp(N.xy * (uRefraction * 2.55), -0.32, 0.32);\n" +
                "    vec2 og = vec2(o.x + W * o.y, o.y);\n" +
                "    vec3 water;\n" +
                "    water.r = texel(toScreen(g + og * 0.955, A, W)).r;\n" +
                "    water.g = texel(toScreen(g + og, A, W)).g;\n" +
                "    water.b = texel(toScreen(g + og * 1.045, A, W)).b;\n" +
                "    float lowerArc = smoothstep(0.36, 0.90, d) * clamp(0.42 - 0.92 * q.y, 0.0, 1.0);\n" +
                "    float lumaW = dot(water, LUMA);\n" +
                "    water += water * 0.24 * lowerArc * uGloss * (0.45 + 0.55 * smoothstep(0.12, 0.85, lumaW));\n" +
                "    float rimShadow = smoothstep(0.76, 0.98, d) * (1.0 - 0.50 * lowerArc);\n" +
                "    water *= 1.0 - 0.28 * rimShadow;\n" +
                "    float nl = max(dot(N, normalize(vec3(-0.38105, 0.55153, 0.74203))), 0.0);\n" +
                "    water += 0.78 * pow(max(nl, 1e-4), 64.0) * uGloss;\n" +
                "    water += pow(max(1.0 - N.z, 1e-4), 4.2) * 0.12 * uGloss * mix(vec3(1.0), uFogTint, 0.30);\n" +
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
