package com.projectmediapro.feature.captions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorialAndRefractTemplatesTest {

    @Test
    fun `editorial cadence classifies rapid burst, emphasis, and documentary flow`() {
        val words = listOf(
            CaptionWord("w0", "Watch", 0L, 150_000L),
            CaptionWord("w1", "this", 150_000L, 470_000L),
            CaptionWord("w2", "MOMENT!", 470_000L, 1_100_000L),
        )
        val median = EditorialCadenceMath.medianWordDurationMs(words)
        assertEquals(320L, median)
        assertEquals(SpeechCadenceMode.RAPID_BURST, EditorialCadenceMath.classifyCadence(words[0], median))
        assertEquals(SpeechCadenceMode.DOCUMENTARY_FLOW, EditorialCadenceMath.classifyCadence(words[1], median))
        assertEquals(SpeechCadenceMode.EMPHASIS, EditorialCadenceMath.classifyCadence(words[2], median))
    }

    @Test
    fun `documentary drift scale stays bounded and handles NaN safely`() {
        assertEquals(1.0f, EditorialCadenceMath.documentaryDriftScale(0f), 0.0001f)
        assertEquals(EditorialCadenceMath.MAX_DRIFT_SCALE, EditorialCadenceMath.documentaryDriftScale(1f), 0.0001f)
        assertEquals(1.0f, EditorialCadenceMath.documentaryDriftScale(Float.NaN), 0.0001f)
    }

    @Test
    fun `activeWordIndex handles empty lists and inter-word gaps safely`() {
        assertEquals(-1, EditorialCadenceMath.activeWordIndex(emptyList(), 500L))
        val words = listOf(
            CaptionWord("w0", "First", 100_000L, 200_000L),
            CaptionWord("w1", "Second", 400_000L, 600_000L),
        )
        assertEquals(0, EditorialCadenceMath.activeWordIndex(words, 50_000L))
        assertEquals(0, EditorialCadenceMath.activeWordIndex(words, 300_000L))
        assertEquals(1, EditorialCadenceMath.activeWordIndex(words, 500_000L))
    }

    @Test
    fun `lineEnvelope stays visible when paused at line start or zero-duration cue`() {
        assertTrue(RefractGlassMath.lineEnvelope(0f, 500f) >= 0.25f)
        assertTrue(RefractGlassMath.lineEnvelope(0f, 0f) >= 0.25f)
        assertEquals(0f, RefractGlassMath.lineEnvelope(-10f, 500f), 0.0001f)
        assertEquals(0f, RefractGlassMath.lineEnvelope(100f, -5f), 0.0001f)
        assertEquals(1f, RefractGlassMath.lineEnvelope(300f, 300f), 0.0001f)
    }

    @Test
    fun `refract glass specular sweep is deterministic and bounded`() {
        val a = RefractGlassMath.specularSweepPosition(0L)
        val b = RefractGlassMath.specularSweepPosition(1_400L)
        val c = RefractGlassMath.specularSweepPosition(2_800L)
        assertEquals(a, c, 0.0001f)
        assertTrue(b > a)
        assertTrue(a >= -0.35f && b <= 1.35f)
    }

    @Test
    fun `refract glass lens focus clamps cleanly including inverted bounds and NaN`() {
        val x = RefractGlassMath.lensFocusX(
            wordCenterX = 9999f,
            plaqueLeft = 100f,
            plaqueRight = 500f,
            localMs = 750L,
        )
        assertTrue(x in 100f..500f)

        val inverted = RefractGlassMath.lensFocusX(
            wordCenterX = Float.NaN,
            plaqueLeft = 500f,
            plaqueRight = 100f,
            localMs = 750L,
        )
        assertTrue(inverted in 100f..500f)
    }

    @Test
    fun `new templates are registered in presets, specs, and pacing registry`() {
        val speechStyle = CaptionPresets.styleForId("speech_cadence_essay")
        val glassStyle = CaptionPresets.styleForId("refract_glass_lyric")
        assertEquals(CaptionTemplateId.SPEECH_CADENCE_ESSAY, speechStyle?.templateId)
        assertEquals(CaptionTemplateId.REFRACT_GLASS_LYRIC, glassStyle?.templateId)
        assertEquals(LyricsPresetRegistry.SPEECH_ID, LyricsPresetRegistry.forTemplate(CaptionTemplateId.SPEECH_CADENCE_ESSAY).id)
        assertEquals(LyricsPresetRegistry.MUSIC_SLOW_ID, LyricsPresetRegistry.forTemplate(CaptionTemplateId.REFRACT_GLASS_LYRIC).id)
        assertFalse(EditorialCadenceMath.isWordEmphatic(CaptionWord("w", "hello", 0L, 250_000L), 300L))
    }
}
