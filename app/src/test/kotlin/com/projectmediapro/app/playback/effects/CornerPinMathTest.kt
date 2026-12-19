package com.projectmediapro.app.playback.effects

import com.projectmediapro.core.model.CornerPinConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CornerPinMathTest {

    @Test
    fun `disabled or identity corners produce identity homography`() {
        val h = CornerPinMath.computeInverseHomography(CornerPinParams.DISABLED)
        assertEquals(1f, h[0], 1e-4f)
        assertEquals(0f, h[1], 1e-4f)
        assertEquals(0f, h[2], 1e-4f)
        assertEquals(0f, h[3], 1e-4f)
        assertEquals(1f, h[4], 1e-4f)
        assertEquals(0f, h[5], 1e-4f)
        assertEquals(0f, h[6], 1e-4f)
        assertEquals(0f, h[7], 1e-4f)
        assertEquals(1f, h[8], 1e-4f)
    }

    @Test
    fun `perspective trapezoid maps all 4 destination corners back to unit source corners in GL space`() {
        val params = CornerPinParams.fromConfig(CornerPinConfig.TILT_UP)
        assertTrue(params.isActive)
        val h = CornerPinMath.computeInverseHomography(params)

        // UI top-left -> GL (tlX, 1 - tlY) must map to source (0, 1)
        val tl = CornerPinMath.mapDestToSource(h, params.topLeftX, 1f - params.topLeftY)
            ?: error("Expected non-null TL mapping")
        assertNotNull(tl)
        assertEquals(0f, tl.first, 1e-3f)
        assertEquals(1f, tl.second, 1e-3f)

        // UI top-right -> GL (trX, 1 - trY) must map to source (1, 1)
        val tr = CornerPinMath.mapDestToSource(h, params.topRightX, 1f - params.topRightY)
            ?: error("Expected non-null TR mapping")
        assertNotNull(tr)
        assertEquals(1f, tr.first, 1e-3f)
        assertEquals(1f, tr.second, 1e-3f)

        // UI bottom-left -> GL (blX, 1 - blY) must map to source (0, 0)
        val bl = CornerPinMath.mapDestToSource(h, params.bottomLeftX, 1f - params.bottomLeftY)
            ?: error("Expected non-null BL mapping")
        assertNotNull(bl)
        assertEquals(0f, bl.first, 1e-3f)
        assertEquals(0f, bl.second, 1e-3f)

        // UI bottom-right -> GL (brX, 1 - brY) must map to source (1, 0)
        val br = CornerPinMath.mapDestToSource(h, params.bottomRightX, 1f - params.bottomRightY)
            ?: error("Expected non-null BR mapping")
        assertNotNull(br)
        assertEquals(1f, br.first, 1e-3f)
        assertEquals(0f, br.second, 1e-3f)
    }

    @Test
    fun `twisted or collinear quad falls back cleanly to identity`() {
        val twisted = CornerPinParams(
            enabled = true,
            topLeftX = 0.9f, topLeftY = 0.1f,
            topRightX = 0.1f, topRightY = 0.1f,
            bottomLeftX = 0.1f, bottomLeftY = 0.9f,
            bottomRightX = 0.9f, bottomRightY = 0.9f,
        )
        val h = CornerPinMath.computeInverseHomography(twisted)
        assertEquals(1f, h[0], 1e-4f)
        assertEquals(1f, h[4], 1e-4f)
        assertEquals(1f, h[8], 1e-4f)
    }

    @Test
    fun `nan and out of range corner pin values sanitize safely`() {
        val wild = CornerPinConfig(
            enabled = true,
            topLeftX = Float.NaN,
            topLeftY = -9f,
            topRightX = 9f,
            topRightY = Float.POSITIVE_INFINITY,
            edgeFeather = 5f,
        ).sanitized()
        assertEquals(0f, wild.topLeftX, 1e-4f)
        assertEquals(CornerPinConfig.MIN_COORD, wild.topLeftY, 1e-4f)
        assertEquals(CornerPinConfig.MAX_COORD, wild.topRightX, 1e-4f)
        assertEquals(0f, wild.topRightY, 1e-4f)
        assertEquals(CornerPinConfig.MAX_FEATHER, wild.edgeFeather, 1e-4f)
        assertFalse(wild.isIdentity)
    }

    @Test
    fun `concave quad falls back to identity while out-of-frame convex quad solves cleanly`() {
        assertFalse(CornerPinMath.isConvexQuad(0f, 0f, 1f, 0f, 0f, 1f, 0.2f, 0.2f))
        val concave = CornerPinParams(
            enabled = true,
            topLeftX = 0f, topLeftY = 0f,
            topRightX = 1f, topRightY = 0f,
            bottomLeftX = 0f, bottomLeftY = 1f,
            bottomRightX = 0.2f, bottomRightY = 0.2f,
        )
        val hConcave = CornerPinMath.computeInverseHomography(concave)
        assertEquals(1f, hConcave[0], 1e-4f)
        assertEquals(1f, hConcave[4], 1e-4f)

        val outOfFrame = CornerPinParams(
            enabled = true,
            topLeftX = -0.2f, topLeftY = -0.1f,
            topRightX = 1.2f, topRightY = 0.05f,
            bottomLeftX = 0.05f, bottomLeftY = 1.15f,
            bottomRightX = 1.1f, bottomRightY = 1.1f,
        )
        val hOut = CornerPinMath.computeInverseHomography(outOfFrame)
        val tl = CornerPinMath.mapDestToSource(hOut, -0.2f, 1.1f) ?: error("Expected TL mapping")
        assertEquals(0f, tl.first, 1e-3f)
        assertEquals(1f, tl.second, 1e-3f)
    }
}
