package com.projectmediapro.core.model

import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.sqrt

@Serializable
data class ChromaKeyConfig(
    val enabled: Boolean = false,
    val keyColorHex: String = DEFAULT_KEY_HEX,
    val similarity: Float = DEFAULT_SIMILARITY,
    val smoothness: Float = DEFAULT_SMOOTHNESS,
    val spillSuppression: Float = DEFAULT_SPILL,
    val edgeChoke: Float = 0f,
    val edgeFeather: Float = 0f,
) {
    val isIdentity: Boolean
        get() = !enabled

    fun sanitized(): ChromaKeyConfig {
        val hex = normalizeHex(keyColorHex) ?: DEFAULT_KEY_HEX
        return copy(
            keyColorHex = hex,
            similarity = ChromaKeyMath.sanitizeFinite(similarity, DEFAULT_SIMILARITY).coerceIn(0f, 1f),
            smoothness = ChromaKeyMath.sanitizeFinite(smoothness, DEFAULT_SMOOTHNESS).coerceIn(0f, 1f),
            spillSuppression = ChromaKeyMath.sanitizeFinite(spillSuppression, DEFAULT_SPILL).coerceIn(0f, 1f),
            edgeChoke = ChromaKeyMath.sanitizeFinite(edgeChoke, 0f).coerceIn(-1f, 1f),
            edgeFeather = ChromaKeyMath.sanitizeFinite(edgeFeather, 0f).coerceIn(0f, 1f),
        )
    }

    fun keyColorArgb(): Int =
        ChromaKeyMath.parseHexColor(keyColorHex)
            ?: ChromaKeyMath.parseHexColor(DEFAULT_KEY_HEX)
            ?: 0xFF00FF00.toInt()

    fun keyChroma(): Pair<Float, Float> {
        val argb = keyColorArgb()
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return ChromaKeyMath.rgbToCbCr(r, g, b)
    }

    companion object {
        const val DEFAULT_KEY_HEX = "#00FF00"
        const val DEFAULT_SIMILARITY = 0.28f
        const val DEFAULT_SMOOTHNESS = 0.12f
        const val DEFAULT_SPILL = 0.25f
        const val GREEN_HEX = "#00FF00"
        const val BLUE_HEX = "#0000FF"
        const val MAGENTA_HEX = "#FF00FF"
        val SWATCH_HEXES = listOf(GREEN_HEX, BLUE_HEX, MAGENTA_HEX)

        fun normalizeHex(raw: String): String? {
            val trimmed = raw.trim()
            val withHash = if (trimmed.startsWith("#")) trimmed else "#$trimmed"
            return if (HEX_REGEX.matches(withHash)) withHash.uppercase() else null
        }

        private val HEX_REGEX = Regex("^#[0-9A-Fa-f]{6}$")
    }
}

object ChromaKeyMath {
    fun sanitizeFinite(value: Float, fallback: Float): Float =
        if (value.isNaN() || value.isInfinite()) fallback else value

    fun parseHexColor(raw: String): Int? {
        val hex = ChromaKeyConfig.normalizeHex(raw) ?: return null
        val rgb = hex.substring(1).toLongOrNull(16) ?: return null
        return (0xFF000000L or rgb).toInt()
    }

    fun rgbToCbCr(r: Float, g: Float, b: Float): Pair<Float, Float> {
        val cb = (-0.168736f * r - 0.331264f * g + 0.5f * b) + 0.5f
        val cr = (0.5f * r - 0.418688f * g - 0.081312f * b) + 0.5f
        return cb to cr
    }

    fun chromaDistance(cb: Float, cr: Float, keyCb: Float, keyCr: Float): Float {
        val dc = cb - keyCb
        val dr = cr - keyCr
        return sqrt(dc * dc + dr * dr)
    }

    fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val span = max(edge1 - edge0, 1e-4f)
        val t = ((x - edge0) / span).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun keyAlpha(distance: Float, similarity: Float, smoothness: Float): Float =
        smoothstep(similarity, similarity + max(smoothness, 1e-4f), distance)

}
