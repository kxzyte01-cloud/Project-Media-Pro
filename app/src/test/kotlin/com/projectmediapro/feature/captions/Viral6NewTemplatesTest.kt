package com.projectmediapro.feature.captions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class Viral6NewTemplatesTest {

    private val sixNewTemplates = listOf(
        CaptionTemplateId.MONITOR_CONTRAST,
        CaptionTemplateId.POV_CRIMSON_MASK,
        CaptionTemplateId.DARK_AGE_IDE,
        CaptionTemplateId.ACID_WATER_REFLECT,
        CaptionTemplateId.WINE_CREAM_SERIF,
        CaptionTemplateId.MAUVE_ZINE_SPLIT,
    )

    private fun twoLineDocument(templateId: CaptionTemplateId): CaptionDocument {
        val w1 = WordTiming(id = "w1", text = "one", startUs = 1_000_000L, endUs = 1_500_000L)
        val w2 = WordTiming(id = "w2", text = "day", startUs = 1_500_000L, endUs = 2_000_000L)
        val w3 = WordTiming(id = "w3", text = "two", startUs = 3_000_000L, endUs = 4_000_000L)
        val line1 = CaptionLine(id = "l1", words = listOf(w1, w2), startUs = 1_000_000L, endUs = 2_000_000L)
        val line2 = CaptionLine(id = "l2", words = listOf(w3), startUs = 3_000_000L, endUs = 4_000_000L)
        return CaptionDocument(
            projectId = "test-viral-6",
            rawWords = listOf(w1, w2, w3),
            lines = listOf(line1, line2),
            style = CaptionStyle.default().withTemplate(templateId),
        )
    }

    @Test
    fun registryContainsAllTwentyTemplatesAndPreservesLegacyOrderAndOrdinals() {
        assertEquals(20, CaptionTemplateRegistry.all.size)
        val allIds = CaptionTemplateRegistry.all.map { it.id }
        assertEquals(20, allIds.toSet().size)
        for (id in sixNewTemplates) {
            assertTrue("Missing $id in registry", id in allIds)
            assertEquals(id, CaptionTemplateRegistry.byId(id).id)
        }

        val legacyEnumOrdinals = listOf(
            CaptionTemplateId.KARAOKE_HIGHLIGHT,
            CaptionTemplateId.POP_IN,
            CaptionTemplateId.TYPEWRITER,
            CaptionTemplateId.CLEAN_SUBTITLE,
            CaptionTemplateId.KINETIC_GRUNGE,
            CaptionTemplateId.EDITORIAL_SCRATCH,
            CaptionTemplateId.NEON_GLOW_STACK,
            CaptionTemplateId.MUSIC_PLAYER,
            CaptionTemplateId.KINETIC_COLLAGE,
            CaptionTemplateId.KNOCKOUT_MASK,
            CaptionTemplateId.CRIMSON_ZINE,
            CaptionTemplateId.COLD_INVERT,
            CaptionTemplateId.CODE_POEM,
            CaptionTemplateId.BLACKOUT_KINETIC,
        )
        for (index in legacyEnumOrdinals.indices) {
            assertEquals(index, legacyEnumOrdinals[index].ordinal)
        }

        val legacyRegistryOrder = listOf(
            CaptionTemplateId.KARAOKE_HIGHLIGHT,
            CaptionTemplateId.POP_IN,
            CaptionTemplateId.KINETIC_GRUNGE,
            CaptionTemplateId.NEON_GLOW_STACK,
            CaptionTemplateId.EDITORIAL_SCRATCH,
            CaptionTemplateId.MUSIC_PLAYER,
            CaptionTemplateId.KINETIC_COLLAGE,
            CaptionTemplateId.KNOCKOUT_MASK,
            CaptionTemplateId.CRIMSON_ZINE,
            CaptionTemplateId.COLD_INVERT,
            CaptionTemplateId.CODE_POEM,
            CaptionTemplateId.BLACKOUT_KINETIC,
            CaptionTemplateId.TYPEWRITER,
            CaptionTemplateId.CLEAN_SUBTITLE,
        )
        assertEquals(legacyRegistryOrder, allIds.take(14))
    }

    @Test
    fun styleJsonRoundTripPreservesAllSixNewTemplatesAndSchemaVersion() {
        for (templateId in sixNewTemplates) {
            val style = CaptionStyle.default().withTemplate(templateId)
            assertEquals(0.5f, style.position.yFraction, 0.0001f)
            val encoded = style.encodeToJson()
            val decoded = CaptionStyle.decodeFromJsonOrNull(encoded)
            assertNotNull("Failed to decode $templateId", decoded)
            assertEquals(templateId, decoded?.templateId)
            assertEquals(1, CaptionDocument.CURRENT_SCHEMA_VERSION)
        }
    }

    @Test
    fun formatDarkAgeCodeLineMatchesVerifiedExamplesAndEdgeCases() {
        assertEquals(
            "policemen.swearToGod();",
            formatDarkAgeCodeLine(listOf("policemen", "swear", "to", "god")),
        )
        assertEquals(
            "if (you.getOutOfBed()) {",
            formatDarkAgeCodeLine(listOf("if", "you", "get", "out", "of", "bed")),
        )
        assertEquals(
            "my.littleDarkAge();",
            formatDarkAgeCodeLine(listOf("my", "little", "dark", "age")),
        )
        assertEquals(
            "if (you.runAway()) {",
            formatDarkAgeCodeLine(listOf("IF", "You", "Run", "Away")),
        )
        assertEquals(
            "when (you.cry()) {",
            formatDarkAgeCodeLine(listOf("when", "you", "cry")),
        )
        assertEquals("alone();", formatDarkAgeCodeLine(listOf("Alone!")))
        assertEquals("", formatDarkAgeCodeLine(emptyList()))
        assertEquals("", formatDarkAgeCodeLine(listOf("...", "!!!")))
    }

    @Test
    fun lineIndexCyclingAndGapsAreStableAcrossAllSixTemplates() {
        for (templateId in sixNewTemplates) {
            val doc = twoLineDocument(templateId)

            val before = CaptionFrameEvaluator.evaluate(doc, 500_000L)
            assertFalse("$templateId before start should be hidden", before.hasVisibleContent)

            val first = CaptionFrameEvaluator.evaluate(doc, 1_250_000L)
            assertTrue("$templateId line 1 should be visible", first.hasVisibleContent)
            assertEquals(0, first.activeLineIndex)
            assertEquals(1_000_000L, first.lineStartUs)
            assertEquals(2_000_000L, first.lineEndUs)
            assertEquals(250_000L, first.lineElapsedUs)
            assertEquals(0.25f, first.lineProgressFraction, 0.001f)
            assertEquals("TWO", first.nextLineText?.uppercase(Locale.US)?.trim())

            val gap = CaptionFrameEvaluator.evaluate(doc, 2_500_000L)
            assertTrue("$templateId stationary backdrop should persist across gap", gap.hasStationaryBackdrop)
            assertTrue("$templateId gap should hold no active words", gap.words.isEmpty())
            val transparentDoc = doc.copy(style = doc.style.copy(transparentBackground = true))
            val transparentGap = CaptionFrameEvaluator.evaluate(transparentDoc, 2_500_000L)
            assertFalse("$templateId transparent gap should be hidden", transparentGap.hasVisibleContent)

            val second = CaptionFrameEvaluator.evaluate(doc, 3_500_000L)
            assertTrue("$templateId line 2 should be visible", second.hasVisibleContent)
            assertEquals(1, second.activeLineIndex)
            assertEquals("ONE DAY", second.previousLineText?.uppercase(Locale.US)?.trim())
            if (templateId == CaptionTemplateId.DARK_AGE_IDE) {
                assertTrue(second.showCursor)
            }
        }
    }

    @Test
    fun visualEqualityMarksAllSixNewTemplatesAsDynamic() {
        for (templateId in sixNewTemplates) {
            val doc = twoLineDocument(templateId)
            val f1 = CaptionFrameEvaluator.evaluate(doc, 1_200_000L)
            val f2 = CaptionFrameEvaluator.evaluate(doc, 1_233_000L)
            assertFalse(
                "$templateId must redraw every frame for continuous animation",
                CaptionFrameVisualEquality.isVisuallyIdentical(f1, f2),
            )

            val empty1 = CaptionFrameEvaluator.evaluate(doc, 2_400_000L)
            val empty2 = CaptionFrameEvaluator.evaluate(doc, 2_500_000L)
            assertTrue(
                "$templateId consecutive empty frames should be identical",
                CaptionFrameVisualEquality.isVisuallyIdentical(empty1, empty2),
            )
        }
    }
}
