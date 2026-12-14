package com.projectmediapro.feature.captions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScultaMesh3DTest {

    @Test
    fun allEmbeddedScultaMeshesDecodeWithValidBoundsAndPositiveOutwardVolume() {
        val meshes = listOf(
            "vinylDisc" to ScultaMeshAssets.vinylDisc,
            "chromeMonolith" to ScultaMeshAssets.chromeMonolith,
            "mechGear" to ScultaMeshAssets.mechGear,
            "cassetteShell" to ScultaMeshAssets.cassetteShell,
            "cassetteReel" to ScultaMeshAssets.cassetteReel,
            "splitFlapModule" to ScultaMeshAssets.splitFlapModule,
            "analogTapeReel" to ScultaMeshAssets.analogTapeReel,
            "transitSignGantry" to ScultaMeshAssets.transitSignGantry,
            "matteWindowFrame" to ScultaMeshAssets.matteWindowFrame,
        )
        for ((name, mesh) in meshes) {
            assertTrue("$name vertexCount >= 3", mesh.vertexCount >= 3)
            assertTrue("$name triangleCount >= 1", mesh.triangleCount >= 1)
            assertEquals("$name vertex array size", mesh.vertexCount * 3, mesh.vertices.size)
            assertEquals("$name triangle array size", mesh.triangleCount * 3, mesh.triangles.size)

            for (v in mesh.vertices) {
                assertTrue("$name finite vertex", v.isFinite())
            }
            for (idx in mesh.triangles) {
                assertTrue("$name index in range", idx in 0 until mesh.vertexCount)
            }

            val vol = ScultaMesh3DMath.signedVolume(mesh)
            assertTrue("$name positive outward volume (got $vol)", vol > 0.05)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun decodeBinaryRejectsCorruptMagicHeader() {
        ScultaMeshAssets.decodeBinary(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9))
    }

    @Test(expected = IllegalArgumentException::class)
    fun decodeBinaryRejectsTruncatedPayload() {
        // Valid magic + vCount=3, tCount=1 (expects 8 + 18 + 6 = 32 bytes), only 12 bytes supplied
        val truncated = byteArrayOf(
            'S'.code.toByte(), 'M'.code.toByte(), '3'.code.toByte(), 'D'.code.toByte(),
            3, 0, 1, 0,
            0, 0, 0, 0,
        )
        ScultaMeshAssets.decodeBinary(truncated)
    }

    @Test(expected = IllegalArgumentException::class)
    fun decodeBinaryRejectsOutOfBoundsVertexCount() {
        // vCount = 5000 (> MAX_VERTICES = 4096)
        val header = byteArrayOf(
            'S'.code.toByte(), 'M'.code.toByte(), '3'.code.toByte(), 'D'.code.toByte(),
            0x88.toByte(), 0x13.toByte(), 1, 0,
        )
        ScultaMeshAssets.decodeBinary(header)
    }

    @Test(expected = IllegalArgumentException::class)
    fun decodeBinaryRejectsTriangleIndexOutOfRange() {
        // vCount=3, tCount=1, exact byte length (32), triangle references vertex index 3 (out of bounds)
        val badIdx = ByteArray(32)
        badIdx[0] = 'S'.code.toByte()
        badIdx[1] = 'M'.code.toByte()
        badIdx[2] = '3'.code.toByte()
        badIdx[3] = 'D'.code.toByte()
        badIdx[4] = 3
        badIdx[6] = 1
        // Triangle indices start at byte 26: (0, 1, 3)
        badIdx[28] = 1
        badIdx[30] = 3
        ScultaMeshAssets.decodeBinary(badIdx)
    }

    @Test(expected = IllegalArgumentException::class)
    fun decodeBase64RejectsMalformedPayload() {
        ScultaMeshAssets.decodeBase64("%%%not-valid-base64%%%")
    }

    @Test
    fun sortBackToFrontOrdersAscendingDepthMonotonically() {
        val indices = intArrayOf(10, 20, 30, 40, 50)
        val depths = floatArrayOf(0.8f, -1.2f, 0.0f, -2.5f, 0.4f)
        ScultaMesh3DMath.sortBackToFront(indices, depths, 5)

        assertEquals(listOf(40, 20, 30, 50, 10), indices.toList())
        for (i in 1 until depths.size) {
            assertTrue("monotonic depth at $i", depths[i] >= depths[i - 1])
        }
    }

    @Test
    fun shadeTriangleProducesOpaqueBoundedArgbAndHandlesNaNGracefully() {
        val mat = ScultaMaterialStyle(
            baseArgb = 0xFFB8C6D8.toInt(),
            accentArgb = 0xFF38BDF8.toInt(),
            metallic = 0.9f,
            roughness = 0.2f,
            overallAlpha = 1f,
        )
        val lit = ScultaMesh3DMath.shadeTriangleArgb(
            nx = 0f, ny = 0f, nz = 1f,
            vx = 0f, vy = 0f, vz = 1f,
            lx = 0f, ly = 0f, lz = 1f,
            material = mat,
        )
        val shadow = ScultaMesh3DMath.shadeTriangleArgb(
            nx = 0f, ny = 0f, nz = 1f,
            vx = 0f, vy = 0f, vz = 1f,
            lx = 0f, ly = 0f, lz = -1f,
            material = mat,
        )
        assertEquals(0xFF, (lit ushr 24) and 0xFF)
        assertEquals(0xFF, (shadow ushr 24) and 0xFF)
        val litR = (lit ushr 16) and 0xFF
        val shadowR = (shadow ushr 16) and 0xFF
        assertTrue("lit face ($litR) brighter than shadowed face ($shadowR)", litR > shadowR)

        // NaN roughness must fall back cleanly instead of poisoning RGB to 0
        val nanMat = mat.copy(roughness = Float.NaN)
        val nanLit = ScultaMesh3DMath.shadeTriangleArgb(
            nx = 0f, ny = 0f, nz = 1f,
            vx = 0f, vy = 0f, vz = 1f,
            lx = 0f, ly = 0f, lz = 1f,
            material = nanMat,
        )
        assertTrue("NaN roughness produces non-black lit face", ((nanLit ushr 16) and 0xFF) > 0)
    }

    @Test
    fun sculta3DTemplatesAreRegisteredWithValidPresetsAndPacing() {
        val ids = listOf(
            CaptionTemplateId.VINYL_TURNTABLE_3D,
            CaptionTemplateId.CHROME_MONOLITH_3D,
            CaptionTemplateId.CLOCKWORK_GEAR_3D,
        )
        for (id in ids) {
            val preset = requireNotNull(CaptionPresets.styleForId(id.name))
            assertEquals(id, preset.templateId)
            val spec = KineticLyricTemplates.specFor(id)
            assertEquals(id, spec.id)
            assertTrue("${id.name} displayName non-blank", spec.displayName.isNotBlank())
        }
        assertEquals(LyricsPresetRegistry.MUSIC_SLOW_ID, LyricsPresetRegistry.forTemplate(CaptionTemplateId.VINYL_TURNTABLE_3D).id)
        assertEquals(LyricsPresetRegistry.MUSIC_SLOW_ID, LyricsPresetRegistry.forTemplate(CaptionTemplateId.CHROME_MONOLITH_3D).id)
        assertEquals(LyricsPresetRegistry.MUSIC_FAST_ID, LyricsPresetRegistry.forTemplate(CaptionTemplateId.CLOCKWORK_GEAR_3D).id)
    }
}
