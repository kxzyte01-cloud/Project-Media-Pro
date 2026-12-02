package com.projectmediapro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricMetaphorAnalyzerTest {
    @Test fun detectsMotifsAndRespectsOverrides() {
        val match = LyricMetaphorAnalyzer.analyzeLine("the floor collapsing under me")
        assertEquals(LyricMotif.GRAVITY_FALL, match.motif)
        assertTrue(match.confidence > 0f)
        assertEquals(LyricMotif.FIRE_HEAT, LyricMetaphorAnalyzer.analyzeLine("we burn like fire").motif)
        assertEquals(LyricMotif.WATER_RAIN, LyricMetaphorAnalyzer.analyzeLine("drowning in the rain").motif)
        assertEquals(LyricMotif.SKY_FLOAT, LyricMetaphorAnalyzer.analyzeLine("fly into the stars").motif)
        assertEquals(LyricMotif.HEART_PULSE, LyricMetaphorAnalyzer.analyzeLine("feel my heartbeat dance").motif)
        assertEquals(LyricMotif.BREAK_GLITCH, LyricMetaphorAnalyzer.analyzeLine("shattered into static").motif)
        assertEquals(LyricMotif.FADE_GHOST, LyricMetaphorAnalyzer.analyzeLine("fade into the silence").motif)
        assertEquals(LyricMotif.NONE, LyricMetaphorAnalyzer.analyzeLine("fire burn flame", settings = LyricDanceSettings(metaphorFxEnabled = false)).motif)
        val overrideMatch = LyricMetaphorAnalyzer.analyzeLine("la la la", settings = LyricDanceSettings(motifOverrides = mapOf("line-7" to LyricMotif.WATER_RAIN)), lineId = "line-7")
        assertEquals(LyricMotif.WATER_RAIN, overrideMatch.motif)
    }
}
