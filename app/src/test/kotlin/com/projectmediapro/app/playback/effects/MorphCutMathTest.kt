package com.projectmediapro.app.playback.effects

import com.projectmediapro.core.model.ClipTransition
import com.projectmediapro.core.model.ClipVisualEffects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MorphCutMathTest {

    private fun span(
        id: String,
        startMs: Long,
        durationMs: Long,
        transitionIn: ClipTransition = ClipTransition.NONE,
        fadeInMs: Long = 0L,
        transitionOut: ClipTransition = ClipTransition.NONE,
        fadeOutMs: Long = 0L,
    ): MorphCutClipSpan = MorphCutClipSpan(
        clipId = id,
        startMs = startMs,
        durationMs = durationMs,
        visualEffects = ClipVisualEffects(
            transitionIn = transitionIn,
            fadeInMs = fadeInMs,
            transitionOut = transitionOut,
            fadeOutMs = fadeOutMs,
        ),
    )

    @Test
    fun `sanitized clamps MORPH_CUT duration and keeps grade transform identity`() {
        val fx = ClipVisualEffects(
            transitionIn = ClipTransition.MORPH_CUT,
            fadeInMs = 2_500L,
        ).sanitized(maxClipDurationMs = 4_000L)

        assertTrue(fx.hasFades)
        assertTrue(fx.hasMorphCut)
        assertEquals(ClipVisualEffects.MAX_MORPH_CUT_MS, fx.fadeInMs)
        assertTrue(fx.transitionTransformAt(50L, 4_000L).isIdentity)
    }

    @Test
    fun `buildExportWindows activates from either clipB transitionIn or clipA transitionOut`() {
        val spans = listOf(
            span("a", startMs = 0L, durationMs = 2_000L),
            span("b", startMs = 2_000L, durationMs = 2_000L, transitionIn = ClipTransition.MORPH_CUT, fadeInMs = 180L),
            span("c", startMs = 4_000L, durationMs = 2_000L),
        )
        val windows = MorphCutMath.buildExportWindows(spans)
        assertEquals(1, windows.size)
        assertEquals("a->b", windows[0].junctionKey)
        assertEquals(2_000_000L, windows[0].cutTimeUs)
        assertEquals(180_000L, windows[0].durationUs)

        val outSpans = listOf(
            span("x", startMs = 0L, durationMs = 2_000L, transitionOut = ClipTransition.MORPH_CUT, fadeOutMs = 220L),
            span("y", startMs = 2_000L, durationMs = 2_000L),
        )
        val outWindows = MorphCutMath.buildExportWindows(outSpans)
        assertEquals(1, outWindows.size)
        assertEquals("x->y", outWindows[0].junctionKey)
        assertEquals(220_000L, outWindows[0].durationUs)
    }

    @Test
    fun `short clips clamp morph duration cleanly to half of shortest neighbor`() {
        val spans = listOf(
            span("shortA", startMs = 0L, durationMs = 200L),
            span("shortB", startMs = 200L, durationMs = 3_000L, transitionIn = ClipTransition.MORPH_CUT, fadeInMs = 300L),
        )
        val windows = MorphCutMath.buildExportWindows(spans)
        assertEquals(1, windows.size)
        assertEquals(100_000L, windows[0].durationUs)
    }

    @Test
    fun `evaluateExportAt transitions from pass-through to capture to smoothstep morph to pass-through`() {
        val windows = listOf(
            MorphCutWindow(junctionKey = "a->b", cutTimeUs = 2_000_000L, durationUs = 200_000L),
        )
        assertEquals(MorphCutPhase.PASS_THROUGH, MorphCutMath.evaluateExportAt(1_500_000L, windows).phase)

        val capture = MorphCutMath.evaluateExportAt(1_900_000L, windows)
        assertEquals(MorphCutPhase.CAPTURE_OUTGOING, capture.phase)
        assertEquals("a->b", capture.junctionKey)

        val atCut = MorphCutMath.evaluateExportAt(2_000_000L, windows)
        assertEquals(MorphCutPhase.MORPH, atCut.phase)
        assertEquals(0f, atCut.alpha, 0.0001f)

        val mid = MorphCutMath.evaluateExportAt(2_100_000L, windows)
        assertEquals(MorphCutPhase.MORPH, mid.phase)
        assertEquals(0.5f, mid.alpha, 0.001f)

        assertEquals(MorphCutPhase.PASS_THROUGH, MorphCutMath.evaluateExportAt(2_200_000L, windows).phase)
    }

    @Test
    fun `evaluateLiveAt captures tail of outgoing clip and morphs head of incoming clip`() {
        val spans = listOf(
            span("a", startMs = 0L, durationMs = 2_000L),
            span("b", startMs = 2_000L, durationMs = 2_000L, transitionIn = ClipTransition.MORPH_CUT, fadeInMs = 200L),
        )
        assertEquals(MorphCutPhase.PASS_THROUGH, MorphCutMath.evaluateLiveAt(0, 1_000L, spans).phase)

        val tail = MorphCutMath.evaluateLiveAt(0, 1_850L, spans)
        assertEquals(MorphCutPhase.CAPTURE_OUTGOING, tail.phase)
        assertEquals("a->b", tail.junctionKey)

        val head = MorphCutMath.evaluateLiveAt(1, 100L, spans)
        assertEquals(MorphCutPhase.MORPH, head.phase)
        assertEquals("a->b", head.junctionKey)
        assertEquals(0.5f, head.alpha, 0.001f)

        assertEquals(MorphCutPhase.PASS_THROUGH, MorphCutMath.evaluateLiveAt(1, 200L, spans).phase)
    }

    @Test
    fun `effectiveAudioSeamFadeMs guarantees 45ms micro-seam without shrinking user fades`() {
        assertEquals(0L, MorphCutMath.effectiveAudioSeamFadeMs(0L, hasMorphJunction = false, clipDurationMs = 2_000L))
        assertEquals(MorphCutMath.AUDIO_SEAM_MS, MorphCutMath.effectiveAudioSeamFadeMs(0L, hasMorphJunction = true, clipDurationMs = 2_000L))
        assertEquals(300L, MorphCutMath.effectiveAudioSeamFadeMs(300L, hasMorphJunction = true, clipDurationMs = 2_000L))
        assertEquals(20L, MorphCutMath.effectiveAudioSeamFadeMs(0L, hasMorphJunction = true, clipDurationMs = 40L))
    }

    @Test
    fun `non-morph transitions produce zero export windows`() {
        val spans = listOf(
            span("a", startMs = 0L, durationMs = 2_000L),
            span("b", startMs = 2_000L, durationMs = 2_000L, transitionIn = ClipTransition.FADE_BLACK, fadeInMs = 400L),
        )
        assertTrue(MorphCutMath.buildExportWindows(spans).isEmpty())
        assertFalse(spans[1].visualEffects?.hasMorphCut == true)
    }
}
