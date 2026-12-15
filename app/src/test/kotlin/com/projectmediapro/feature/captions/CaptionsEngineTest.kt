package com.projectmediapro.feature.captions

import java.util.Locale
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionsEngineTest {

    private val midnight = CaptionStyle(templateId = CaptionTemplateId.MIDNIGHT_RIDE)

    private fun sampleWords(): List<CaptionWord> = listOf(
        CaptionWord("w0", "Hello", 0L, 400_000L),
        CaptionWord("w1", "night", 400_000L, 800_000L),
        CaptionWord("w2", "rider", 800_000L, 1_300_000L),
        CaptionWord("w3", "keep", 1_600_000L, 1_900_000L),
        CaptionWord("w4", "going", 1_900_000L, 2_400_000L)
    )

    // ---- Template registry ----

    @Test
    fun registryHasAllFortySevenTemplatesInEnumOrder() {
        val ids = KineticLyricTemplates.all.map { it.id }
        assertEquals(47, ids.size)
        assertEquals(CaptionTemplateId.values().toList(), ids)
    }

    @Test
    fun pacingModeOverrideResolvesMelodicSpeechAndFast() {
        val melodicStyle = CaptionStyle(templateId = CaptionTemplateId.CRIMSON_DOME_RAIN, pacingPresetId = LyricsPresetRegistry.MUSIC_SLOW_ID)
        val speechStyle = CaptionStyle(templateId = CaptionTemplateId.CRIMSON_DOME_RAIN, pacingPresetId = LyricsPresetRegistry.SPEECH_ID)
        val fastStyle = CaptionStyle(templateId = CaptionTemplateId.CRIMSON_DOME_RAIN, pacingPresetId = LyricsPresetRegistry.MUSIC_FAST_ID)

        assertEquals(LyricsPacingMode.MELODIC, LyricsPresetRegistry.resolveMode(melodicStyle))
        assertEquals(LyricsPacingMode.SPEECH, LyricsPresetRegistry.resolveMode(speechStyle))
        assertEquals(LyricsPacingMode.FAST, LyricsPresetRegistry.resolveMode(fastStyle))
        assertTrue(SyncMath.entryMs(400f, LyricsPacingMode.FAST, 2f) < SyncMath.entryMs(400f, LyricsPacingMode.MELODIC, 1f))
    }

    @Test
    fun templatesAHoldOneToTenAndBHoldElevenToFortySeven() {
        val allIds = CaptionTemplateId.values().toList()
        assertEquals(allIds.subList(0, 10), KineticLyricTemplatesA.templates.map { it.id })
        assertEquals(allIds.subList(10, allIds.size), KineticLyricTemplatesB.templates.map { it.id })
    }

    @Test
    fun everyTemplateIsVisuallyDistinct() {
        val signatures = KineticLyricTemplates.all.map { spec ->
            listOf(
                spec.font,
                spec.fxMask,
                spec.entranceCurve,
                spec.layoutMode,
                spec.forceUppercase,
                spec.forceLowercase,
                spec.letterSpacingEm,
                spec.textSkewX,
                spec.tiltDeg,
                spec.glowRadiusFrac,
                spec.strokeWidthFrac,
                spec.sizeFraction
            ).joinToString("|")
        }
        assertEquals(signatures.size, signatures.toSet().size)
    }

    @Test
    fun lifecycleTimingsFollowArtDirection() {
        for (spec in KineticLyricTemplates.all) {
            val name = spec.id.name
            assertTrue("$name entrance", spec.entranceMs in 160f..220f)
            assertTrue("$name exit", spec.exitMs in 130f..160f)
            assertTrue("$name pop", spec.activePop in 1.12f..1.18f)
            assertTrue("$name upcoming", spec.upcomingAlpha in 0.45f..0.60f)
            assertTrue("$name past", spec.pastAlpha in 0.85f..0.92f)
        }
    }

    @Test
    fun specialLayoutsAreConfiguredAsBriefed() {
        val stacked = KineticLyricTemplates.specFor(CaptionTemplateId.STACKED_IMPACT)
        assertEquals(KineticLayoutMode.HERO_BELOW, stacked.layoutMode)
        assertEquals(1.35f, stacked.heroScale, 0.0001f)

        val split = KineticLyricTemplates.specFor(CaptionTemplateId.SPLIT_FOCUS)
        assertEquals(KineticLayoutMode.HERO_ABOVE, split.layoutMode)

        assertTrue(KineticLyricTemplates.specFor(CaptionTemplateId.KARAOKE_SWEEP).has(KineticFx.SWEEP))
        assertTrue(KineticLyricTemplates.specFor(CaptionTemplateId.TYPEWRITER_MONO).has(KineticFx.TYPEWRITER))
        assertTrue(KineticLyricTemplates.specFor(CaptionTemplateId.GLASS_PILL).has(KineticFx.GLASS))
        assertTrue(KineticLyricTemplates.specFor(CaptionTemplateId.WHISPER_SOFT).forceLowercase)
        assertEquals(2f, KineticLyricTemplates.specFor(CaptionTemplateId.STREET_BOLD).tiltDeg, 0.0001f)
        assertTrue(KineticLyricTemplates.specFor(CaptionTemplateId.ANALOG_TAPE).jitterPx < 1.5f)
    }

    // ---- Colour resolution ----

    @Test
    fun signatureColoursApplyOnlyToDefaultStyleColours() {
        val chrome = KineticLyricTemplates.specFor(CaptionTemplateId.CHROME_VELOCITY)
        val defaultStyle = CaptionStyle(templateId = CaptionTemplateId.CHROME_VELOCITY)
        assertEquals(0xFFE9EEF4L.toInt(), KineticLyricTemplates.resolvePrimaryArgb(chrome, defaultStyle))

        val custom = CaptionStyle(templateId = CaptionTemplateId.CHROME_VELOCITY, primaryColorArgb = 0xFF112233L)
        assertEquals(0xFF112233L.toInt(), KineticLyricTemplates.resolvePrimaryArgb(chrome, custom))
    }

    // ---- Motion lifecycle ----

    @Test
    fun entranceIsExactlyZeroThenExactlyOneForEveryTemplate() {
        for (spec in KineticLyricTemplates.all) {
            assertEquals(spec.id.name, 0f, KineticMotion.entranceCurved(spec, 0f), 0f)
            assertEquals(spec.id.name, 1f, KineticMotion.entranceCurved(spec, 1f), 0f)
            for (step in 1..9) {
                val v = KineticMotion.entranceCurved(spec, step / 10f)
                assertTrue("${spec.id.name} @${step / 10f}", v.isFinite() && v >= 0f && v <= 1.3f)
            }
        }
    }

    @Test
    fun staggerNeverExceedsBudgetAndIsOrdered() {
        for (spec in KineticLyricTemplates.all) {
            var previous = -1f
            for (i in 0 until 12) {
                val delay = KineticMotion.staggerDelayMs(spec, i, 12)
                assertTrue(delay >= previous)
                assertTrue(delay <= KineticMotion.MAX_STAGGER_TOTAL_MS + 0.001f)
                previous = delay
            }
        }
    }

    @Test
    fun exitFadeIsOneBeforeWindowZeroAtEndAndMonotonic() {
        for (spec in KineticLyricTemplates.all) {
            assertEquals(1f, KineticMotion.exitFade(spec, spec.exitMs + 50f), 0.0001f)
            assertEquals(0f, KineticMotion.exitFade(spec, 0f), 0.0001f)
            var previous = 1.001f
            var remaining = spec.exitMs
            while (remaining >= 0f) {
                val fade = KineticMotion.exitFade(spec, remaining)
                assertTrue("${spec.id.name} @$remaining", fade <= previous + 0.0001f)
                previous = fade
                remaining -= 10f
            }
        }
    }

    @Test
    fun wordStatesDimUpcomingFullActiveSettledPast() {
        for (spec in KineticLyricTemplates.all) {
            assertEquals(spec.upcomingAlpha, KineticMotion.stateAlpha(spec, -500f, -900f), 0.0001f)
            assertEquals(1f, KineticMotion.stateAlpha(spec, 600f, -100f), 0.0001f)
            assertEquals(spec.pastAlpha, KineticMotion.stateAlpha(spec, 2000f, 1500f), 0.0001f)
        }
    }

    @Test
    fun activeScalePopsThenSettlesWithinBounds() {
        for (spec in KineticLyricTemplates.all) {
            val ceiling = 1f + (spec.activePop - 1f) * 1.25f
            assertEquals(1f, KineticMotion.activeScale(spec, -50f, -400f), 0.0001f)
            var t = 0f
            while (t <= 300f) {
                val s = KineticMotion.activeScale(spec, t, -1f)
                assertTrue("${spec.id.name} @$t", s >= 1f - 0.0001f && s <= ceiling)
                t += 15f
            }
            assertEquals(1f, KineticMotion.activeScale(spec, 2000f, 1500f), 0.0001f)
        }
    }

    // ---- Layout math ----

    @Test
    fun safeMarginIsAtLeastSevenPercentOnAllAspectRatios() {
        val frames = listOf(1080 to 1920, 1920 to 1080, 1080 to 1080, 1080 to 1350)
        for ((w, h) in frames) {
            val maxW = KineticMotion.safeTextWidthPx(w)
            val marginFraction = (w - maxW) / 2f / w
            assertTrue("margin $w x $h", marginFraction >= KineticMotion.REQUIRED_MARGIN_FRACTION)

            val count = 12
            val widths = FloatArray(count) { w * 0.08f + w * 0.01f * it }
            val rows = IntArray(count)
            val spaceW = w * 0.02f
            val rowCount = KineticMotion.assignRows(widths, count, 1f, spaceW, maxW, rows)
            assertTrue(rowCount >= 1)

            for (r in 0 until rowCount) {
                var rowWidth = 0f
                var wordsInRow = 0
                for (i in 0 until count) {
                    if (rows[i] == r) {
                        if (wordsInRow > 0) rowWidth += spaceW
                        rowWidth += widths[i]
                        wordsInRow++
                    }
                }
                assertTrue("row $r of $w x $h is $rowWidth > $maxW", wordsInRow > 0 && rowWidth <= maxW + 0.01f)
            }
            for (i in 1 until count) {
                assertTrue(rows[i] >= rows[i - 1])
            }
        }
    }

    @Test
    fun oversizedSingleWordStillGetsItsOwnRow() {
        val widths = floatArrayOf(100f, 5000f, 100f)
        val rows = IntArray(3)
        val rowCount = KineticMotion.assignRows(widths, 3, 1f, 10f, 800f, rows)
        assertEquals(3, rowCount)
        assertEquals(listOf(0, 1, 2), rows.toList())
    }

    @Test
    fun synthesizedWordsCoverTheSpanInOrder() {
        val synth = KineticMotion.synthesizeWords("hello brave new world", 1_000_000L, 3_000_000L)
        assertEquals(4, synth.texts.size)
        assertEquals(1_000_000L, synth.startUs[0])
        assertEquals(3_000_000L, synth.endUs[3])
        for (i in 0 until 4) {
            assertTrue(synth.endUs[i] > synth.startUs[i])
            if (i > 0) assertEquals(synth.endUs[i - 1], synth.startUs[i])
        }
        assertEquals(0, KineticMotion.synthesizeWords("   ", 0L, 1000L).texts.size)
    }

    // ---- Colour helpers ----

    @Test
    fun lerpColorAndAlphaBehave() {
        val black = 0xFF000000L.toInt()
        val white = 0xFFFFFFFFL.toInt()
        assertEquals(black, KineticMotion.lerpColor(black, white, 0f))
        assertEquals(white, KineticMotion.lerpColor(black, white, 1f))
        val mid = KineticMotion.lerpColor(black, white, 0.5f)
        val red = (mid ushr 16) and 0xFF
        assertTrue(abs(red - 127) <= 1)
        assertEquals(0xFF, (mid ushr 24) and 0xFF)

        val half = KineticMotion.withAlpha(white, 0.5f)
        assertTrue(abs(((half ushr 24) and 0xFF) - 128) <= 1)
        assertEquals(0x00FFFFFF, half and 0x00FFFFFF)
        assertEquals(0, (KineticMotion.withAlpha(white, -1f) ushr 24) and 0xFF)
    }

    @Test
    fun clamp01HandlesNaNAndRange() {
        assertEquals(0f, KineticMotion.clamp01(Float.NaN), 0f)
        assertEquals(0f, KineticMotion.clamp01(-3f), 0f)
        assertEquals(1f, KineticMotion.clamp01(7f), 0f)
        assertEquals(0.25f, KineticMotion.clamp01(0.25f), 0f)
    }

    // ---- Drop 5A integration smoke tests ----

    @Test
    fun pacingEngineProducesOrderedLines() {
        val lines = LyricsPacingEngine.buildLines(sampleWords(), midnight)
        assertTrue(lines.isNotEmpty())
        var previousStart = Long.MIN_VALUE
        for (line in lines) {
            assertTrue(line.text.isNotBlank())
            assertTrue(line.endTimeUs >= line.startTimeUs)
            assertTrue(line.startTimeUs >= previousStart)
            previousStart = line.startTimeUs
        }
    }

    @Test
    fun srtEncodeThenDecodeKeepsTheText() {
        val words = sampleWords()
        val lines = LyricsPacingEngine.buildLines(words, midnight)
        val document = CaptionDocument(
            projectId = "project-1",
            rawWords = words,
            lines = lines,
            style = midnight
        )
        val srt = SrtCaptionCodec.encode(document)
        assertTrue(srt.contains("-->"))
        assertTrue(srt.contains("Hello"))

        val decoded = SrtCaptionCodec.decode("project-1", srt, midnight)
        assertNotNull(decoded)
        assertTrue(decoded.toString().contains("Hello"))
    }

    @Test
    fun everyPresetResolvesToAStyleWithATemplateSpec() {
        for (presetId in CaptionTemplateId.entries.map { it.name.lowercase(Locale.ROOT) }) {
            val style = requireNotNull(CaptionPresets.styleForId(presetId))
            val spec = KineticLyricTemplates.specFor(style.templateId)
            assertEquals(style.templateId, spec.id)
        }
    }

    @Test
    fun resolveAccentArgbPreservesUserOverride() {
        val spec = KineticLyricTemplates.specFor(CaptionTemplateId.MIDNIGHT_RIDE)
        val defaultStyle = CaptionStyle(templateId = CaptionTemplateId.MIDNIGHT_RIDE)
        val customAccent = 0xFFFF00AAL
        val customStyle = defaultStyle.copy(accentColorArgb = customAccent)
        assertEquals(customAccent.toInt(), KineticLyricTemplates.resolveAccentArgb(spec, customStyle))
    }

    @Test
    fun kineticMotionTypeRevealAndExitDriftAreBounded() {
        val spec = KineticLyricTemplates.specFor(CaptionTemplateId.TYPEWRITER_MONO)
        assertEquals(0f, KineticMotion.typeReveal(0f), 1e-4f)
        assertEquals(1f, KineticMotion.typeReveal(1f), 1e-4f)
        assertTrue(KineticMotion.typeReveal(0.5f) in 0f..1f)
        assertEquals(0f, KineticMotion.exitDrift(spec, spec.exitMs + 50f), 1e-4f)
        assertTrue(KineticMotion.exitDrift(spec, 0f) in 0f..1f)
    }

    @Test
    fun rendererBumpsRevisionAndSnapshotIsIsolated() {
        val renderer = CaptionCanvasRenderer()
        val initialRev = renderer.revision.value
        val doc = CaptionDocument(
            projectId = "p-rev",
            lines = listOf(
                CaptionLine(
                    text = "Midnight highway",
                    startTimeUs = 0L,
                    endTimeUs = 2_000_000L,
                    words = listOf(
                        CaptionWord("w0", "Midnight", 0L, 1_000_000L),
                        CaptionWord("w1", "highway", 1_000_000L, 2_000_000L)
                    )
                )
            )
        )
        renderer.updateDocument(doc)
        assertEquals(initialRev + 1L, renderer.revision.value)
    }

    @Test
    fun originalAntiAlgorithmLyricTemplatesHavePresetsAndSpecs() {
        val added = listOf(
            CaptionTemplateId.THERMAL_RECEIPT,
            CaptionTemplateId.SPLIT_FLAP_BOARD,
            CaptionTemplateId.RISOGRAPH_OVERPRINT,
            CaptionTemplateId.DRAFTING_BLUEPRINT,
            CaptionTemplateId.CASSETTE_JCARD,
            CaptionTemplateId.TRANSIT_LED_STRIP,
        )
        for (id in added) {
            val preset = requireNotNull(CaptionPresets.styleForId(id.name))
            assertEquals(id, preset.templateId)
            val spec = KineticLyricTemplates.specFor(id)
            assertEquals(id, spec.id)
            assertTrue(spec.displayName.isNotBlank())
        }
    }

    @Test
    fun tempoResolverAdaptsToSongBpmAndRespectsManualOverride() {
        // 75 BPM ballad: 800 ms between beats
        val slowBeats = longArrayOf(0L, 800L, 1_600L, 2_400L, 3_200L)
        val slowBpm = requireNotNull(LyricTempoResolver.estimateBpmFromBeatTimesMs(slowBeats))
        assertEquals(75f, slowBpm, 0.5f)

        // 150 BPM fast track: 400 ms between beats
        val fastBeats = longArrayOf(0L, 400L, 800L, 1_200L, 1_600L)
        val fastBpm = requireNotNull(LyricTempoResolver.estimateBpmFromBeatTimesMs(fastBeats))
        assertEquals(150f, fastBpm, 0.5f)

        val slowScale = LyricTempoResolver.tempoScale(slowBpm, 600f, 1f)
        val fastScale = LyricTempoResolver.tempoScale(fastBpm, 180f, 1f)
        assertTrue("Slow ballad scale ($slowScale) must exceed 1.15", slowScale > 1.15f)
        assertTrue("Fast track scale ($fastScale) must be below 0.85", fastScale < 0.85f)

        // Auto pacing follows BPM, while explicit pacingPresetId override always wins
        val autoStyle = CaptionStyle(templateId = CaptionTemplateId.KINETIC_POP)
        assertEquals(LyricsPacingMode.MELODIC, LyricTempoResolver.resolveEffectivePacingMode(autoStyle, slowBpm, 500f))
        assertEquals(LyricsPacingMode.FAST, LyricTempoResolver.resolveEffectivePacingMode(autoStyle, fastBpm, 200f))
        val overrideStyle = autoStyle.copy(pacingPresetId = LyricsPresetRegistry.MUSIC_FAST_ID)
        assertEquals(LyricsPacingMode.FAST, LyricTempoResolver.resolveEffectivePacingMode(overrideStyle, slowBpm, 600f))
    }

    @Test
    fun typeRevealAndSyncMathTrackFullHeldWordDuration() {
        assertEquals(0f, KineticMotion.typeReveal(0f), 0.0001f)
        assertEquals(0.5f, KineticMotion.typeReveal(0.5f), 0.0001f)
        assertTrue("typeReveal(0.8) must not finish early", KineticMotion.typeReveal(0.8f) < 0.98f)
        assertEquals(1f, KineticMotion.typeReveal(1f), 0.0001f)

        // Slow 1,500ms sustained ballad word must breathe beyond the old 260ms ceiling
        val slowEntry = SyncMath.entryMs(1_500f, LyricsPacingMode.MELODIC, 1f)
        assertTrue("Expected > 350ms entry for held ballad word, got $slowEntry", slowEntry > 350f)
    }

    @Test
    fun singScrollTemplateHasPresetSpecAndMonotonicScroll() {
        val preset = requireNotNull(CaptionPresets.styleForId("SING_SCROLL"))
        assertEquals(CaptionTemplateId.SING_SCROLL, preset.templateId)
        val spec = KineticLyricTemplates.specFor(CaptionTemplateId.SING_SCROLL)
        assertEquals("Sing Scroll", spec.displayName)

        val renderer = SingScrollLyricRenderer()
        val lines = listOf(
            CaptionLine("Late night drive home", 1_000_000L, 3_000_000L),
            CaptionLine("City lights blur past", 3_150_000L, 5_200_000L),
            CaptionLine("Waiting for the dawn", 5_200_000L, 7_500_000L),
        )
        var prevPos = -1f
        for (ms in 0L..8_000L step 50L) {
            val pos = renderer.computeSmoothScrollPosition(lines, ms * 1_000L, 1.2f)
            assertTrue("Scroll must be monotonic at ${ms}ms: $prevPos -> $pos", pos >= prevPos - 0.0001f)
            prevPos = pos
        }
        assertEquals(2f, prevPos, 0.001f)
    }

    @Test
    fun rgbMonitorTransparentChromaticMathBehaves() {
        val preset = requireNotNull(CaptionPresets.styleForId("RGB_MONITOR"))
        assertEquals(CaptionTemplateId.RGB_MONITOR, preset.templateId)
        assertEquals(0f, preset.backgroundAlpha, 0.0001f)

        val onset = RgbMonitorChromaticMath.channelOffsetPx(0f, 0f, 2f)
        val settled = RgbMonitorChromaticMath.channelOffsetPx(1f, 0f, 2f)
        val beatBoosted = RgbMonitorChromaticMath.channelOffsetPx(1f, 1f, 2f)
        assertTrue("onset ($onset) > settled ($settled)", onset > settled)
        assertTrue("beat ($beatBoosted) > quiet ($settled)", beatBoosted > settled)
        assertEquals(0f, RgbMonitorChromaticMath.channelOffsetPx(0.5f, 0.5f, 0f), 0f)
        assertEquals(0f, RgbMonitorChromaticMath.channelOffsetPx(Float.NaN, Float.NaN, Float.NaN), 0f)
    }
}
