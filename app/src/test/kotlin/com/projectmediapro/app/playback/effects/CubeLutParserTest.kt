package com.projectmediapro.app.playback.effects

import com.projectmediapro.core.model.CustomLutConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class CubeLutParserTest {

    @Test
    fun `parses valid 2x2x2 identity cube LUT and encodes binary round-trip`() {
        val cubeText = """
            # Sample identity 3D LUT
            TITLE "Teal Orange Test"
            LUT_3D_SIZE 2
            DOMAIN_MIN 0.0 0.0 0.0
            DOMAIN_MAX 1.0 1.0 1.0
            0.0 0.0 0.0
            1.0 0.0 0.0
            0.0 1.0 0.0
            1.0 1.0 0.0
            0.0 0.0 1.0
            1.0 0.0 1.0
            0.0 1.0 1.0
            1.0 1.0 1.0
        """.trimIndent()

        val data = CubeLutParser.parseText(cubeText)
        assertEquals("Teal Orange Test", data.title)
        assertEquals(2, data.size)
        assertEquals(4, data.atlasWidth)
        assertEquals(2, data.atlasHeight)
        assertEquals(32, data.rgbaBytes.size)

        // Check (r=1, g=0, b=1) -> x = b*size + r = 3, y = g = 0 -> RGB = (255, 0, 255)
        val idx = (0 * 4 + 3) * 4
        assertEquals(255, data.rgbaBytes[idx].toInt() and 0xFF)
        assertEquals(0, data.rgbaBytes[idx + 1].toInt() and 0xFF)
        assertEquals(255, data.rgbaBytes[idx + 2].toInt() and 0xFF)
        assertEquals(255, data.rgbaBytes[idx + 3].toInt() and 0xFF)

        val encoded = CubeLutParser.encodeBinary(data)
        val decoded = CubeLutParser.decodeBinary(encoded)
        assertEquals(data, decoded)
    }

    @Test
    fun `downsamples 35x35x35 cube LUT cleanly to 33x33x33 atlas`() {
        val n = 35
        val sb = StringBuilder(n * n * n * 18)
        sb.appendLine("TITLE \"Large Identity\"")
        sb.appendLine("LUT_3D_SIZE $n")
        val max = (n - 1).toFloat()
        for (b in 0 until n) {
            for (g in 0 until n) {
                for (r in 0 until n) {
                    sb.append(r / max).append(' ').append(g / max).append(' ').append(b / max).append('\n')
                }
            }
        }
        val data = CubeLutParser.parseText(sb.toString())
        assertEquals(CubeLutParser.MAX_ATLAS_DIM, data.size)
        assertEquals(33 * 33, data.atlasWidth)
        assertEquals(33, data.atlasHeight)

        // Midpoint (16, 16, 16) should map to ~128, 128, 128
        val x = 16 * 33 + 16
        val idx = (16 * data.atlasWidth + x) * 4
        assertTrue((data.rgbaBytes[idx].toInt() and 0xFF) in 126..130)
        assertTrue((data.rgbaBytes[idx + 1].toInt() and 0xFF) in 126..130)
        assertTrue((data.rgbaBytes[idx + 2].toInt() and 0xFF) in 126..130)
    }

    @Test
    fun `rejects malformed, 1D, NaN, and oversized cube inputs`() {
        val badInputs = listOf(
            "LUT_1D_SIZE 32\n0 0 0",
            "LUT_3D_SIZE 2\n0.0 0.0 0.0\n",
            "LUT_3D_SIZE 2\nNaN 0.0 0.0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0",
            "LUT_3D_SIZE 99\n0 0 0",
            "LUT_3D_SIZE 2\nDOMAIN_MIN 1.0 1.0 1.0\nDOMAIN_MAX 0.0 0.0 0.0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0",
        )
        for (bad in badInputs) {
            var threw = false
            try {
                CubeLutParser.parseText(bad)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected failure for: $bad", threw)
        }

        val oversized = ByteArray(4096) { 'a'.code.toByte() }
        var sizeThrew = false
        try {
            CubeLutParser.parse(ByteArrayInputStream(oversized), maxBytes = 1024L)
        } catch (_: IllegalArgumentException) {
            sizeThrew = true
        }
        assertTrue(sizeThrew)
    }

    @Test
    fun `custom lut config and params sanitize path traversal and invalid floats`() {
        val unsafe = CustomLutConfig(lutId = "../evil/path", displayName = "Bad", intensity = Float.NaN).sanitized()
        assertEquals("", unsafe.lutId)
        assertTrue(unsafe.isIdentity)

        val valid = CustomLutConfig(lutId = "teal_orange_42", displayName = "Teal Orange", intensity = 1.8f).sanitized()
        assertEquals("teal_orange_42", valid.lutId)
        assertEquals(1f, valid.intensity, 0.001f)
        assertFalse(valid.isIdentity)

        val params = CubeLutParams(enabled = true, lutId = "teal_orange_42", intensity = 0.75f).sanitized()
        assertTrue(params.isActive)
        assertEquals(0.75f, params.intensity, 0.001f)
        assertFalse(CubeLutParams(enabled = true, lutId = "../bad", intensity = 1f).sanitized().isActive)
    }

    @Test
    fun `strips UTF-8 BOM and applies DOMAIN_MIN DOMAIN_MAX to input coordinates`() {
        val cubeText = "\uFEFF" + """
            TITLE "Custom Domain"
            LUT_3D_SIZE 2
            DOMAIN_MIN 0.2 0.2 0.2
            DOMAIN_MAX 0.8 0.8 0.8
            0.0 0.0 0.0
            1.0 0.0 0.0
            0.0 1.0 0.0
            1.0 1.0 0.0
            0.0 0.0 1.0
            1.0 0.0 1.0
            0.0 1.0 1.0
            1.0 1.0 1.0
        """.trimIndent()
        val data = CubeLutParser.parseText(cubeText)
        assertEquals("Custom Domain", data.title)
        // Output at input (0,0,0) must clamp to domain min -> (0,0,0), not be shifted to negative/positive
        val idx0 = 0
        assertEquals(0, data.rgbaBytes[idx0].toInt() and 0xFF)
        assertEquals(0, data.rgbaBytes[idx0 + 1].toInt() and 0xFF)
        assertEquals(0, data.rgbaBytes[idx0 + 2].toInt() and 0xFF)
        // Output at input (1,1,1) must map to (1,1,1) -> (255,255,255)
        val idxMax = ((data.size - 1) * data.atlasWidth + ((data.size - 1) * data.size + (data.size - 1))) * 4
        assertEquals(255, data.rgbaBytes[idxMax].toInt() and 0xFF)
        assertEquals(255, data.rgbaBytes[idxMax + 1].toInt() and 0xFF)
        assertEquals(255, data.rgbaBytes[idxMax + 2].toInt() and 0xFF)
    }
}
