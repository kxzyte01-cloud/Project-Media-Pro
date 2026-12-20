package com.projectmediapro.feature.captions

import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToLong
import kotlinx.serialization.Serializable

@Serializable
enum class CaptionTemplateId {
    MIDNIGHT_RIDE,
    CHROME_VELOCITY,
    KINETIC_POP,
    EDITORIAL_SERIF,
    NEON_PULSE,
    KARAOKE_SWEEP,
    CINEMA_ANAMORPHIC,
    MINIMAL_STUDIO,
    STREET_BOLD,
    GLITCH_SYNC,
    TYPEWRITER_MONO,
    VELVET_GLOW,
    HIGHLIGHT_MARKER,
    STACKED_IMPACT,
    ANALOG_TAPE,
    OUTLINE_HOLLOW,
    WAVE_DANCE,
    SPLIT_FOCUS,
    GLASS_PILL,
    WHISPER_SOFT,
    CODE_IDE_SPOTLIGHT,
    CODE_IDE_MULTIPLAYER,
    CODE_IDE_MACRO,
    CODE_IDE_BRIDGE,
    CRIMSON_CUTOUT,
    EDITORIAL_COLLAGE,
    GRUNGE_FLASH,
    MISTY_WORD_STACK,
    RGB_MONITOR,
    MATTE_WINDOW,
    CRIMSON_DOME_RAIN,
    THERMAL_RECEIPT,
    SPLIT_FLAP_BOARD,
    RISOGRAPH_OVERPRINT,
    DRAFTING_BLUEPRINT,
    CASSETTE_JCARD,
    TRANSIT_LED_STRIP,
    SING_SCROLL,
    VINYL_TURNTABLE_3D,
    CHROME_MONOLITH_3D,
    CLOCKWORK_GEAR_3D,
    SPEECH_CADENCE_ESSAY,
    REFRACT_GLASS_LYRIC,
    WIRE_DESK_DISPATCH,
    KINETIC_REDACT_REVEAL,
    CHAPTER_INDEX_CARD,
    PULSE_WAVE_LYRIC,
    SHUTTER_DRAG_SERIF
}

@Serializable
data class CaptionWord(
    val id: String,
    val text: String,
    val startUs: Long,
    val endUs: Long
)

@Serializable
data class CaptionLine(
    val text: String,
    val startTimeUs: Long,
    val endTimeUs: Long,
    val words: List<CaptionWord> = emptyList()
)

@Serializable
data class MotionPackColorOverrides(
    val activeColorArgb: Long? = null,
    val spokenColorArgb: Long? = null,
    val upcomingColorArgb: Long? = null,
    val accentColorArgb: Long? = null,
    val secondaryAccentColorArgb: Long? = null,
    val strokeColorArgb: Long? = null,
    val shadowColorArgb: Long? = null,
) {
    val hasAnyOverride: Boolean
        get() = activeColorArgb != null ||
            spokenColorArgb != null ||
            upcomingColorArgb != null ||
            accentColorArgb != null ||
            secondaryAccentColorArgb != null ||
            strokeColorArgb != null ||
            shadowColorArgb != null
}

@Serializable
data class CaptionStyle(
    val templateId: CaptionTemplateId = CaptionTemplateId.entries.first(),
    val fontSizeScale: Float = 1.0f,
    val primaryColorArgb: Long = 0xFFFFFFFFL,
    val accentColorArgb: Long = 0xFF38BDF8L,
    val backgroundAlpha: Float = 0.0f,
    val xFraction: Float = 0.5f,
    val yFraction: Float = 0.78f,
    val rotationDegrees: Float = 0f,
    val uppercase: Boolean = false,
    val customFontPath: String? = null,
    val customMotionPackPath: String? = null,
    val pacingPresetId: String? = null,
    val motionPackColors: MotionPackColorOverrides? = null,
    val motionPackPhasePresetId: String? = null
) {
    companion object {
        const val DEFAULT_X_FRACTION: Float = 0.5f
        const val DEFAULT_Y_FRACTION: Float = 0.78f
        const val MIN_X_FRACTION: Float = 0.05f
        const val MAX_X_FRACTION: Float = 0.95f
        const val MIN_Y_FRACTION: Float = 0.05f
        const val MAX_Y_FRACTION: Float = 0.95f
        const val MIN_FONT_SIZE_SCALE: Float = 0.5f
        const val MAX_FONT_SIZE_SCALE: Float = 2.2f
    }
}

