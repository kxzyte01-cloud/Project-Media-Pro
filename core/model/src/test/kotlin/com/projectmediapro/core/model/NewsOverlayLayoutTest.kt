package com.projectmediapro.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewsOverlayLayoutTest {
    private fun item(template: NewsTemplateId, start: Long = 0L, duration: Long = 6_000L) =
        NewsOverlayItem(id = "n1", templateId = template, headline = "HEADLINE", startTimeMs = start, durationMs = duration)

    @Test fun animationAndSuppressionWork() {
        val overlay = item(NewsTemplateId.BREAKING_DESK_16_9)
        assertTrue(NewsOverlayLayout.evaluateAnimation(overlay, 1_000L).visible)
        assertFalse(NewsOverlayLayout.evaluateAnimation(overlay, -1L).visible)
        assertTrue(NewsOverlayLayout.shouldSuppressOverlay(item(NewsTemplateId.DATA_TICKER_DESK), isPortrait = true, captionsActive = true))
        assertFalse(NewsOverlayLayout.shouldSuppressOverlay(item(NewsTemplateId.DATA_TICKER_DESK), isPortrait = false, captionsActive = true))
        val anim = NewsOverlayLayout.evaluateAnimation(item(NewsTemplateId.SPEAKER_LOWER_THIRD), 3_000L)
        assertTrue(anim.visible)
        assertTrue(anim.isStaticHold)
    }
}
