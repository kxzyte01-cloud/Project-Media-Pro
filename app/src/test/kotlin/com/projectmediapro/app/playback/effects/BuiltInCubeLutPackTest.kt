package com.projectmediapro.app.playback.effects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltInCubeLutPackTest {

    private val safeIdRegex = Regex("^[a-z0-9_-]{1,64}$")

    @Test
    fun `all built-in LUTs have safe ids, valid 17x17x17 strip atlases, and binary round-trip`() {
        val list = BuiltInCubeLutPack.listBuiltIns()
        assertEquals(6, list.size)
        assertEquals(list.size, list.map { it.id }.toSet().size)
        assertEquals(list.size, list.map { it.title }.toSet().size)

        for (item in list) {
            assertTrue("Unsafe built-in LUT id: ${item.id}", safeIdRegex.matches(item.id))
            assertTrue("Expected isBuiltIn=true for ${item.id}", item.isBuiltIn)
            assertTrue("Expected isBuiltInId=true for ${item.id}", BuiltInCubeLutPack.isBuiltInId(item.id))
            assertEquals(BuiltInCubeLutPack.LUT_SIZE, item.size)

            val data = BuiltInCubeLutPack.loadBuiltIn(item.id)
            assertNotNull("Missing CubeLutData for ${item.id}", data)
            val lut = requireNotNull(data)
            assertEquals(item.title, lut.title)
            assertEquals(17, lut.size)
            assertEquals(289, lut.atlasWidth)
            assertEquals(17, lut.atlasHeight)
            assertEquals(17 * 17 * 17 * 4, lut.rgbaBytes.size)

            // Verify binary persistence round-trip compatibility
            val encoded = CubeLutParser.encodeBinary(lut)
            val decoded = CubeLutParser.decodeBinary(encoded)
            assertEquals(lut, decoded)
        }
    }

    @Test
    fun `rejects unknown and path-traversal ids safely`() {
        assertFalse(BuiltInCubeLutPack.isBuiltInId("../evil"))
        assertFalse(BuiltInCubeLutPack.isBuiltInId("unknown_lut"))
        assertNull(BuiltInCubeLutPack.loadBuiltIn("../evil"))
        assertNull(BuiltInCubeLutPack.loadBuiltIn(""))
        assertNull(BuiltInCubeLutPack.loadBuiltIn("unknown_lut"))
    }

    @Test
    fun `gtg warm select preserves warm orange chroma while desaturating cool blue`() {
        val lut = requireNotNull(BuiltInCubeLutPack.loadBuiltIn(BuiltInCubeLutPack.ID_GTG_WARM_SELECT))
        // Sample warm orange (r=14, g=7, b=2) vs cool blue (r=2, g=7, b=14)
        val warmRgb = sampleGrid(lut, r = 14, g = 7, b = 2)
        val coolRgb = sampleGrid(lut, r = 2, g = 7, b = 14)

        val warmChroma = maxOf(warmRgb[0], warmRgb[1], warmRgb[2]) - minOf(warmRgb[0], warmRgb[1], warmRgb[2])
        val coolChroma = maxOf(coolRgb[0], coolRgb[1], coolRgb[2]) - minOf(coolRgb[0], coolRgb[1], coolRgb[2])
        assertTrue(
            "Expected warm chroma ($warmChroma) to strongly exceed cool chroma ($coolChroma)",
            warmChroma > coolChroma + 80,
        )
    }

    @Test
    fun `gtg cool cinema produces cooler highlights than gtg teal orange`() {
        val tealOrange = requireNotNull(BuiltInCubeLutPack.loadBuiltIn(BuiltInCubeLutPack.ID_GTG_TEAL_ORANGE))
        val coolCinema = requireNotNull(BuiltInCubeLutPack.loadBuiltIn(BuiltInCubeLutPack.ID_GTG_COOL_CINEMA))

        // Sample neutral bright highlight (r=13, g=13, b=13)
        val toHigh = sampleGrid(tealOrange, r = 13, g = 13, b = 13)
        val ccHigh = sampleGrid(coolCinema, r = 13, g = 13, b = 13)

        // Teal & Orange highlights lean warm (R > B), Cool Cinema highlights lean cool (B > R)
        assertTrue("Expected Teal & Orange highlight R > B, got ${toHigh.contentToString()}", toHigh[0] > toHigh[2])
        assertTrue("Expected Cool Cinema highlight B > R, got ${ccHigh.contentToString()}", ccHigh[2] > ccHigh[0])
    }

    @Test
    fun `bleach bypass reduces midtone saturation relative to input`() {
        val lut = requireNotNull(BuiltInCubeLutPack.loadBuiltIn(BuiltInCubeLutPack.ID_BLEACH_BYPASS))
        // Saturated midtone green-ish (r=4, g=12, b=4) -> input chroma = (12-4)/16 * 255 = 127
        val out = sampleGrid(lut, r = 4, g = 12, b = 4)
        val outChroma = maxOf(out[0], out[1], out[2]) - minOf(out[0], out[1], out[2])
        assertTrue("Expected reduced chroma (< 80), got $outChroma", outChroma < 80)
    }

    private fun sampleGrid(lut: CubeLutData, r: Int, g: Int, b: Int): IntArray {
        val x = b * lut.size + r
        val idx = (g * lut.atlasWidth + x) * 4
        return intArrayOf(
            lut.rgbaBytes[idx].toInt() and 0xFF,
            lut.rgbaBytes[idx + 1].toInt() and 0xFF,
            lut.rgbaBytes[idx + 2].toInt() and 0xFF,
        )
    }
}
