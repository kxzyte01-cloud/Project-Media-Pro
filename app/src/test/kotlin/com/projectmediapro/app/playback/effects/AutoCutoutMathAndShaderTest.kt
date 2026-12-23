package com.projectmediapro.app.playback.effects

import com.projectmediapro.core.model.AutoCutoutConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCutoutMathAndShaderTest {

    @Test
    fun rgba320ToNchwHandlesBlackFrameWithoutNaN() {
        val blackRgba = ByteArray(AutoCutoutMath.RGBA_BYTE_COUNT)
        val nchw = FloatArray(AutoCutoutMath.NCHW_FLOAT_COUNT)
        val hasSignal = AutoCutoutMath.rgba320ToNchw(blackRgba, nchw)
        assertFalse(hasSignal)
        assertTrue(nchw.all { it == 0f })
    }

    @Test
    fun rgba320ToNchwAppliesImageNetNormalization() {
        val rgba = ByteArray(AutoCutoutMath.RGBA_BYTE_COUNT)
        // Pixel 0: pure white (255, 255, 255, 255) -> normalized rgb = (1, 1, 1)
        rgba[0] = 0xFF.toByte()
        rgba[1] = 0xFF.toByte()
        rgba[2] = 0xFF.toByte()
        rgba[3] = 0xFF.toByte()
        val nchw = FloatArray(AutoCutoutMath.NCHW_FLOAT_COUNT)
        val hasSignal = AutoCutoutMath.rgba320ToNchw(rgba, nchw)
        assertTrue(hasSignal)
        assertEquals((1f - 0.485f) / 0.229f, nchw[0], 1e-4f)
        assertEquals((1f - 0.456f) / 0.224f, nchw[AutoCutoutMath.PIXEL_COUNT], 1e-4f)
        assertEquals((1f - 0.406f) / 0.225f, nchw[AutoCutoutMath.PIXEL_COUNT * 2], 1e-4f)
        // Pixel 1: black (0, 0, 0)
        assertEquals((0f - 0.485f) / 0.229f, nchw[1], 1e-4f)
    }

    @Test
    fun normalizeSaliencyHandlesFlatAndValidMaps() {
        val flat = FloatArray(16) { 0.5f }
        val flatMask = ByteArray(16)
        assertFalse(AutoCutoutMath.normalizeSaliencyToMaskBytes(flat, flatMask))
        assertTrue(flatMask.all { it == 0.toByte() })

        val ramp = floatArrayOf(0.2f, 0.6f, 1.0f, Float.NaN)
        val rampMask = ByteArray(4)
        assertTrue(AutoCutoutMath.normalizeSaliencyToMaskBytes(ramp, rampMask))
        assertEquals(0, rampMask[0].toInt() and 0xFF)
        assertEquals(128, rampMask[1].toInt() and 0xFF)
        assertEquals(255, rampMask[2].toInt() and 0xFF)
        assertEquals(0, rampMask[3].toInt() and 0xFF)
    }

    @Test
    fun shapeMatteAlphaRespectsChokeFeatherAndInvert() {
        // Strong foreground stays opaque; background stays transparent.
        assertEquals(1f, AutoCutoutMath.shapeMatteAlpha(0.95f, 0f, 0.08f, inverted = false), 1e-4f)
        assertEquals(0f, AutoCutoutMath.shapeMatteAlpha(0.05f, 0f, 0.08f, inverted = false), 1e-4f)
        // Inverted swaps foreground/background.
        assertEquals(0f, AutoCutoutMath.shapeMatteAlpha(0.95f, 0f, 0.08f, inverted = true), 1e-4f)
        assertEquals(1f, AutoCutoutMath.shapeMatteAlpha(0.05f, 0f, 0.08f, inverted = true), 1e-4f)
        // Positive choke shrinks foreground (raises threshold above 0.5).
        val unchoked = AutoCutoutMath.shapeMatteAlpha(0.55f, 0f, 0.08f, inverted = false)
        val choked = AutoCutoutMath.shapeMatteAlpha(0.55f, 0.25f, 0.08f, inverted = false)
        assertTrue(unchoked > choked)
    }

    @Test
    fun autoCutoutParamsMapsConfigAndSanitizes() {
        assertEquals(AutoCutoutParams.DISABLED, AutoCutoutParams.fromConfig(null))
        assertEquals(AutoCutoutParams.DISABLED, AutoCutoutParams.fromConfig(AutoCutoutConfig(enabled = false)))

        val active = AutoCutoutParams.fromConfig(
            AutoCutoutConfig(enabled = true, edgeFeather = 0.2f, edgeChoke = -0.1f, inverted = true),
        )
        assertTrue(active.isActive)
        assertEquals(0.2f, active.edgeFeather, 1e-5f)
        assertEquals(-0.1f, active.edgeChoke, 1e-5f)
        assertTrue(active.inverted)
    }

    @Test
    fun shaderSourcesDeclareAllRequiredUniformsAndPremultipliedAlpha() {
        val frag = AutoCutoutGlEffect.COMPOSITE_FRAGMENT_SHADER
        for (u in AutoCutoutGlEffect.COMPOSITE_UNIFORMS) {
            assertTrue("Missing uniform $u in COMPOSITE_FRAGMENT_SHADER", frag.contains(u))
        }
        assertTrue(
            "Composite shader must output premultiplied alpha",
            frag.contains("vec4(tex.rgb * m, tex.a * m)"),
        )
        assertTrue(
            "Downsample shader must flip Y for upright U-2-Netp input",
            AutoCutoutGlEffect.DOWNSAMPLE_FRAGMENT_SHADER.contains("1.0 - vTexCoord.y"),
        )
    }
}
