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
import kotlin.math.cos
import kotlin.math.sin


/**
 * ONE persistent lock-free live grade attached to preview ExoPlayer exactly once. Looks, LUT-style
 * lift/gain, brightness/contrast/saturation/warmth, directional shutter motion blur, transition
 * scrims and beat flash/glitch/glow all update through immutable @Volatile snapshots — zero
 * pipeline rebuilds, zero freezes, 60 FPS WYSIWYG identical to the export grade pass.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class LiveColorGradeGlEffect(
    private val beatFxProvider: ((presentationTimeUs: Long) -> BeatFxSnapshot)? = null,
    private val paramsProvider: ((presentationTimeUs: Long) -> ColorGradeParams)? = null,
) : GlEffect {


    @Volatile
    private var params: ColorGradeParams = ColorGradeParams()


    @Volatile
    private var beat: BeatFxSnapshot = BeatFxSnapshot()


    fun update(params: ColorGradeParams) {
        this.params = params.sanitized()
    }


    fun updateBeat(beat: BeatFxSnapshot) {
        this.beat = beat.sanitized()
    }


    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(useHdr)


    private inner class Program(useHdr: Boolean) :
        BaseGlShaderProgram(useHdr, /* texturePoolCapacity= */ 1) {


        private val glProgram: GlProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER).apply {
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


        private var texelW: Float = 1f / 1920f
        private var texelH: Float = 1f / 1080f

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            texelW = 1f / inputWidth.coerceAtLeast(1).toFloat()
            texelH = 1f / inputHeight.coerceAtLeast(1).toFloat()
            return Size(inputWidth, inputHeight)
        }


        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                val p = paramsProvider?.invoke(presentationTimeUs)?.sanitized() ?: params
                val fx = beatFxProvider?.invoke(presentationTimeUs)?.sanitized() ?: beat
                val angleRad = Math.toRadians(p.motionBlurAngleDegrees.toDouble())
                val blurScale = p.motionBlurIntensity * 0.012f
                val combinedScale = (p.transitionScale * fx.scale).coerceIn(0.25f, 4f)
                val combinedOffsetX = (p.transitionOffsetX + fx.translationXFraction).coerceIn(-2f, 2f)
                val combinedOffsetY = (p.transitionOffsetY + fx.translationYFraction).coerceIn(-2f, 2f)
                glProgram.use()
                glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                glProgram.setFloatsUniform("uLift", p.lookLift())
                glProgram.setFloatsUniform("uGain", p.lookGain())
                glProgram.setFloatUniform("uLookSat", p.lookSaturation())
                glProgram.setFloatUniform("uLookContrast", p.lookContrast())
                glProgram.setFloatUniform("uLookIntensity", if (p.look == StudioLook.NONE) 0f else p.lookIntensity)
                glProgram.setFloatUniform("uBrightness", p.brightness)
                glProgram.setFloatUniform("uContrast", p.contrast)
                glProgram.setFloatUniform("uSaturation", p.saturation)
                glProgram.setFloatUniform("uWarmth", p.warmth)
                glProgram.setFloatUniform("uTint", p.tint)
                glProgram.setFloatUniform("uHighlights", p.highlights)
                glProgram.setFloatUniform("uShadows", p.shadows)
                glProgram.setFloatUniform("uVignette", p.vignette)
                glProgram.setFloatUniform("uSharpen", p.sharpen)
                glProgram.setFloatUniform("uFilmGrain", p.filmGrain)
                glProgram.setFloatUniform("uHalation", p.halation)
                glProgram.setFloatUniform("uHalftone", p.halftone)
                glProgram.setFloatsUniform("uTexelSize", floatArrayOf(texelW, texelH))
                glProgram.setFloatsUniform(
                    "uBlurVec",
                    floatArrayOf(
                        (cos(angleRad) * blurScale).toFloat(),
                        (sin(angleRad) * blurScale).toFloat(),
                    ),
                )
                glProgram.setFloatUniform("uBlurIntensity", p.motionBlurIntensity)
                glProgram.setFloatUniform("uScrimAlpha", p.fadeScrimAlpha)
                glProgram.setFloatUniform("uScrimWhite", if (p.fadeScrimWhite) 1f else 0f)
                glProgram.setFloatUniform("uTransScale", combinedScale)
                glProgram.setFloatsUniform("uTransOffset", floatArrayOf(combinedOffsetX, combinedOffsetY))
                glProgram.setFloatUniform("uTransRotRad", Math.toRadians(p.transitionRotationDegrees.toDouble()).toFloat())
                glProgram.setFloatUniform("uRadialBlur", p.transitionRadialBlur)
                glProgram.setFloatUniform("uLumaBurn", p.transitionLumaBurn)
                glProgram.setFloatUniform("uEdgeMirror", if (p.transitionMirrorEdges) 1f else 0f)
                glProgram.setFloatUniform("uSwirl", p.transitionSwirl)
                glProgram.setFloatUniform("uRipple", p.transitionRipple)
                glProgram.setFloatUniform("uPixelate", p.transitionPixelate)
                glProgram.setFloatUniform("uPrismSplit", p.transitionPrismSplit)
                glProgram.setFloatUniform("uFlash", fx.flashAlpha)
                glProgram.setFloatUniform("uGlitch", fx.glitchAmount)
                glProgram.setFloatUniform("uGlow", fx.reactiveGlow)
                val glitchPeriodSec = (2.0 * Math.PI) / 40.0
                val wrappedTimeSec = (((presentationTimeUs.toDouble() / 1_000_000.0) % glitchPeriodSec) + glitchPeriodSec) % glitchPeriodSec
                glProgram.setFloatUniform("uTimeSec", wrappedTimeSec.toFloat())
                val frameBucket = ((presentationTimeUs / 16_667L) % 997L + 997L) % 997L
                glProgram.setFloatUniform("uGrainSeed", frameBucket.toFloat() / 997f)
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
                "uniform vec3 uLift;\n" +
                "uniform vec3 uGain;\n" +
                "uniform float uLookSat;\n" +
                "uniform float uLookContrast;\n" +
                "uniform float uLookIntensity;\n" +
                "uniform float uBrightness;\n" +
                "uniform float uContrast;\n" +
                "uniform float uSaturation;\n" +
                "uniform float uWarmth;\n" +
                "uniform float uTint;\n" +
                "uniform float uHighlights;\n" +
                "uniform float uShadows;\n" +
                "uniform float uVignette;\n" +
                "uniform float uSharpen;\n" +
                "uniform float uFilmGrain;\n" +
                "uniform float uHalation;\n" +
                "uniform float uHalftone;\n" +
                "uniform vec2 uTexelSize;\n" +
                "uniform vec2 uBlurVec;\n" +
                "uniform float uBlurIntensity;\n" +
                "uniform float uScrimAlpha;\n" +
                "uniform float uScrimWhite;\n" +
                "uniform float uTransScale;\n" +
                "uniform vec2 uTransOffset;\n" +
                "uniform float uTransRotRad;\n" +
                "uniform float uRadialBlur;\n" +
                "uniform float uLumaBurn;\n" +
                "uniform float uEdgeMirror;\n" +
                "uniform float uSwirl;\n" +
                "uniform float uRipple;\n" +
                "uniform float uPixelate;\n" +
                "uniform float uPrismSplit;\n" +
                "uniform float uFlash;\n" +
                "uniform float uGlitch;\n" +
                "uniform float uGlow;\n" +
                "uniform float uTimeSec;\n" +
                "uniform float uGrainSeed;\n" +
                "float hashGrain(vec2 p, float seed) {\n" +
                "  vec2 k = fract(p * vec2(0.1031, 0.1030) + vec2(seed * 0.713, seed * 0.389));\n" +
                "  k = fract(k + dot(k, k.yx + vec2(7.13)));\n" +
                "  return fract((k.x + k.y) * 13.37 + k.x * 7.91);\n" +
                "}\n" +
                "vec3 blendSoftLight(vec3 base, vec3 blend) {\n" +
                "  return mix(\n" +
                "    2.0 * base * blend + base * base * (1.0 - 2.0 * blend),\n" +
                "    sqrt(max(base, vec3(0.0))) * (2.0 * blend - 1.0) + 2.0 * base * (1.0 - blend),\n" +
                "    step(0.5, blend)\n" +
                "  );\n" +
                "}\n" +
                "vec2 resolveUv(vec2 uv) {\n" +
                "  if (uEdgeMirror > 0.5) {\n" +
                "    vec2 m = abs(mod(uv + 1.0, 2.0) - 1.0);\n" +
                "    return clamp(m, 0.001, 0.999);\n" +
                "  }\n" +
                "  return clamp(uv, 0.001, 0.999);\n" +
                "}\n" +
                "vec3 applyLookGrade(vec3 c) {\n" +
                "  if (uLookIntensity <= 0.001) return c;\n" +
                "  vec3 g = c * uGain + uLift;\n" +
                "  float luma = dot(g, vec3(0.299, 0.587, 0.114));\n" +
                "  g = mix(vec3(luma), g, uLookSat);\n" +
                "  g = (g - 0.5) * uLookContrast + 0.5;\n" +
                "  return mix(c, g, clamp(uLookIntensity, 0.0, 1.0));\n" +
                "}\n" +
                "vec3 sampleBlurred(vec2 uv) {\n" +
                "  if (uBlurIntensity <= 0.001) return applyLookGrade(texture2D(uTexSampler, resolveUv(uv)).rgb);\n" +
                "  vec3 b = vec3(0.0);\n" +
                "  b += texture2D(uTexSampler, resolveUv(uv - 2.0 * uBlurVec)).rgb * 0.15;\n" +
                "  b += texture2D(uTexSampler, resolveUv(uv - uBlurVec)).rgb * 0.20;\n" +
                "  b += texture2D(uTexSampler, resolveUv(uv)).rgb * 0.30;\n" +
                "  b += texture2D(uTexSampler, resolveUv(uv + uBlurVec)).rgb * 0.20;\n" +
                "  b += texture2D(uTexSampler, resolveUv(uv + 2.0 * uBlurVec)).rgb * 0.15;\n" +
                "  return applyLookGrade(b);\n" +
                "}\n" +
                "vec3 sampleRadial(vec2 uv) {\n" +
                "  vec2 dir = (uv - vec2(0.5)) * (uRadialBlur * 0.045);\n" +
                "  vec2 chroma = dir * 0.35;\n" +
                "  vec3 acc = vec3(0.0);\n" +
                "  acc += texture2D(uTexSampler, resolveUv(uv)).rgb * 0.30;\n" +
                "  acc += texture2D(uTexSampler, resolveUv(uv - dir * 0.5)).rgb * 0.22;\n" +
                "  acc += texture2D(uTexSampler, resolveUv(uv - dir)).rgb * 0.20;\n" +
                "  acc += texture2D(uTexSampler, resolveUv(uv - dir * 1.5)).rgb * 0.16;\n" +
                "  vec2 outerUv = uv - dir * 2.0;\n" +
                "  vec3 outerCol;\n" +
                "  outerCol.r = texture2D(uTexSampler, resolveUv(outerUv + chroma)).r;\n" +
                "  outerCol.g = texture2D(uTexSampler, resolveUv(outerUv)).g;\n" +
                "  outerCol.b = texture2D(uTexSampler, resolveUv(outerUv - chroma)).b;\n" +
                "  acc += outerCol * 0.12;\n" +
                "  return applyLookGrade(acc);\n" +
                "}\n" +
                "vec3 sampleScene(vec2 uv) {\n" +
                "  if (uRadialBlur > 0.001) return sampleRadial(uv);\n" +
                "  return sampleBlurred(uv);\n" +
                "}\n" +
                "void main() {\n" +
                "  vec2 centered = (vTexCoord - vec2(0.5) - uTransOffset) / max(uTransScale, 0.001);\n" +
                "  if (abs(uTransRotRad) > 0.0005) {\n" +
                "    float rotAspect = uTexelSize.y / max(uTexelSize.x, 0.0001);\n" +
                "    float cRot = cos(uTransRotRad);\n" +
                "    float sRot = sin(uTransRotRad);\n" +
                "    vec2 ap = vec2(centered.x * rotAspect, centered.y);\n" +
                "    centered = vec2((ap.x * cRot - ap.y * sRot) / max(rotAspect, 0.001), ap.x * sRot + ap.y * cRot);\n" +
                "  }\n" +
                "  vec2 uv = centered + vec2(0.5);\n" +
                "  if (abs(uSwirl) > 0.001) {\n" +
                "    float swAspect = uTexelSize.y / max(uTexelSize.x, 0.0001);\n" +
                "    vec2 swD = uv - vec2(0.5);\n" +
                "    vec2 swDa = vec2(swD.x * swAspect, swD.y);\n" +
                "    float swR = length(swDa);\n" +
                "    float swMaxR = 0.72;\n" +
                "    if (swR < swMaxR) {\n" +
                "      float swPct = (swMaxR - swR) / swMaxR;\n" +
                "      float swTheta = swPct * swPct * uSwirl * 3.8;\n" +
                "      float swCs = cos(swTheta);\n" +
                "      float swSn = sin(swTheta);\n" +
                "      vec2 swRot = vec2(swDa.x * swCs - swDa.y * swSn, swDa.x * swSn + swDa.y * swCs);\n" +
                "      uv = vec2(swRot.x / max(swAspect, 0.001), swRot.y) + vec2(0.5);\n" +
                "    }\n" +
                "  }\n" +
                "  if (uRipple > 0.001) {\n" +
                "    float rpAspect = uTexelSize.y / max(uTexelSize.x, 0.0001);\n" +
                "    vec2 rpD = uv - vec2(0.5);\n" +
                "    vec2 rpDa = vec2(rpD.x * rpAspect, rpD.y);\n" +
                "    float rpDist = length(rpDa);\n" +
                "    if (rpDist > 0.0005) {\n" +
                "      float rpWave = sin(rpDist * 26.0 - uRipple * 10.5) * uRipple * 0.032 * (1.0 - smoothstep(0.0, 0.95, rpDist));\n" +
                "      vec2 rpDir = rpDa / rpDist;\n" +
                "      uv += vec2(rpDir.x / max(rpAspect, 0.001), rpDir.y) * rpWave;\n" +
                "    }\n" +
                "  }\n" +
                "  float inBounds = (uEdgeMirror > 0.5) ? 1.0 : step(0.0, uv.x) * step(uv.x, 1.0) * step(0.0, uv.y) * step(uv.y, 1.0);\n" +
                "  if (uPixelate > 0.001) {\n" +
                "    float pxAspect = uTexelSize.y / max(uTexelSize.x, 0.0001);\n" +
                "    float pxAmt = clamp(uPixelate, 0.0, 1.0);\n" +
                "    float pxCellsY = mix(140.0, 14.0, sqrt(pxAmt));\n" +
                "    vec2 pxGrid = floor(vec2(max(pxCellsY * pxAspect, 4.0), max(pxCellsY, 4.0)));\n" +
                "    vec2 pxUv = (floor(uv * pxGrid) + vec2(0.5)) / pxGrid;\n" +
                "    uv = mix(uv, pxUv, smoothstep(0.0, 0.12, pxAmt));\n" +
                "  }\n" +
                "  vec2 glitchOff = vec2(sin(uv.y * 90.0 + uTimeSec * 40.0) * uGlitch * 0.012, 0.0);\n" +
                "  vec3 c = sampleScene(uv);\n" +
                "  float effSharpen = uSharpen * (1.0 - clamp(max(max(uBlurIntensity, uRadialBlur), uPixelate), 0.0, 1.0));\n" +
                "  if (effSharpen > 0.001) {\n" +
                "    vec2 dx = vec2(uTexelSize.x, 0.0);\n" +
                "    vec2 dy = vec2(0.0, uTexelSize.y);\n" +
                "    vec3 blurN = (\n" +
                "      texture2D(uTexSampler, resolveUv(uv + dx)).rgb +\n" +
                "      texture2D(uTexSampler, resolveUv(uv - dx)).rgb +\n" +
                "      texture2D(uTexSampler, resolveUv(uv + dy)).rgb +\n" +
                "      texture2D(uTexSampler, resolveUv(uv - dy)).rgb\n" +
                "    ) * 0.25;\n" +
                "    vec3 detail = c - applyLookGrade(blurN);\n" +
                "    c += clamp(detail, vec3(-0.35), vec3(0.35)) * (effSharpen * 1.15);\n" +
                "  }\n" +
                "  if (uGlitch > 0.001) {\n" +
                "    float glitchMix = clamp(uGlitch * 1.4, 0.0, 1.0);\n" +
                "    vec3 gR = applyLookGrade(texture2D(uTexSampler, resolveUv(uv + glitchOff)).rgb);\n" +
                "    vec3 gB = applyLookGrade(texture2D(uTexSampler, resolveUv(uv - glitchOff)).rgb);\n" +
                "    c.r = mix(c.r, gR.r, glitchMix);\n" +
                "    c.b = mix(c.b, gB.b, glitchMix);\n" +
                "  }\n" +
                "  if (uPrismSplit > 0.001) {\n" +
                "    vec2 prDir = (uv - vec2(0.5)) * (uPrismSplit * 0.075);\n" +
                "    vec2 prShift = prDir + vec2(uPrismSplit * 0.012, -uPrismSplit * 0.006);\n" +
                "    vec3 prR = applyLookGrade(texture2D(uTexSampler, resolveUv(uv + prShift)).rgb);\n" +
                "    vec3 prB = applyLookGrade(texture2D(uTexSampler, resolveUv(uv - prShift)).rgb);\n" +
                "    float prMix = clamp(uPrismSplit * 1.15, 0.0, 1.0);\n" +
                "    c.r = mix(c.r, prR.r, prMix);\n" +
                "    c.b = mix(c.b, prB.b, prMix);\n" +
                "  }\n" +
                "  c += uBrightness * 0.35;\n" +
                "  c = (c - 0.5) * (1.0 + uContrast) + 0.5;\n" +
                "  float toneLuma = dot(clamp(c, 0.0, 1.0), vec3(0.299, 0.587, 0.114));\n" +
                "  float highMask = smoothstep(0.42, 0.95, toneLuma);\n" +
                "  float shadMask = 1.0 - smoothstep(0.05, 0.58, toneLuma);\n" +
                "  c += vec3(uHighlights * 0.30 * highMask + uShadows * 0.30 * shadMask);\n" +
                "  float luma = dot(c, vec3(0.299, 0.587, 0.114));\n" +
                "  c = mix(vec3(luma), c, clamp(1.0 + uSaturation, 0.0, 2.0));\n" +
                "  c.r += uWarmth * 0.08 + uTint * 0.04;\n" +
                "  c.g -= uTint * 0.08;\n" +
                "  c.b -= uWarmth * 0.08 - uTint * 0.04;\n" +
                "  if (uHalation > 0.001) {\n" +
                "    vec2 hRad = uTexelSize * 4.5;\n" +
                "    vec3 h0 = applyLookGrade(texture2D(uTexSampler, resolveUv(uv + vec2( hRad.x,  hRad.y))).rgb);\n" +
                "    vec3 h1 = applyLookGrade(texture2D(uTexSampler, resolveUv(uv + vec2(-hRad.x,  hRad.y))).rgb);\n" +
                "    vec3 h2 = applyLookGrade(texture2D(uTexSampler, resolveUv(uv + vec2( hRad.x, -hRad.y))).rgb);\n" +
                "    vec3 h3 = applyLookGrade(texture2D(uTexSampler, resolveUv(uv + vec2(-hRad.x, -hRad.y))).rgb);\n" +
                "    vec3 hAvg = (h0 + h1 + h2 + h3) * 0.25;\n" +
                "    float hLuma = dot(clamp(hAvg, 0.0, 1.0), vec3(0.299, 0.587, 0.114));\n" +
                "    float hMask = smoothstep(0.62, 0.98, hLuma);\n" +
                "    vec3 halCol = vec3(1.0, 0.26, 0.08) * (hMask * clamp(uHalation, 0.0, 1.0) * 0.65);\n" +
                "    c = 1.0 - (1.0 - clamp(c, 0.0, 1.0)) * (1.0 - halCol);\n" +
                "  }\n" +
                "  if (uVignette > 0.001) {\n" +
                "    vec2 vDist = vTexCoord - vec2(0.5);\n" +
                "    float vig = smoothstep(0.32, 0.96, length(vDist) * 1.4142);\n" +
                "    c *= 1.0 - vig * clamp(uVignette, 0.0, 1.0) * 0.78;\n" +
                "  }\n" +
                "  if (uFilmGrain > 0.001) {\n" +
                "    float grAspect = uTexelSize.y / max(uTexelSize.x, 0.0001);\n" +
                "    vec2 grP = vec2(vTexCoord.x * grAspect, vTexCoord.y) * 360.0;\n" +
                "    float gn = hashGrain(mod(floor(grP), 128.0), uGrainSeed);\n" +
                "    vec3 baseC = clamp(c, 0.0, 1.0);\n" +
                "    float gLuma = dot(baseC, vec3(0.299, 0.587, 0.114));\n" +
                "    float midWeight = 0.35 + 0.65 * (4.0 * gLuma * (1.0 - gLuma));\n" +
                "    float gStrength = clamp(uFilmGrain, 0.0, 1.0) * midWeight * 0.55;\n" +
                "    vec3 grainLayer = vec3(mix(0.5, gn, gStrength));\n" +
                "    c = blendSoftLight(baseC, grainLayer);\n" +
                "  }\n" +
                "  if (uHalftone > 0.001) {\n" +
                "    float htAspect = uTexelSize.y / max(uTexelSize.x, 0.0001);\n" +
                "    vec2 htP = vec2((vTexCoord.x - 0.5) * htAspect, vTexCoord.y - 0.5);\n" +
                "    float c45 = 45.25;\n" +
                "    vec2 htRot = vec2(htP.x * c45 - htP.y * c45, htP.x * c45 + htP.y * c45);\n" +
                "    vec2 htCell = fract(htRot) - vec2(0.5);\n" +
                "    float htDist = length(htCell);\n" +
                "    vec3 htBase = clamp(c, 0.0, 1.0);\n" +
                "    float htLuma = dot(htBase, vec3(0.299, 0.587, 0.114));\n" +
                "    float htRadius = sqrt(clamp(1.0 - htLuma, 0.0, 1.0)) * 0.58;\n" +
                "    float htDot = smoothstep(htRadius - 0.08, htRadius + 0.08, htDist);\n" +
                "    vec3 htInk = mix(htBase * 0.16, min(htBase * 1.12 + vec3(0.06), vec3(1.0)), htDot);\n" +
                "    c = mix(c, htInk, clamp(uHalftone, 0.0, 1.0));\n" +
                "  }\n" +
                "  c += vec3(1.0, 0.85, 0.6) * (luma * uGlow * 0.25);\n" +
                "  c += vec3(uFlash * 0.9);\n" +
                "  if (uLumaBurn > 0.001) {\n" +
                "    float burnLuma = dot(clamp(c, 0.0, 1.0), vec3(0.299, 0.587, 0.114));\n" +
                "    float threshold = 1.0 - uLumaBurn * 1.15;\n" +
                "    float burnMask = smoothstep(threshold - 0.25, threshold + 0.20, burnLuma);\n" +
                "    float edgeGlow = burnMask * (1.0 - burnMask) * 4.0;\n" +
                "    vec3 hotTint = mix(vec3(1.0, 0.58, 0.20), vec3(1.0, 0.96, 0.88), uLumaBurn);\n" +
                "    c += vec3(1.0, 0.65, 0.25) * (edgeGlow * uLumaBurn * 0.55);\n" +
                "    c = mix(c, hotTint, clamp(burnMask * uLumaBurn * 1.15, 0.0, 1.0));\n" +
                "  }\n" +
                "  c *= inBounds;\n" +
                "  vec3 scrim = mix(vec3(0.0), vec3(1.0), uScrimWhite);\n" +
                "  c = mix(c, scrim, clamp(uScrimAlpha, 0.0, 1.0));\n" +
                "  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);\n" +
                "}\n"


        val FRAGMENT_UNIFORMS: Set<String> = setOf(
            "uTexSampler", "uLift", "uGain", "uLookSat", "uLookContrast", "uLookIntensity",
            "uBrightness", "uContrast", "uSaturation", "uWarmth", "uTint",
            "uHighlights", "uShadows", "uVignette", "uSharpen", "uFilmGrain", "uHalation", "uHalftone", "uTexelSize",
            "uBlurVec", "uBlurIntensity", "uScrimAlpha", "uScrimWhite",
            "uTransScale", "uTransOffset", "uTransRotRad", "uRadialBlur", "uLumaBurn", "uEdgeMirror",
            "uSwirl", "uRipple", "uPixelate", "uPrismSplit",
            "uFlash", "uGlitch", "uGlow", "uTimeSec", "uGrainSeed",
        )
    }
}
