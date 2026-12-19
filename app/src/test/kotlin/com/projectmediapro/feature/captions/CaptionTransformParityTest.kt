package com.projectmediapro.feature.captions

import com.projectmediapro.app.data.export.ExportOverlayCompositor
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * BUG-6 regression & preview/export parity suite:
 * Verifies that EVERY registered [CaptionTemplateId] (all 48 built-in templates) plus
 * custom motion packs accept nonzero scale and X/Y position deltas, apply them deterministically
 * in [CaptionCanvasRenderer], preserve legacy JSON schema-v1 compatibility, match
 * [ExportOverlayCompositor], and keep the BUG-4 word-space floor intact under scaling.
 */
class CaptionTransformParityTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `every registered caption template accepts nonzero scale and position deltas`() {
        val widthPx = 1080
        val heightPx = 1920

        for (templateId in CaptionTemplateId.entries) {
            val base = CaptionPresets.defaultStyleFor(templateId)
            val baseTransform = CaptionCanvasRenderer.resolveUserTransform(base, widthPx, heightPx)
            assertTrue(
                "$templateId default style must produce identity canvas transform, got $baseTransform",
                baseTransform.isIdentity,
            )

            val shiftedY = if (base.yFraction > 0.65f) 0.25f else 0.85f
            val edited = base.copy(
                fontSizeScale = (base.fontSizeScale + 0.40f).coerceAtMost(1.8f),
                xFraction = 0.72f,
                yFraction = shiftedY,
            )

            // (a) Persistence round-trip preserves scale, xFraction, and yFraction
            val encoded = json.encodeToString(CaptionStyle.serializer(), edited)
            val decoded = json.decodeFromString(CaptionStyle.serializer(), encoded)
            assertEquals("$templateId fontSizeScale round-trip", edited.fontSizeScale, decoded.fontSizeScale, 0.0001f)
            assertEquals("$templateId xFraction round-trip", edited.xFraction, decoded.xFraction, 0.0001f)
            assertEquals("$templateId yFraction round-trip", edited.yFraction, decoded.yFraction, 0.0001f)

            // (b) Renderer applies nonzero transform (either canvas-level for art-directed or native + translateX)
            val editedTransform = CaptionCanvasRenderer.resolveUserTransform(decoded, widthPx, heightPx)
            assertFalse(
                "$templateId edited style must NOT remain identity",
                editedTransform.isIdentity,
            )
            assertEquals(
                "$templateId horizontal translation must match (xFraction - 0.5) * widthPx",
                (0.72f - 0.5f) * widthPx,
                editedTransform.translateX,
                0.5f,
            )
            if (CaptionCanvasRenderer.usesCanvasScaleAndYTransform(decoded)) {
                assertTrue(
                    "$templateId art-directed template must scale > 1.0 when fontSizeScale increases, got ${editedTransform.scale}",
                    editedTransform.scale > 1.15f,
                )
                assertTrue(
                    "$templateId art-directed template must translate vertically when yFraction changes, got ${editedTransform.translateY}",
                    abs(editedTransform.translateY) > 100f,
                )
            }

            // (c) ExportOverlayCompositor fallback geometry honors identical fontSizeScale, xFraction, yFraction
            val baseExport = ExportOverlayCompositor.resolveFallbackCaptionGeometry(base, widthPx, heightPx)
            val editedExport = ExportOverlayCompositor.resolveFallbackCaptionGeometry(decoded, widthPx, heightPx)
            assertTrue(
                "$templateId export fallback textSizePx must grow when fontSizeScale increases",
                editedExport.textSizePx > baseExport.textSizePx,
            )
            assertEquals(
                "$templateId export fallback centerX must match xFraction * widthPx",
                decoded.xFraction * widthPx,
                editedExport.centerX,
                0.5f,
            )
            assertEquals(
                "$templateId export fallback centerY must match yFraction * heightPx",
                decoded.yFraction * heightPx,
                editedExport.centerY,
                0.5f,
            )
        }
    }

    @Test
    fun `custom motion pack honors scale and position deltas`() {
        val widthPx = 1080
        val heightPx = 1920
        val defaultPackStyle = CaptionStyle(
            templateId = CaptionTemplateId.MIDNIGHT_RIDE,
            customMotionPackPath = "/tmp/sample-pack/pack.json",
            fontSizeScale = 1.0f,
            xFraction = 0.5f,
            yFraction = 0.50f,
        )
        assertTrue(CaptionCanvasRenderer.usesCanvasScaleAndYTransform(defaultPackStyle))
        assertTrue(CaptionCanvasRenderer.resolveUserTransform(defaultPackStyle, widthPx, heightPx).isIdentity)

        val editedPackStyle = defaultPackStyle.copy(
            fontSizeScale = 1.45f,
            xFraction = 0.30f,
            yFraction = 0.78f,
        )
        val xform = CaptionCanvasRenderer.resolveUserTransform(editedPackStyle, widthPx, heightPx)
        assertFalse(xform.isIdentity)
        assertEquals(1.45f, xform.scale, 0.001f)
        assertEquals(-0.20f * widthPx, xform.translateX, 0.5f)
        assertEquals(0.28f * heightPx, xform.translateY, 0.5f)
    }

    @Test
    fun `legacy caption style json without xFraction deserializes with centered default`() {
        val legacyJson = """{"templateId":"CRIMSON_CUTOUT","fontSizeScale":1.25,"yFraction":0.32}"""
        val decoded = json.decodeFromString(CaptionStyle.serializer(), legacyJson)
        assertEquals(CaptionTemplateId.CRIMSON_CUTOUT, decoded.templateId)
        assertEquals(1.25f, decoded.fontSizeScale, 0.0001f)
        assertEquals(0.5f, decoded.xFraction, 0.0001f)
        assertEquals(0.32f, decoded.yFraction, 0.0001f)
    }

    @Test
    fun `bug4 word space floor remains non-colliding across resized text scales`() {
        val spec = KineticLyricTemplates.specFor(CaptionTemplateId.MIDNIGHT_RIDE)
        val isCondensed = spec.font == KineticFont.CONDENSED_BOLD
        val smallGap = CaptionCanvasRenderer.computeWordSpaceWidthPx(
            measuredSpacePx = 40f * 0.16f,
            textSizePx = 40f,
            textSkewX = spec.textSkewX,
            activePop = spec.activePop,
            isCondensed = isCondensed,
        )
        val largeGap = CaptionCanvasRenderer.computeWordSpaceWidthPx(
            measuredSpacePx = 96f * 0.16f,
            textSizePx = 96f,
            textSkewX = spec.textSkewX,
            activePop = spec.activePop,
            isCondensed = isCondensed,
        )
        assertTrue("Scaled-down word gap ($smallGap) must hold >= 40% of text size", smallGap >= 40f * 0.40f)
        assertTrue("Scaled-up word gap ($largeGap) must hold >= 40% of text size", largeGap >= 96f * 0.40f)
        assertTrue("Word gap must scale monotonically with fontSizeScale", largeGap > smallGap * 2.0f)
    }
}