@Serializable
data class CaptionDocument(
    val projectId: String,
    val rawWords: List<CaptionWord> = emptyList(),
    val lines: List<CaptionLine> = emptyList(),
    val style: CaptionStyle = CaptionStyle(),
    val globalOffsetUs: Long = 0L
)

object CaptionPresets {

    fun styleForId(presetId: String): CaptionStyle? {
        val normalized = presetId.trim().lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
        val template = CaptionTemplateId.entries.firstOrNull { it.name.lowercase(Locale.ROOT) == normalized }
            ?: return null
        return styleFor(template)
    }

    fun defaultStyleFor(id: CaptionTemplateId): CaptionStyle = styleFor(id)

    private fun styleFor(id: CaptionTemplateId): CaptionStyle = when (id) {
        CaptionTemplateId.MIDNIGHT_RIDE -> CaptionStyle(
            templateId = id, fontSizeScale = 1.05f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFF22D3EEL, yFraction = 0.80f, uppercase = true
        )
        CaptionTemplateId.CHROME_VELOCITY -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFF1F5F9L,
            accentColorArgb = 0xFF94A3B8L, yFraction = 0.78f, uppercase = true
        )
        CaptionTemplateId.KINETIC_POP -> CaptionStyle(
            templateId = id, fontSizeScale = 1.10f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFFFACC15L, yFraction = 0.76f
        )
        CaptionTemplateId.EDITORIAL_SERIF -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFBF5L,
            accentColorArgb = 0xFFE7D2B0L, yFraction = 0.80f
        )
        CaptionTemplateId.NEON_PULSE -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFFFF2BD6L, yFraction = 0.78f, uppercase = true
        )
        CaptionTemplateId.KARAOKE_SWEEP -> CaptionStyle(
            templateId = id, fontSizeScale = 1.05f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFF38BDF8L, yFraction = 0.80f
        )
        CaptionTemplateId.CINEMA_ANAMORPHIC -> CaptionStyle(
            templateId = id, fontSizeScale = 0.90f, primaryColorArgb = 0xFFFFF1D6L,
            accentColorArgb = 0xFFFFB454L, yFraction = 0.88f, uppercase = true
        )
        CaptionTemplateId.MINIMAL_STUDIO -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFF7DD3FCL, yFraction = 0.82f
        )
        CaptionTemplateId.STREET_BOLD -> CaptionStyle(
            templateId = id, fontSizeScale = 1.15f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFFFF3B30L, yFraction = 0.74f, uppercase = true
        )
        CaptionTemplateId.GLITCH_SYNC -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFF00F5FFL, yFraction = 0.78f, uppercase = true
        )
        CaptionTemplateId.TYPEWRITER_MONO -> CaptionStyle(
            templateId = id, fontSizeScale = 0.95f, primaryColorArgb = 0xFFE2FFE9L,
            accentColorArgb = 0xFF4ADE80L, yFraction = 0.82f
        )
        CaptionTemplateId.VELVET_GLOW -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFE4ECL,
            accentColorArgb = 0xFFFF9EC7L, yFraction = 0.78f
        )
        CaptionTemplateId.HIGHLIGHT_MARKER -> CaptionStyle(
            templateId = id, fontSizeScale = 1.05f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFFFDE047L, yFraction = 0.78f
        )
        CaptionTemplateId.STACKED_IMPACT -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFFFB923CL, yFraction = 0.76f, uppercase = true
        )
        CaptionTemplateId.ANALOG_TAPE -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFF7E6L,
            accentColorArgb = 0xFFFFC785L, yFraction = 0.80f
        )
        CaptionTemplateId.OUTLINE_HOLLOW -> CaptionStyle(
            templateId = id, fontSizeScale = 1.10f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFFA3E635L, yFraction = 0.76f, uppercase = true
        )
        CaptionTemplateId.WAVE_DANCE -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFF818CF8L, yFraction = 0.78f
        )
        CaptionTemplateId.SPLIT_FOCUS -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFF38BDF8L, yFraction = 0.74f
        )
        CaptionTemplateId.GLASS_PILL -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFF38BDF8L, backgroundAlpha = 0.53f, yFraction = 0.80f
        )
        CaptionTemplateId.WHISPER_SOFT -> CaptionStyle(
            templateId = id, fontSizeScale = 0.95f, primaryColorArgb = 0xFFF8FAFCL,
            accentColorArgb = 0xFFBAE6FDL, yFraction = 0.82f
        )
        CaptionTemplateId.CODE_IDE_SPOTLIGHT -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFEAECEFL,
            accentColorArgb = 0xFFFF1E2DL, yFraction = 0.55f
        )
        CaptionTemplateId.CODE_IDE_MULTIPLAYER -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFEAECEFL,
            accentColorArgb = 0xFF7EC8D4L, yFraction = 0.55f
        )
        CaptionTemplateId.CODE_IDE_MACRO -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFEAECEFL,
            accentColorArgb = 0xFFF4B840L, yFraction = 0.55f
        )
        CaptionTemplateId.CODE_IDE_BRIDGE -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFEAECEFL,
            accentColorArgb = 0xFFFF5500L, yFraction = 0.55f
        )
        CaptionTemplateId.CRIMSON_CUTOUT -> CaptionStyle(
            templateId = id, fontSizeScale = 1.05f, primaryColorArgb = 0xFFE81010L,
            accentColorArgb = 0xFFFF3030L, yFraction = 0.50f, uppercase = true
        )
        CaptionTemplateId.EDITORIAL_COLLAGE -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFEAEAD2L,
            accentColorArgb = 0xFFFF148EL, yFraction = 0.50f
        )
        CaptionTemplateId.GRUNGE_FLASH -> CaptionStyle(
            templateId = id, fontSizeScale = 1.05f, primaryColorArgb = 0xFFF6F6F6L,
            accentColorArgb = 0xFF94A3B8L, yFraction = 0.50f, uppercase = true
        )
        CaptionTemplateId.MISTY_WORD_STACK -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFD0DADAL,
            accentColorArgb = 0xFF5A6B66L, yFraction = 0.52f
        )
        CaptionTemplateId.RGB_MONITOR -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFF2F2EEL,
            accentColorArgb = 0xFF0EE0D8L, yFraction = 0.50f
        )
        CaptionTemplateId.MATTE_WINDOW -> CaptionStyle(
            templateId = id, fontSizeScale = 1.05f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFFF59E0BL, yFraction = 0.50f, uppercase = true
        )
        CaptionTemplateId.CRIMSON_DOME_RAIN -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFFFF1E1EL, yFraction = 0.50f, uppercase = true
        )
        CaptionTemplateId.THERMAL_RECEIPT -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFF4EFE6L,
            accentColorArgb = 0xFFD92D20L, yFraction = 0.50f, uppercase = true
        )
        CaptionTemplateId.SPLIT_FLAP_BOARD -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFDE68AL,
            accentColorArgb = 0xFFF59E0BL, yFraction = 0.52f, uppercase = true
        )
        CaptionTemplateId.RISOGRAPH_OVERPRINT -> CaptionStyle(
            templateId = id, fontSizeScale = 1.05f, primaryColorArgb = 0xFFFFFBF2L,
            accentColorArgb = 0xFFFF3D8BL, yFraction = 0.52f, uppercase = true
        )
        CaptionTemplateId.DRAFTING_BLUEPRINT -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFF0F7FFL,
            accentColorArgb = 0xFFFBBF24L, yFraction = 0.52f, uppercase = true
        )
        CaptionTemplateId.CASSETTE_JCARD -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFEFECE4L,
            accentColorArgb = 0xFFD9381EL, yFraction = 0.72f, uppercase = true
        )
        CaptionTemplateId.TRANSIT_LED_STRIP -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFF8FAFCL,
            accentColorArgb = 0xFF10B981L, yFraction = 0.74f
        )
        CaptionTemplateId.SING_SCROLL -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFFFFFFFFL, yFraction = 0.42f
        )
        CaptionTemplateId.VINYL_TURNTABLE_3D -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFBEBL,
            accentColorArgb = 0xFFF59E0BL, yFraction = 0.46f
        )
        CaptionTemplateId.CHROME_MONOLITH_3D -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFF8FAFCL,
            accentColorArgb = 0xFF38BDF8L, yFraction = 0.52f, uppercase = true
        )
        CaptionTemplateId.CLOCKWORK_GEAR_3D -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFBEBL,
            accentColorArgb = 0xFFF59E0BL, yFraction = 0.50f, uppercase = true
        )
        CaptionTemplateId.SPEECH_CADENCE_ESSAY -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFBF5L,
            accentColorArgb = 0xFFF59E0BL, yFraction = 0.76f
        )
        CaptionTemplateId.REFRACT_GLASS_LYRIC -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFF67E8F9L, yFraction = 0.78f
        )
        CaptionTemplateId.WIRE_DESK_DISPATCH -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFF8FAFCL,
            accentColorArgb = 0xFFF97316L, yFraction = 0.80f
        )
        CaptionTemplateId.KINETIC_REDACT_REVEAL -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFF1F5F9L,
            accentColorArgb = 0xFFEAB308L, yFraction = 0.74f, uppercase = true
        )
        CaptionTemplateId.CHAPTER_INDEX_CARD -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFFFFFL,
            accentColorArgb = 0xFF38BDF8L, yFraction = 0.76f
        )
        CaptionTemplateId.PULSE_WAVE_LYRIC -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFF8FAFCL,
            accentColorArgb = 0xFF34D399L, yFraction = 0.78f
        )
        CaptionTemplateId.SHUTTER_DRAG_SERIF -> CaptionStyle(
            templateId = id, fontSizeScale = 1.0f, primaryColorArgb = 0xFFFFF6E5L,
            accentColorArgb = 0xFFFFB443L, yFraction = 0.80f
        )
    }
}

