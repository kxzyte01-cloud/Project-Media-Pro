package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewsOverlayLayoutTest {
    private fun item(template: NewsTemplateId, start: Long = 0L, duration: Long = 6_000L) =
        NewsOverlayItem(id = "n1", templateId = template, headline = "HEADLINE", startTimeMs = start, durationMs = duration)

    @Test fun animationBandsAndCaptionSafeYWork() {
        val overlay = item(NewsTemplateId.BREAKING_DESK_16_9)
        assertTrue(NewsOverlayLayout.evaluateAnimation(overlay, 1_000L).visible)
        assertFalse(NewsOverlayLayout.evaluateAnimation(overlay, -1L).visible)
        val resolved = NewsOverlayLayout.resolveCaptionSafeYFraction(0.85f, listOf(OccupiedBand(0.67f, 0.95f)))
        assertTrue(resolved < 0.67f)
        assertTrue(NewsOverlayLayout.shouldSuppressOverlay(item(NewsTemplateId.DATA_TICKER_DESK), isPortrait = true, captionsActive = true))
        val anim = NewsOverlayLayout.evaluateAnimation(item(NewsTemplateId.SPEAKER_LOWER_THIRD), 3_000L)
        assertEquals(NewsOverlayLayout.STATIC_HOLD_BUCKET, NewsOverlayLayout.quantizedFrameBucket(item(NewsTemplateId.SPEAKER_LOWER_THIRD), 3_000L, anim))
    }
}
