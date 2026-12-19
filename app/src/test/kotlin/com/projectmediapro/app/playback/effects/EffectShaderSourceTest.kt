package com.projectmediapro.app.playback.effects

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GLES 2.0 safety contract for every fragment shader: mediump precision, texture2D sampling,
 * no derivatives / no GLSL 3.00 constructs, constant-bound loops only, and exact uniform
 * name parity with the Kotlin uniform setters (a mismatch would silently no-op a slider).
 */
class EffectShaderSourceTest {

    private fun assertGles2Safe(source: String, uniforms: Set<String>, label: String) {
        assertTrue("$label missing precision", source.contains("precision mediump float;"))
        assertTrue("$label must sample with texture2D", source.contains("texture2D("))
        assertTrue("$label uses derivatives", !source.contains("dFdx") && !source.contains("dFdy"))
        assertTrue(
            "$label requires derivative extension",
            !source.contains("GL_OES_standard_derivatives"),
        )
        assertTrue("$label is not GLES2", !source.contains("#version"))
        assertTrue("$label uses inverseSqrt (GLSL 1.30+)", !source.contains("inverseSqrt"))
        assertTrue("$label writes gl_FragColor", source.contains("gl_FragColor"))
        val loopRegex = Regex("""for\s*\(\s*int\s+\w+\s*=\s*0\s*;\s*\w+\s*<\s*(\d+)\s*;""")
        val allLoops = Regex("""for\s*\(""").findAll(source).count()
        val constantLoops = loopRegex.findAll(source).count()
        assertTrue("$label has non-constant loop bounds", allLoops == constantLoops)
        for (uniform in uniforms) {
            assertTrue(
                "$label missing uniform declaration $uniform",
                Regex("""uniform\s+\w+\s+$uniform\s*;""").containsMatchIn(source),
            )
        }
        val declared = Regex("""uniform\s+\w+\s+(\w+)\s*;""").findAll(source)
            .map { it.groupValues[1] }.toSet()
        assertTrue(
            "$label declares undeclared-in-Kotlin uniforms: ${declared - uniforms}",
            declared == uniforms,
        )
    }

    @Test
    fun `vertex shader binds Media3 frame attributes`() {
        val vs = LiveColorGradeGlEffect.VERTEX_SHADER
        assertTrue(vs.contains("attribute vec4 aFramePosition;"))
        assertTrue(vs.contains("attribute vec4 aTexCoords;"))
        assertTrue(vs.contains("vTexCoord = aTexCoords.xy;"))
    }

    @Test
    fun `live grade shader is GLES2 safe with uniform parity`() {
        assertGles2Safe(
            LiveColorGradeGlEffect.FRAGMENT_SHADER,
            LiveColorGradeGlEffect.FRAGMENT_UNIFORMS,
            "LiveColorGrade",
        )
        val src = LiveColorGradeGlEffect.FRAGMENT_SHADER
        assertTrue("missing swirl transition guard", src.contains("if (abs(uSwirl) > 0.001)"))
        assertTrue("missing ripple transition guard", src.contains("if (uRipple > 0.001)"))
        assertTrue("missing pixelate transition guard", src.contains("if (uPixelate > 0.001)"))
        assertTrue("missing prism split guard", src.contains("if (uPrismSplit > 0.001)"))
        assertTrue("missing film grain guard", src.contains("if (uFilmGrain > 0.001)"))
        assertTrue("missing halation guard", src.contains("if (uHalation > 0.001)"))
        assertTrue("missing halftone guard", src.contains("if (uHalftone > 0.001)"))
        assertTrue("missing soft-light grain blend", src.contains("blendSoftLight("))
        assertTrue("missing psrdnoise function", src.contains("float psrdnoise("))
        assertTrue("missing fp16-safe periodic flow hash", src.contains("mod(p, 16.0)"))
        assertTrue("missing flow warp guard", src.contains("if (uFlowWarp > 0.001)"))
        assertTrue("missing flow aura guard", src.contains("if (uFlowAura > 0.001)"))
        assertTrue("missing flow phase uniform usage", src.contains("uFlowPhase"))
        assertTrue("missing gl-transitions mode uniform guard", src.contains("if (uGlTransProgress > 0.001 && uGlTransMode > 0.5)"))
        assertTrue("missing glTransMask composition", src.contains("c *= inBounds * glTransMask;"))
        assertTrue("missing guarded atan for radial/kaleido transitions", src.contains("abs(rwD.x) + abs(rwD.y) > 0.0001"))
        assertTrue("missing hex dissolve lattice", src.contains("vec2(1.0, 1.7320508)"))
    }

    @Test
    fun `rain glass shader is GLES2 safe with uniform parity`() {
        assertGles2Safe(
            RainGlassGlEffect.FRAGMENT_SHADER,
            RainGlassGlEffect.FRAGMENT_UNIFORMS,
            "RainGlass",
        )
    }

