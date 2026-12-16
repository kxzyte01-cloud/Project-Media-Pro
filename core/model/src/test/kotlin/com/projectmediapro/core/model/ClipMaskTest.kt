package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipMaskTest {

    @Test
    fun `empty stack is identity and evaluates to full opacity`() {
        val stack = ClipMaskStack()
        assertTrue(stack.isIdentity)
        assertEquals(1f, ClipMaskEvaluator.evaluateAlpha(stack, 0.2f, 0.8f, 16f / 9f), 0.001f)
    }

    @Test
    fun `circle mask is opaque at center and transparent at outer corner`() {
        val stack = ClipMaskStack(
            layers = listOf(
                ClipMaskLayer(
                    shape = ClipMaskShape.CIRCLE,
                    centerX = 0.5f,
                    centerY = 0.5f,
                    widthFraction = 0.5f,
                    heightFraction = 0.5f,
                    feather = 0.02f,
                ),
            ),
        )
        assertEquals(1f, ClipMaskEvaluator.evaluateAlpha(stack, 0.5f, 0.5f, 1f), 0.01f)
        assertEquals(0f, ClipMaskEvaluator.evaluateAlpha(stack, 0.05f, 0.05f, 1f), 0.01f)
    }

    @Test
    fun `inverted mask flips inside and outside alpha`() {
        val layer = ClipMaskLayer(
            shape = ClipMaskShape.ROUNDED_RECT,
            widthFraction = 0.5f,
            heightFraction = 0.5f,
            feather = 0.01f,
            inverted = true,
        )
        assertEquals(0f, ClipMaskEvaluator.evaluateLayerAlpha(layer, 0.5f, 0.5f, 1f), 0.01f)
        assertEquals(1f, ClipMaskEvaluator.evaluateLayerAlpha(layer, 0.02f, 0.02f, 1f), 0.01f)
    }

    @Test
    fun `linear split mask keeps top half and hides bottom half at 0 degrees`() {
        val layer = ClipMaskLayer(
            shape = ClipMaskShape.LINEAR_SPLIT,
            centerY = 0.5f,
            rotationDegrees = 0f,
            feather = 0.01f,
        )
        assertEquals(1f, ClipMaskEvaluator.evaluateLayerAlpha(layer, 0.5f, 0.2f, 1f), 0.01f)
        assertEquals(0f, ClipMaskEvaluator.evaluateLayerAlpha(layer, 0.5f, 0.8f, 1f), 0.01f)
    }

    @Test
    fun `diamond and heart shapes evaluate cleanly at center and corner`() {
        val diamond = ClipMaskLayer(shape = ClipMaskShape.DIAMOND, widthFraction = 0.5f, heightFraction = 0.5f, feather = 0.01f)
        val heart = ClipMaskLayer(shape = ClipMaskShape.HEART, widthFraction = 0.6f, heightFraction = 0.6f, feather = 0.01f)

        assertEquals(1f, ClipMaskEvaluator.evaluateLayerAlpha(diamond, 0.5f, 0.5f, 1f), 0.01f)
        assertEquals(0f, ClipMaskEvaluator.evaluateLayerAlpha(diamond, 0.05f, 0.05f, 1f), 0.01f)
        assertTrue(ClipMaskEvaluator.evaluateLayerAlpha(heart, 0.5f, 0.5f, 1f) > 0.9f)
        assertEquals(0f, ClipMaskEvaluator.evaluateLayerAlpha(heart, 0.02f, 0.02f, 1f), 0.01f)
    }

    @Test
    fun `union vs intersect combine modes stack multiple masks accurately`() {
        val leftCircle = ClipMaskLayer(shape = ClipMaskShape.CIRCLE, centerX = 0.25f, centerY = 0.5f, widthFraction = 0.3f, heightFraction = 0.3f, feather = 0.01f)
        val rightCircle = ClipMaskLayer(shape = ClipMaskShape.CIRCLE, centerX = 0.75f, centerY = 0.5f, widthFraction = 0.3f, heightFraction = 0.3f, feather = 0.01f)

        val unionStack = ClipMaskStack(listOf(leftCircle, rightCircle), ClipMaskCombineMode.UNION)
        val intersectStack = ClipMaskStack(listOf(leftCircle, rightCircle), ClipMaskCombineMode.INTERSECT)

        assertEquals(1f, ClipMaskEvaluator.evaluateAlpha(unionStack, 0.25f, 0.5f, 1f), 0.01f)
        assertEquals(1f, ClipMaskEvaluator.evaluateAlpha(unionStack, 0.75f, 0.5f, 1f), 0.01f)
        assertEquals(0f, ClipMaskEvaluator.evaluateAlpha(intersectStack, 0.25f, 0.5f, 1f), 0.01f)
    }

    @Test
    fun `sanitized caps stack at 3 layers and guards NaN values`() {
        val raw = ClipMaskStack(
            layers = List(5) {
                ClipMaskLayer(
                    shape = ClipMaskShape.CIRCLE,
                    centerX = Float.NaN,
                    widthFraction = Float.POSITIVE_INFINITY,
                    feather = Float.NEGATIVE_INFINITY,
                )
            },
        ).sanitized()
        assertEquals(ClipMaskStack.MAX_MASKS_PER_CLIP, raw.layers.size)
        assertEquals(0.5f, raw.layers.first().centerX, 0.001f)
        assertEquals(0.65f, raw.layers.first().widthFraction, 0.001f)
        assertEquals(0.04f, raw.layers.first().feather, 0.001f)
    }

    @Test
    fun `ClipTransformEngine setMask updates video and overlay clips and clears identity`() {
        val clip = Clip(id = "v1", mediaUri = "v.mp4", startTimeMs = 0L, durationMs = 2_000L)
        val project = Project(
            id = "p1",
            title = "Mask Test",
            tracks = listOf(Track(id = "tv", type = TrackType.VIDEO, clips = listOf(clip))),
        )
        val mask = ClipMaskStack(layers = listOf(ClipMaskLayer(shape = ClipMaskShape.CIRCLE)))
        val updated = ClipTransformEngine.setMask(project, "v1", mask)
        val saved = updated.tracks.first().clips.first().mask
        assertFalse(saved == null)
        assertEquals(ClipMaskShape.CIRCLE, saved?.layers?.first()?.shape)

        val cleared = ClipTransformEngine.setMask(updated, "v1", ClipMaskStack())
        assertNull(cleared.tracks.first().clips.first().mask)
    }
}
