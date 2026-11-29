package com.projectmediapro.app.qa

import com.projectmediapro.feature.captions.CaptionFrameEvaluator
import com.projectmediapro.feature.captions.CaptionTemplateId
import com.projectmediapro.feature.captions.CaptionTemplateRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QaLabLogicTest {

    @Test
    fun buildDemoCaptionDocumentSupportsAllTwentyTemplatesAndEvaluatesCleanly() {
        for (template in CaptionTemplateRegistry.all) {
            val doc = QaLabDefaults.buildDemoCaptionDocument(
                projectId = "qa_test",
                templateId = template.id,
                transparentBackground = true,
                fontScale = 1.15f,
            )
            assertEquals(4, doc.lines.size)
            assertEquals(template.id, doc.style.templateId)
            assertTrue(doc.style.transparentBackground)
            assertEquals(1.15f, doc.style.fontSizeScale, 0.001f)

            val frame = CaptionFrameEvaluator.evaluate(doc, 1_000_000L)
            assertTrue("Expected visible frame for ${template.id}", frame.hasVisibleContent)
            assertEquals(0, frame.activeLineIndex)
        }
    }

    @Test
    fun defaultChecklistHasUniqueIdsAndNonEmptyTitles() {
        val items = QaLabDefaults.defaultChecklist()
        assertTrue(items.size >= 8)
        assertEquals(items.size, items.map { it.id }.toSet().size)
        for (item in items) {
            assertTrue(item.title.isNotBlank())
            assertTrue(item.category.isNotBlank())
            assertEquals(QaFeatureStatus.UNTESTED, item.status)
        }
    }

    @Test
    fun formatFeedbackReportIncludesCountsStatusesAndNotes() {
        val items = QaLabDefaults.defaultChecklist().mapIndexed { index, item ->
            when (index) {
                0 -> item.copy(status = QaFeatureStatus.PASS, note = "Looks crisp")
                1 -> item.copy(status = QaFeatureStatus.NEEDS_FIX, note = "Glow slightly dim")
                else -> item
            }
        }
        val report = QaLabDefaults.formatFeedbackReport(
            appVersion = "1.0.0",
            items = items,
            activeTemplate = CaptionTemplateId.ACID_WATER_REFLECT,
            transparentBg = false,
        )
        assertTrue(report.contains("1 Pass, 1 Issue"))
        assertTrue(report.contains("[PASS]"))
        assertTrue(report.contains("Looks crisp"))
        assertTrue(report.contains("[ISSUE]"))
        assertTrue(report.contains("Glow slightly dim"))
        assertTrue(report.contains("ACID_WATER_REFLECT"))
    }

    @Test
    fun formatTimecodeFormatsMinutesSecondsAndCentiseconds() {
        assertEquals("00:00.00", QaLabDefaults.formatTimecode(0L))
        assertEquals("00:03.25", QaLabDefaults.formatTimecode(3_250_000L))
        assertEquals("00:12.00", QaLabDefaults.formatTimecode(12_000_000L))
    }
}
