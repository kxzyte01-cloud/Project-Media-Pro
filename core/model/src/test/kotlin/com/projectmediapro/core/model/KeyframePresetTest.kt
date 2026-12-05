package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyframePresetTest {
    @Test fun allPresetsSanitizeAndRoundTrip() {
        for (preset in KeyframePresetId.entries) {
            val frames = KeyframePresets.build(preset, 0.5f, 0.5f)
            for (frame in frames) assertEquals(frame, frame.sanitized())
        }
        val frames = KeyframePresets.build(KeyframePresetId.KEN_BURNS_ZOOM_IN, 0.5f, 0.5f)
        assertEquals(KeyframePresetId.KEN_BURNS_ZOOM_IN, KeyframePresets.matchingPreset(frames, 0.5f, 0.5f))
        val frame = OverlayKeyframe(timeFraction = 1f, easing = KeyframeEasing.CUBIC_BEZIER, bezierX1 = 0.16f, bezierY1 = 1f, bezierX2 = 0.3f, bezierY2 = 1f)
        assertTrue(KeyframeInterpolator.applyEasing(0.25f, frame) > 0.6f)
    }
}