internal object CaptionWordTiming {

    private const val VOWELS = "aeiouyáàâäãåéèêëíìîïóòôöõúùûüœæ"

    fun splitWords(text: String): List<String> =
        text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }

    fun syllableWeight(word: String): Float {
        val letters = word.filter { it.isLetterOrDigit() }
        if (letters.isEmpty()) return 0.5f
        var groups = 0
        var previousWasVowel = false
        for (ch in letters.lowercase(Locale.ROOT)) {
            val isVowel = ch in VOWELS
            if (isVowel && !previousWasVowel) groups++
            previousWasVowel = isVowel
        }
        val base = if (groups == 0) max(1f, letters.length / 3f) else groups.toFloat()
        var weight = base + 0.12f * letters.length
        val last = word.last()
        if (last == ',' || last == ';' || last == ':') weight += 0.6f
        if (last == '.' || last == '!' || last == '?' || last == '\u2026') weight += 1.0f
        return weight
    }

    fun interpolate(tokens: List<String>, startUs: Long, endUs: Long, firstIndex: Int): List<CaptionWord> {
        if (tokens.isEmpty()) return emptyList()
        val safeEnd = if (endUs > startUs) endUs else startUs
        val span = safeEnd - startUs
        val weights = DoubleArray(tokens.size) { syllableWeight(tokens[it]).toDouble() }
        val total = weights.sum()
        val out = ArrayList<CaptionWord>(tokens.size)
        var cumulative = 0.0
        var cursor = startUs
        for (i in tokens.indices) {
            cumulative += weights[i]
            val wordEnd = if (i == tokens.lastIndex) {
                safeEnd
            } else {
                startUs + (span * (cumulative / total)).roundToLong()
            }
            val end = max(wordEnd, cursor)
            out.add(CaptionWord(id = "w${firstIndex + i}", text = tokens[i], startUs = cursor, endUs = end))
            cursor = end
        }
        return out
    }
}
