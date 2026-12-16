package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipAnimationTest {

    @Test
    fun `default config is identity and evaluates to identity transform`() {
        val config = ClipAnimationConfig()
        assertTrue(config.isIdentity)
        val tf = ClipAnimationEvaluator.evaluate(config, positionInClipMs = 500L, clipDurationMs = 3_000L)
        assertTrue(tf.isIdentity)
    }

    @Test
    fun `fade in and fade out animate opacity at clip boundaries`() {
        val config = ClipAnimationConfig(
            inPreset = ClipInAnimation.FADE_IN,
            inDurationMs = 500L,
            outPreset = ClipOutAnimation.FADE_OUT,
            outDurationMs = 500L,
        )
        val atStart = ClipAnimationEvaluator.evaluate(config, positionInClipMs = 0L, clipDurationMs = 3_000L)
        val atMid = ClipAnimationEvaluator.evaluate(config, positionInClipMs = 1_500L, clipDurationMs = 3_000L)
        val atEnd = ClipAnimationEvaluator.evaluate(config, positionInClipMs = 3_000L, clipDurationMs = 3_000L)

        assertEquals(0f, atStart.opacity, 0.01f)
        assertEquals(1f, atMid.opacity, 0.01f)
        assertEquals(0f, atEnd.opacity, 0.01f)
    }

    @Test
    fun `in and out durations clamp proportionally when combined duration exceeds clip duration`() {
        val config = ClipAnimationConfig(
            inPreset = ClipInAnimation.SLIDE_UP,
            inDurationMs = 1_500L,
            outPreset = ClipOutAnimation.SLIDE_DOWN,
            outDurationMs = 1_500L,
        ).sanitized(maxClipDurationMs = 1_000L)

        assertTrue(config.inDurationMs + config.outDurationMs <= 1_000L)
        assertEquals(500L, config.inDurationMs)
        assertEquals(500L, config.outDurationMs)
    }

    @Test
    fun `sanitized guards NaN and infinite loop parameters`() {
        val config = ClipAnimationConfig(
            loopPreset = ClipLoopAnimation.PULSE,
            loopSpeed = Float.NaN,
            loopIntensity = Float.POSITIVE_INFINITY,
        ).sanitized(maxClipDurationMs = 2_000L)

        assertEquals(ClipAnimationConfig.DEFAULT_LOOP_SPEED, config.loopSpeed, 0.001f)
        assertEquals(ClipAnimationConfig.DEFAULT_LOOP_INTENSITY, config.loopIntensity, 0.001f)
    }

    @Test
    fun `ken burns loop zooms smoothly across clip duration`() {
        val config = ClipAnimationConfig(
            loopPreset = ClipLoopAnimation.KEN_BURNS,
            loopIntensity = 1.0f,
        )
        val start = ClipAnimationEvaluator.evaluate(config, positionInClipMs = 0L, clipDurationMs = 4_000L)
        val mid = ClipAnimationEvaluator.evaluate(config, positionInClipMs = 2_000L, clipDurationMs = 4_000L)
        val end = ClipAnimationEvaluator.evaluate(config, positionInClipMs = 4_000L, clipDurationMs = 4_000L)

        assertEquals(1.0f, start.scale, 0.01f)
        assertTrue(mid.scale > start.scale)
        assertTrue(end.scale > mid.scale)
    }

    @Test
    fun `toVideoTransitionTransform negates Y axis for GLES UV parity`() {
        val slideUp = ClipAnimationEvaluator.evaluate(
            ClipAnimationConfig(inPreset = ClipInAnimation.SLIDE_UP, inDurationMs = 500L),
            positionInClipMs = 0L,
            clipDurationMs = 2_000L,
        )
        assertTrue(slideUp.translationYFraction > 0.1f)
        val videoTf = ClipAnimationEvaluator.toVideoTransitionTransform(slideUp)
        assertTrue(videoTf.translationYFraction < -0.1f)
        assertFalse(videoTf.mirrorEdges)
    }

    @Test
    fun `1ms clip with both in and out animations does not crash`() {
        val config = ClipAnimationConfig(
            inPreset = ClipInAnimation.FADE_IN,
            inDurationMs = 500L,
            outPreset = ClipOutAnimation.FADE_OUT,
            outDurationMs = 500L,
        )
        val safe = config.sanitized(maxClipDurationMs = 1L)
        assertEquals(1L, safe.inDurationMs)
        assertEquals(1L, safe.outDurationMs)
        val tf = ClipAnimationEvaluator.evaluate(config, positionInClipMs = 0L, clipDurationMs = 1L)
        assertTrue(tf.scale.isFinite())
    }

    @Test
    fun `toVideoTransitionTransform preserves rotationDegrees for swing and sway`() {
        val swing = ClipAnimationEvaluator.evaluate(
            ClipAnimationConfig(inPreset = ClipInAnimation.SWING_IN, inDurationMs = 600L),
            positionInClipMs = 0L,
            clipDurationMs = 2_000L,
        )
        val videoTf = ClipAnimationEvaluator.toVideoTransitionTransform(swing)
        assertTrue(kotlin.math.abs(videoTf.rotationDegrees) > 5f)
    }

    @Test
    fun `ClipTransformEngine setAnimation supports video, overlay, and text clips`() {
        val videoClip = Clip(id = "v1", mediaUri = "v.mp4", startTimeMs = 0L, durationMs = 2_000L)
        val textClip = Clip(id = "t1", mediaUri = "", startTimeMs = 0L, durationMs = 2_000L, textContent = "Hi")
        val project = Project(
            id = "p1",
            title = "Anim Test",
            tracks = listOf(
                Track(id = "tv", type = TrackType.VIDEO, clips = listOf(videoClip)),
                Track(id = "tt", type = TrackType.TEXT, clips = listOf(textClip)),
            ),
        )
        val anim = ClipAnimationConfig(inPreset = ClipInAnimation.POP_IN, loopPreset = ClipLoopAnimation.FLOAT)
        val updated = ClipTransformEngine.setAnimation(
            ClipTransformEngine.setAnimation(project, "v1", anim),
            "t1",
            anim,
        )
        val v1 = updated.tracks.first { it.type == TrackType.VIDEO }.clips.first()
        val t1 = updated.tracks.first { it.type == TrackType.TEXT }.clips.first()
        assertFalse(v1.animation == null)
        assertEquals(ClipInAnimation.POP_IN, v1.animation?.inPreset)
        assertEquals(ClipLoopAnimation.FLOAT, t1.animation?.loopPreset)

        val cleared = ClipTransformEngine.setAnimation(updated, "v1", ClipAnimationConfig())
        assertNull(cleared.tracks.first { it.type == TrackType.VIDEO }.clips.first().animation)
    }
}
