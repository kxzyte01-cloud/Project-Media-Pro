package com.projectmediapro.feature.captions

import kotlin.math.max
import kotlin.math.roundToInt

data class LyricsPacingPreset(
    val id: String,
    val maxWordsPerLine: Int,
    val maxLineDurationUs: Long,
    val maxGapUs: Long
)

object LyricsPresetRegistry {
    const val SPEECH_ID = "speech"
    const val MUSIC_FAST_ID = "music_fast"
    const val MUSIC_SLOW_ID = "music_slow"

    private val speech = LyricsPacingPreset(
        id = SPEECH_ID,
        maxWordsPerLine = 6,
        maxLineDurationUs = 3_500_000L,
        maxGapUs = 700_000L
    )
    private val musicFast = LyricsPacingPreset(
        id = MUSIC_FAST_ID,
        maxWordsPerLine = 3,
        maxLineDurationUs = 1_800_000L,
        maxGapUs = 400_000L
    )
    private val musicSlow = LyricsPacingPreset(
        id = MUSIC_SLOW_ID,
        maxWordsPerLine = 8,
        maxLineDurationUs = 5_200_000L,
        maxGapUs = 1_300_000L
    )


    fun byId(id: String): LyricsPacingPreset = when (id) {
        MUSIC_FAST_ID -> musicFast
        MUSIC_SLOW_ID -> musicSlow
        else -> speech
    }

    fun forTemplate(templateId: CaptionTemplateId): LyricsPacingPreset = when (templateId) {
        CaptionTemplateId.MIDNIGHT_RIDE,
        CaptionTemplateId.CHROME_VELOCITY,
        CaptionTemplateId.KINETIC_POP,
        CaptionTemplateId.STREET_BOLD,
        CaptionTemplateId.GLITCH_SYNC,
        CaptionTemplateId.STACKED_IMPACT,
        CaptionTemplateId.WAVE_DANCE,
        CaptionTemplateId.NEON_PULSE,
        CaptionTemplateId.CRIMSON_CUTOUT,
        CaptionTemplateId.EDITORIAL_COLLAGE,
        CaptionTemplateId.GRUNGE_FLASH,
        CaptionTemplateId.RGB_MONITOR,
        CaptionTemplateId.SPLIT_FLAP_BOARD,
        CaptionTemplateId.RISOGRAPH_OVERPRINT,
        CaptionTemplateId.TRANSIT_LED_STRIP,
        CaptionTemplateId.CLOCKWORK_GEAR_3D -> musicFast
        CaptionTemplateId.EDITORIAL_SERIF,
        CaptionTemplateId.CINEMA_ANAMORPHIC,
        CaptionTemplateId.VELVET_GLOW,
        CaptionTemplateId.ANALOG_TAPE,
        CaptionTemplateId.WHISPER_SOFT,
        CaptionTemplateId.CODE_IDE_SPOTLIGHT,
        CaptionTemplateId.CODE_IDE_MULTIPLAYER,
        CaptionTemplateId.CODE_IDE_MACRO,
        CaptionTemplateId.CODE_IDE_BRIDGE,
        CaptionTemplateId.MISTY_WORD_STACK,
        CaptionTemplateId.MATTE_WINDOW,
        CaptionTemplateId.CRIMSON_DOME_RAIN,
        CaptionTemplateId.DRAFTING_BLUEPRINT,
        CaptionTemplateId.CASSETTE_JCARD,
        CaptionTemplateId.SING_SCROLL,
        CaptionTemplateId.VINYL_TURNTABLE_3D,
        CaptionTemplateId.CHROME_MONOLITH_3D,
        CaptionTemplateId.REFRACT_GLASS_LYRIC,
        CaptionTemplateId.PULSE_WAVE_LYRIC,
        CaptionTemplateId.SHUTTER_DRAG_SERIF -> musicSlow
        else -> speech
    }

    fun resolvePreset(style: CaptionStyle): LyricsPacingPreset {
        val overrideId = style.pacingPresetId
        return if (overrideId.isNullOrBlank()) forTemplate(style.templateId) else byId(overrideId)
    }

    fun resolveMode(style: CaptionStyle): LyricsPacingMode =
        LyricsPacingMode.fromId(resolvePreset(style).id)
}

object LyricsPacingEngine {

    fun buildLines(words: List<CaptionWord>, preset: LyricsPacingPreset): List<CaptionLine> {
        val clean = words
            .filter { it.text.isNotBlank() }
            .map { it.copy(text = it.text.trim(), endUs = max(it.endUs, it.startUs)) }
            .sortedBy { it.startUs }
        if (clean.isEmpty()) return emptyList()

        val maxWords = preset.maxWordsPerLine.coerceAtLeast(1)
        val lines = ArrayList<CaptionLine>()
        val current = ArrayList<CaptionWord>()
        for (word in clean) {
            if (current.isNotEmpty() && shouldBreak(current, word, preset, maxWords)) {
                lines.add(toLine(current))
                current.clear()
            }
            current.add(word)
        }
        if (current.isNotEmpty()) {
            lines.add(toLine(current))
        }
        return lines
    }