    @Test
    fun `shape mask shader is GLES2 safe with uniform parity`() {
        assertGles2Safe(
            ShapeMaskGlEffect.FRAGMENT_SHADER,
            ShapeMaskGlEffect.FRAGMENT_UNIFORMS,
            "ShapeMask",
        )
        val src = ShapeMaskGlEffect.FRAGMENT_SHADER
        assertTrue("must flip screen Y for Canvas parity", src.contains("vec2(vTexCoord.x, 1.0 - vTexCoord.y)"))
        assertTrue("must include analytic heart SDF", src.contains("heartSdf("))
        assertTrue("must support INTERSECT and UNION combine", src.contains("uMaskCombine > 0.5"))
        assertTrue("must output premultiplied alpha for canvas background compositing", src.contains("vec4(tex.rgb * m, tex.a * m)"))
    }

    @Test
    fun `rain glass implements photoreal convex refraction dispersion pinpoint specular scene caustic and 2-harmonic rivulets`() {
        val src = RainGlassGlEffect.FRAGMENT_SHADER
        assertTrue("no analytic normal", src.contains("normalize(vec3(q"))
        assertTrue("no screen-space refraction mapping", src.contains("toScreen(g + og"))
        assertTrue("no convex lens refraction boost", src.contains("uRefraction * 2.55"))
        assertTrue("no razor-sharp drop edge", src.contains("smoothstep(0.88, 1.0, length(q))"))
        assertTrue("no chromatic dispersion", src.contains("water.r") && src.contains("water.b"))
        assertTrue("no pinpoint specular glint", src.contains("pow(max(nl, 1e-4), 64.0)"))
        assertTrue("must not include broad milky pow(nl, 10.0) wash", !src.contains("pow(nl, 10.0)"))
        assertTrue("no scene-driven bottom caustic", src.contains("water * 0.24 * lowerArc"))
        assertTrue("must not add flat gray lowerArc fill", !src.contains("vec3(0.06, 0.07, 0.08)"))
        assertTrue("no crisp meniscus contact shadow", src.contains("rimShadow"))
        assertTrue("fog loop must stay at 8 taps for budget GPUs", src.contains("for (int i = 0; i < 8; i++)"))
        assertTrue("gaussian bokeh loop must stay at 12 taps", src.contains("for (int i = 0; i < 12; i++)"))
        assertTrue("no conditional refraction guard", src.contains("if (dm > 0.02)"))
        assertTrue("no preset wind slant", src.contains("uWindSlant"))
        assertTrue("no preset streak boost", src.contains("uStreakBoost"))
        assertTrue("no preset micro boost", src.contains("uMicroBoost"))
        assertTrue("no preset fog tint", src.contains("uFogTint"))
        assertTrue("no fp16 mod-128 hash guard", src.contains("mod(p, 128.0)"))
        assertTrue("no aspect-ratio scaling", src.contains("max(uAspect, 0.001)"))
        assertTrue("wall-clock risk: shader must only use uTimeSec", !src.contains("uWallTime"))
        assertTrue("missing 2-harmonic serpentine lateral wobble", src.contains("0.70 * sin(TAU * 0.65 * wrc + wPh)"))
        assertTrue("missing speed-reactive teardrop elongation", src.contains("float elong = mix(1.18, 1.48, spd)"))
        assertTrue("missing wet-wake sheen mask", src.contains("wakeMask"))
        assertTrue("missing Interleaved Gradient Noise Vogel bokeh dithering", src.contains("52.9829189 * fract(dot(gl_FragCoord.xy"))
        assertTrue("micro-mist must scale smoothly with density", src.contains("dens * uMicroBoost * 0.34"))
        assertTrue("must not lift dark scenes with 0.70 gray haze", !src.contains("mix(dot(col, LUMA), 0.70"))
        assertTrue("must preserve input alpha", src.contains("baseTex.a"))
    }

    @Test
    fun `chroma key shader is GLES2 safe with YCbCr keying and premultiplied alpha`() {
        assertGles2Safe(
            ChromaKeyGlEffect.FRAGMENT_SHADER,
            ChromaKeyGlEffect.FRAGMENT_UNIFORMS,
            "ChromaKey",
        )
        val src = ChromaKeyGlEffect.FRAGMENT_SHADER
        assertTrue("must use BT.601 YCbCr chroma", src.contains("rgbToCbCr"))
        assertTrue("must smoothstep on clamped similarity", src.contains("smoothstep(sim"))
        assertTrue("must guard achromatic key colors", src.contains("keyChroma"))
        assertTrue("must output premultiplied alpha", src.contains("vec4(c * outAlpha, outAlpha)"))
        assertTrue("must preserve alpha when disabled", src.contains("gl_FragColor = tex;"))
        assertTrue("must support matte choke and edge feather", src.contains("uEdgeChoke") && src.contains("uEdgeFeather"))
        assertTrue("must preserve luminance during despill", src.contains("origLuma") && src.contains("newLuma"))
    }

