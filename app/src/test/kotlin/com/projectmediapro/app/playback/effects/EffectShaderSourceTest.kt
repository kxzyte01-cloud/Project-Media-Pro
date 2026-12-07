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
    fun `rain glass implements convex refraction dispersion specular caustics 5-tap fog and preset physics`() {
        val src = RainGlassGlEffect.FRAGMENT_SHADER
        assertTrue("no analytic normal", src.contains("normalize(vec3(grad"))
        assertTrue("no refraction offset clamp", src.contains("clamp(uv - refractOffset, 0.001, 0.999)"))
        assertTrue("no chromatic dispersion", src.contains("refracted.r") && src.contains("refracted.b"))
        assertTrue("no specular highlight", src.contains("32.0"))
        assertTrue("no bottom caustic glow", src.contains("caustic"))
        assertTrue("no Vogel disk bokeh", src.contains("2.39996"))
        assertTrue("fog loop must stay at 5 taps for budget GPUs", src.contains("for (int i = 0; i < 5; i++)"))
        assertTrue("no conditional refraction guard", src.contains("if (dropMask > 0.01)"))
        assertTrue("no preset wind slant", src.contains("uWindSlant"))
        assertTrue("no preset streak boost", src.contains("uStreakBoost"))
        assertTrue("no preset micro boost", src.contains("uMicroBoost"))
        assertTrue("no preset fog tint", src.contains("uFogTint"))
        assertTrue("no fp16 mod-128 hash guard", src.contains("mod(p, 128.0)"))
        assertTrue("no aspect-ratio inverse scaling", src.contains("1.0 / max(uAspect, 0.001)"))
        assertTrue("wall-clock risk: shader must only use uTimeSec", !src.contains("uWallTime"))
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
    }

    @Test
    fun `grade shader implements motion blur scrim flash and glitch`() {
        val src = LiveColorGradeGlEffect.FRAGMENT_SHADER
        assertTrue(src.contains("uBlurVec"))
        assertTrue(src.contains("uScrimAlpha"))
        assertTrue(src.contains("uFlash"))
        assertTrue(src.contains("glitchOff"))
    }
}