    fun buildLines(words: List<CaptionWord>, style: CaptionStyle): List<CaptionLine> {
        val base = LyricsPresetRegistry.resolvePreset(style)
        val scale = if (style.fontSizeScale.isFinite()) style.fontSizeScale.coerceIn(0.6f, 2.0f) else 1f
        val scaledMaxWords = (base.maxWordsPerLine / scale).roundToInt().coerceIn(1, 12)
        return buildLines(words, base.copy(maxWordsPerLine = scaledMaxWords))
    }

    private fun shouldBreak(
        current: List<CaptionWord>,
        next: CaptionWord,
        preset: LyricsPacingPreset,
        maxWords: Int
    ): Boolean {
        val first = current[0]
        val last = current[current.size - 1]
        if (current.size >= maxWords) return true
        if (next.startUs - last.endUs > preset.maxGapUs) return true
        if (next.endUs - first.startUs > preset.maxLineDurationUs) return true
        if (current.size >= 2 && endsSentence(last.text)) return true
        return false
    }

    private fun endsSentence(text: String): Boolean {
        if (text.isEmpty()) return false
        val last = text[text.length - 1]
        return last == '.' || last == '!' || last == '?' || last == '\u2026'
    }

    private fun toLine(words: List<CaptionWord>): CaptionLine {
        val copy = words.toList()
        return CaptionLine(
            text = copy.joinToString(" ") { it.text },
            startTimeUs = copy[0].startUs,
            endTimeUs = copy[copy.size - 1].endUs,
            words = copy
        )
    }
}

data class VoicedSegmentUs(val startUs: Long, val endUs: Long)

data class AlignedScript(val words: List<CaptionWord>, val lines: List<CaptionLine>)

object ScriptAligner {

    // Distributes script tokens across voiced segments proportionally to syllable weight.
    // Each word stays inside exactly one segment so words never straddle a silent gap.
    fun align(tokens: List<String>, segments: List<VoicedSegmentUs>): List<CaptionWord> {
        val usable = segments.filter { it.endUs > it.startUs }.sortedBy { it.startUs }
        if (tokens.isEmpty() || usable.isEmpty()) return emptyList()

        val weights = DoubleArray(tokens.size) { CaptionWordTiming.syllableWeight(tokens[it]).toDouble() }
        val totalWeight = weights.sum()

        val cumulativeEnd = LongArray(usable.size)
        var running = 0L
        for (k in usable.indices) {
            running += usable[k].endUs - usable[k].startUs
            cumulativeEnd[k] = running
        }
        val totalDuration = running.toDouble()

        val segmentOfToken = IntArray(tokens.size)
        var weightBefore = 0.0
        var segment = 0
        for (i in tokens.indices) {
            val midpoint = (weightBefore + weights[i] / 2.0) / totalWeight * totalDuration
            while (segment < usable.lastIndex && midpoint > cumulativeEnd[segment]) {
                segment++
            }
            segmentOfToken[i] = segment
            weightBefore += weights[i]
        }

        val out = ArrayList<CaptionWord>(tokens.size)
        var i = 0
        while (i < tokens.size) {
            var j = i
            while (j + 1 < tokens.size && segmentOfToken[j + 1] == segmentOfToken[i]) {
                j++
            }
            val target = usable[segmentOfToken[i]]
            out.addAll(CaptionWordTiming.interpolate(tokens.subList(i, j + 1), target.startUs, target.endUs, i))
            i = j + 1
        }
        return out
    }

    // Script line breaks (e.g. pasted lyrics) are honored as hard line boundaries;
    // a single-line script is paced by the style's preset instead.
    fun alignToLines(script: String, segments: List<VoicedSegmentUs>, style: CaptionStyle): AlignedScript {
        val scriptLines = script
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map { CaptionWordTiming.splitWords(it) }
            .filter { it.isNotEmpty() }
        val flat = scriptLines.flatten()
        if (flat.isEmpty()) return AlignedScript(emptyList(), emptyList())

        val words = align(flat, segments)
        if (words.isEmpty()) return AlignedScript(emptyList(), emptyList())

        val lines = ArrayList<CaptionLine>()
        if (scriptLines.size <= 1) {
            lines.addAll(LyricsPacingEngine.buildLines(words, style))
        } else {
            var cursor = 0
            for (scriptLine in scriptLines) {
                val end = (cursor + scriptLine.size).coerceAtMost(words.size)
                if (cursor < end) {
                    lines.addAll(LyricsPacingEngine.buildLines(words.subList(cursor, end).toList(), style))
                }
                cursor = end
            }
        }
        return AlignedScript(words = words, lines = lines)
    }
}