    @Test
    fun `grade shader implements motion blur radial blur luma burn edge mirror scrim flash and glitch`() {
        val src = LiveColorGradeGlEffect.FRAGMENT_SHADER
        assertTrue(src.contains("uBlurVec"))
        assertTrue(src.contains("uRadialBlur"))
        assertTrue(src.contains("uLumaBurn"))
        assertTrue(src.contains("uEdgeMirror"))
        assertTrue(src.contains("resolveUv("))
        assertTrue(src.contains("sampleRadial("))
        assertTrue(src.contains("burnMask"))
        assertTrue(src.contains("uLookIntensity"))
        assertTrue(src.contains("uHighlights"))
        assertTrue(src.contains("uShadows"))
        assertTrue(src.contains("uTint"))
        assertTrue(src.contains("uVignette"))
        assertTrue(src.contains("uSharpen"))
        assertTrue(src.contains("uTexelSize"))
        assertTrue(src.contains("uScrimAlpha"))
        assertTrue(src.contains("uFlash"))
        assertTrue(src.contains("glitchOff"))
        assertTrue(src.contains("uNatronFx"))
        assertTrue(src.contains("shKeep"))
        assertTrue(src.contains("crtBezelMask"))
        assertTrue(src.contains("ssBand"))
    }

    @Test
    fun `glow bloom shader is GLES2 safe with uniform parity and soft-knee highlight extraction`() {
        assertGles2Safe(
            GlowGlEffect.FRAGMENT_SHADER,
            GlowGlEffect.FRAGMENT_UNIFORMS,
            "Glow",
        )
        val src = GlowGlEffect.FRAGMENT_SHADER
        assertTrue("must extract highlights with soft knee", src.contains("extractHighlight("))
        assertTrue("must use dual-ring bloom gather", src.contains("coreStep") && src.contains("outerStep"))
        assertTrue("must use highp UV precision when supported", src.contains("GL_FRAGMENT_PRECISION_HIGH"))
        assertTrue("must not use GLSL ES 3.00 array constructors", !src.contains("vec2[]("))
    }

    @Test
    fun `morph cut shaders are GLES2 safe with uniform parity exposure match and occlusion fallback`() {
        assertGles2Safe(
            MorphCutGlEffect.COPY_FRAGMENT_SHADER,
            MorphCutGlEffect.COPY_FRAGMENT_UNIFORMS,
            "MorphCutCopy",
        )
        assertGles2Safe(
            MorphCutGlEffect.FRAGMENT_SHADER,
            MorphCutGlEffect.FRAGMENT_UNIFORMS,
            "MorphCut",
        )
        val src = MorphCutGlEffect.FRAGMENT_SHADER
        assertTrue("must use 8-direction coarse search", src.contains("for (int i = 0; i < 8; i++)"))
        assertTrue("must use 4-direction fine search", src.contains("for (int j = 0; j < 4; j++)"))
        assertTrue("must use highp UV precision when supported", src.contains("GL_FRAGMENT_PRECISION_HIGH"))
        assertTrue("must refine sub-pixel flow via damped Lucas-Kanade", src.contains("lkDelta"))
        assertTrue("must support boundary exposure normalization", src.contains("uExposureMatch"))
        assertTrue("must blend back to linear cross-fade on occlusion or scene cut", src.contains("mix(rawBlend, warped, conf)"))
        assertTrue("must not use GLSL ES 3.00 array constructors", !src.contains("vec2[]("))
    }

    @Test
    fun `cube lut shader is GLES2 safe with uniform parity and trilinear strip sampling`() {
        assertGles2Safe(
            CubeLutGlEffect.FRAGMENT_SHADER,
            CubeLutGlEffect.FRAGMENT_UNIFORMS,
            "CubeLut",
        )
        val src = CubeLutGlEffect.FRAGMENT_SHADER
        assertTrue("must sample uLutSampler", src.contains("texture2D(uLutSampler"))
        assertTrue("must guard disabled LUT", src.contains("uLutSize < 2.0"))
        assertTrue("must blend by uIntensity", src.contains("mix(baseTex.rgb, graded"))
        assertTrue("must preserve alpha", src.contains("baseTex.a"))
    }

    @Test
    fun `corner pin shader is GLES2 safe with uniform parity and horizon clipping`() {
        assertGles2Safe(
            CornerPinGlEffect.FRAGMENT_SHADER,
            CornerPinGlEffect.FRAGMENT_UNIFORMS,
            "CornerPin",
        )
        val src = CornerPinGlEffect.FRAGMENT_SHADER
        assertTrue("must clip behind vanishing horizon", src.contains("w <= 0.0001"))
        assertTrue("must feather quad edges", src.contains("uEdgeFeather"))
        assertTrue("must output premultiplied alpha", src.contains("vec4(tex.rgb * mask, tex.a * mask)"))
    }
}
