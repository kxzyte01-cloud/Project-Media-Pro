package com.projectmediapro.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class TextFontFamily {
    SANS,
    SERIF,
    MONOSPACE,
    CONDENSED,
}

@Serializable
enum class TextAlignment {
    LEFT,
    CENTER,
    RIGHT,
}

@Serializable
data class TextOverlayStyle(
    val fontFamily: TextFontFamily = TextFontFamily.SANS,
    val isBold: Boolean = true,
    val isItalic: Boolean = false,
    val textSizeFraction: Float = DEFAULT_TEXT_SIZE_FRACTION,
    val textColorArgb: Long = COLOR_WHITE,
    val strokeColorArgb: Long = COLOR_BLACK,
    val strokeWidthFraction: Float = DEFAULT_STROKE_WIDTH_FRACTION,
    val backgroundColorArgb: Long = COLOR_BG_DARK_GLASS,
    val hasBackground: Boolean = false,
    val hasShadow: Boolean = true,
    val alignment: TextAlignment = TextAlignment.CENTER,
    val letterSpacingEm: Float = DEFAULT_LETTER_SPACING_EM,
    val customFontPath: String? = null,
) {
    val fontSizeSp: Float
        get() {
            val safe = if (textSizeFraction.isFinite()) textSizeFraction else DEFAULT_TEXT_SIZE_FRACTION
            return (safe * 360f).coerceIn(12f, 56f)
        }

    fun sanitized(): TextOverlayStyle = copy(
        textSizeFraction = if (textSizeFraction.isNaN() || textSizeFraction.isInfinite()) {
            DEFAULT_TEXT_SIZE_FRACTION
        } else {
            textSizeFraction.coerceIn(MIN_TEXT_SIZE_FRACTION, MAX_TEXT_SIZE_FRACTION)
        },
        strokeWidthFraction = if (strokeWidthFraction.isNaN() || strokeWidthFraction.isInfinite()) {
            DEFAULT_STROKE_WIDTH_FRACTION
        } else {
            strokeWidthFraction.coerceIn(MIN_STROKE_WIDTH_FRACTION, MAX_STROKE_WIDTH_FRACTION)
        },
        letterSpacingEm = if (letterSpacingEm.isNaN() || letterSpacingEm.isInfinite()) {
            DEFAULT_LETTER_SPACING_EM
        } else {
            letterSpacingEm.coerceIn(MIN_LETTER_SPACING_EM, MAX_LETTER_SPACING_EM)
        },
        customFontPath = customFontPath?.trim()?.takeIf { path ->
            path.isNotEmpty() &&
                '\u0000' !in path &&
                !path.split('/', '\\').any { it == ".." }
        },
    )

    companion object {
        const val DEFAULT_TEXT_SIZE_FRACTION: Float = 0.055f
        const val MIN_TEXT_SIZE_FRACTION: Float = 0.025f
        const val MAX_TEXT_SIZE_FRACTION: Float = 0.14f
        const val DEFAULT_STROKE_WIDTH_FRACTION: Float = 0.06f
        const val MIN_STROKE_WIDTH_FRACTION: Float = 0.0f
        const val MAX_STROKE_WIDTH_FRACTION: Float = 0.22f
        const val DEFAULT_LETTER_SPACING_EM: Float = 0.0f
        const val MIN_LETTER_SPACING_EM: Float = 0.0f
        const val MAX_LETTER_SPACING_EM: Float = 0.25f

        const val COLOR_WHITE: Long = 0xFFFFFFFFL
        const val COLOR_BLACK: Long = 0xFF000000L

        const val COLOR_BG_DARK_GLASS: Long = 0xB30B0F19L
    }
}
