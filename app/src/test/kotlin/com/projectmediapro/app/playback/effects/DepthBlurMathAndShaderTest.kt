package com.projectmediapro.app.playback.effects

import com.projectmediapro.core.model.DepthBlurConfig
import com.projectmediapro.feature.captions.OnnxModelVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DepthBlurMathAndShaderTest {

    @Test
    fun rgba252ToNchw_appliesExactImageNetNormalization() {
        val rgba = ByteArray(DepthBlurMath.RGBA_BYTE_COUNT)
        // Pixel 0: pure white (255, 255, 255, 255)
        rgba[0] = 0xFF.toByte()
        rgba[1] = 0xFF.toByte()
        rgba[2] = 0xFF.toByte()
        rgba[3] = 0xFF.toByte()
        // Pixel 1: pure black (0, 0, 0, 255)
        rgba[7] = 0xFF.toByte()

        val nchw = FloatArray(DepthBlurMath.NCHW_FLOAT_COUNT)
        DepthBlurMath.rgba252ToNchw(rgba, nchw)

        val gOff = DepthBlurMath.PIXEL_COUNT
        val bOff = DepthBlurMath.PIXEL_COUNT * 2

        assertEquals((1f - 0.485f) / 0.229f, nchw[0], 1e-4f)
        assertEquals((1f - 0.456f) / 0.224f, nchw[gOff], 1e-4f)
        assertEquals((1f - 0.406f) / 0.225f, nchw[bOff], 1e-4f)

        assertEquals((0f - 0.485f) / 0.229f, nchw[1], 1e-4f)
        assertEquals((0f - 0.456f) / 0.224f, nchw[gOff + 1], 1e-4f)
        assertEquals((0f - 0.406f) / 0.225f, nchw[bOff + 1], 1e-4f)
    }

    @Test
    fun normalizeDepthToBytes_handlesRangeNonFiniteAndFlatMaps() {
        val raw = floatArrayOf(-2.0f, 0.0f, 2.0f, Float.NaN, Float.POSITIVE_INFINITY)
        val out = ByteArray(5)
        assertTrue(DepthBlurMath.normalizeDepthToBytes(raw, out))
        assertEquals(0, out[0].toInt() and 0xFF)
        assertEquals(128, out[1].toInt() and 0xFF)
        assertEquals(255, out[2].toInt() and 0xFF)
        assertEquals(128, out[3].toInt() and 0xFF)
        assertEquals(128, out[4].toInt() and 0xFF)

        val flat = FloatArray(4) { 42f }
        val flatOut = ByteArray(4)
        assertFalse(DepthBlurMath.normalizeDepthToBytes(flat, flatOut))
        for (b in flatOut) {
            assertEquals(128, b.toInt() and 0xFF)
        }
    }

    @Test
    fun computeCircleOfConfusion_respectsFocalPlaneFocusBandAndInvert() {
        val focal = 0.72f
        val range = 0.18f
        // Inside focus slab -> CoC == 0
        assertEquals(0f, DepthBlurMath.computeCircleOfConfusion(0.72f, focal, range, 0.8f, false), 1e-5f)
        assertEquals(0f, DepthBlurMath.computeCircleOfConfusion(0.60f, focal, range, 0.8f, false), 1e-5f)

        // Far background -> high CoC
        val bgCoc = DepthBlurMath.computeCircleOfConfusion(0.05f, focal, range, 0.8f, false)
        assertTrue("Expected positive background CoC, got $bgCoc", bgCoc > 0.45f)

        // Inverted focus -> focal plane gets maximum blur, far background gets lower blur
        val invFocalCoc = DepthBlurMath.computeCircleOfConfusion(0.72f, focal, range, 0.8f, true)
        val invBgCoc = DepthBlurMath.computeCircleOfConfusion(0.05f, focal, range, 0.8f, true)
        assertEquals(0.8f, invFocalCoc, 1e-5f)
        assertTrue("Expected inverted focal CoC > background CoC", invFocalCoc > invBgCoc)

        // Zero blurStrength always yields 0 CoC even when inverted
        assertEquals(0f, DepthBlurMath.computeCircleOfConfusion(0.72f, focal, range, 0f, true), 1e-5f)
    }

    @Test
    fun computeParallaxOffset_pivotsAtFocalPlaneAndOpposesForegroundBackground() {
        val focal = 0.7f
        val (zeroDx, zeroDy) = DepthBlurMath.computeParallaxOffset(0.1f, focal, 0f, 1f, 0.25f)
        assertEquals(0f, zeroDx, 1e-6f)
        assertEquals(0f, zeroDy, 1e-6f)

        // At focal plane -> zero shift
        val (pivotDx, pivotDy) = DepthBlurMath.computeParallaxOffset(focal, focal, 1f, 1f, 0.25f)
        assertEquals(0f, pivotDx, 1e-6f)
        assertEquals(0f, pivotDy, 1e-6f)

        // At t = 0.25s with speed = 1.0, phase = PI/2 -> sin = 1, cos = 0
        val (fgDx, _) = DepthBlurMath.computeParallaxOffset(1.0f, focal, 1f, 1f, 0.25f)
        val (bgDx, _) = DepthBlurMath.computeParallaxOffset(0.0f, focal, 1f, 1f, 0.25f)
        assertTrue("Foreground shift should be positive, got $fgDx", fgDx > 0f)
        assertTrue("Background shift should be negative, got $bgDx", bgDx < 0f)
        val zoomEdgeMargin = 0.5f - 0.5f / (1f + DepthBlurMath.MAX_PARALLAX_ZOOM)
        assertTrue("Safety zoom margin ($zoomEdgeMargin) must exceed MAX_PARALLAX_UV", zoomEdgeMargin > DepthBlurMath.MAX_PARALLAX_UV)
        assertTrue("Max displacement must stay within safety zoom", abs(bgDx) <= zoomEdgeMargin)
    }

    @Test
    fun shaderUniformsAndVariantMetadata_matchContract() {
        for (uniform in DepthBlurGlEffect.COMPOSITE_UNIFORMS) {
            assertTrue(
                "Missing uniform $uniform in DepthBlurGlEffect.COMPOSITE_FRAGMENT_SHADER",
                DepthBlurGlEffect.COMPOSITE_FRAGMENT_SHADER.contains(uniform),
            )
        }
        val params = DepthBlurParams.fromConfig(DepthBlurConfig.PARALLAX_2_5D)
        assertTrue(params.isActive)
        assertFalse(DepthBlurParams.fromConfig(DepthBlurConfig.DISABLED).isActive)

        val variant = OnnxModelVariant.DEPTH_ANYTHING_V2_SMALL
        assertTrue(variant.downloadUrl.startsWith("https://storage.googleapis.com/ailia-models/"))
        assertEquals(64, variant.expectedSha256.length)
        assertTrue(variant.maxAllowedBytes > variant.expectedArchiveBytes)
    }
}
