package com.projectmediapro.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class LyricMotif {
    NONE, GRAVITY_FALL, FIRE_HEAT, WATER_RAIN, SKY_FLOAT, HEART_PULSE, BREAK_GLITCH, FADE_GHOST,
}

@Serializable
enum class MetaphorIntensity(val scale: Float) {
    SUBTLE(0.45f), RHYTHMIC(0.75f), EXPRESSIVE(1.0f),
}

@Serializable
data class LyricDanceSettings(
    val autoDanceEnabled: Boolean = true,
    val metaphorFxEnabled: Boolean = true,
    val intensity: MetaphorIntensity = MetaphorIntensity.RHYTHMIC,
    val motifOverrides: Map<String, LyricMotif> = emptyMap(),
) {
    fun resolvedMotif(lineId: String, detected: LyricMotif): LyricMotif {
        if (!metaphorFxEnabled) return LyricMotif.NONE
        return motifOverrides[lineId] ?: detected
    }
}

data class LineMotifMatch(
    val motif: LyricMotif,
    val confidence: Float,
    val matchedWords: List<String>,
) {
    companion object {
        val NONE = LineMotifMatch(LyricMotif.NONE, 0f, emptyList())
    }
}

object MetaphorLexicon {
    private val GRAVITY_WORDS = setOf("fall", "falling", "falls", "fell", "collapse", "collapsing", "drop", "dropping", "sink", "sinking", "crash", "crashing", "down", "floor", "gravity", "tumble", "plunge")
    private val FIRE_WORDS = setOf("fire", "burn", "burning", "flame", "flames", "ember", "embers", "ash", "ashes", "heat", "rage", "blaze", "inferno", "spark", "sparks")
    private val WATER_WORDS = setOf("rain", "raining", "tears", "tear", "drown", "drowning", "ocean", "wave", "waves", "cry", "crying", "flood", "flooding", "storm", "river", "sea", "tide")
    private val SKY_WORDS = setOf("fly", "flying", "sky", "float", "floating", "wings", "dream", "dreaming", "high", "stars", "star", "moon", "cloud", "clouds", "soar", "heaven")
    private val HEART_WORDS = setOf("heart", "heartbeat", "pulse", "beat", "beats", "dance", "dancing", "alive", "rush", "thunder", "electric", "rhythm", "firework")
    private val BREAK_WORDS = setOf("break", "breaking", "shatter", "shattered", "crack", "cracked", "glitch", "static", "lost", "broken", "snap", "fracture", "split")
    private val FADE_WORDS = setOf("fade", "fading", "ghost", "whisper", "whispers", "shadow", "shadows", "gone", "silence", "silent", "memory", "memories", "vanish", "echo")

    fun wordsFor(motif: LyricMotif): Set<String> = when (motif) {
        LyricMotif.GRAVITY_FALL -> GRAVITY_WORDS
        LyricMotif.FIRE_HEAT -> FIRE_WORDS
        LyricMotif.WATER_RAIN -> WATER_WORDS
        LyricMotif.SKY_FLOAT -> SKY_WORDS
        LyricMotif.HEART_PULSE -> HEART_WORDS
        LyricMotif.BREAK_GLITCH -> BREAK_WORDS
        LyricMotif.FADE_GHOST -> FADE_WORDS
        LyricMotif.NONE -> emptySet()
    }

    fun motifOf(word: String): LyricMotif {
        val clean = word.lowercase().trim()
        return LyricMotif.entries.firstOrNull { it != LyricMotif.NONE && clean in wordsFor(it) } ?: LyricMotif.NONE
    }
}

object LyricMetaphorAnalyzer {
    private val TOKEN_SPLIT = Regex("[^\\p{L}\\p{Nd}']+")

    fun tokenize(line: String): List<String> = TOKEN_SPLIT.split(line.lowercase()).filter { it.isNotBlank() }

    fun analyzeLine(
        line: String,
        normalizedEnergy: Float = 0f,
        settings: LyricDanceSettings = LyricDanceSettings(),
        lineId: String = "",
    ): LineMotifMatch {
        if (!settings.metaphorFxEnabled) return LineMotifMatch.NONE
        val manualOverride = settings.motifOverrides[lineId]
        if (manualOverride != null) {
            return if (manualOverride == LyricMotif.NONE) LineMotifMatch.NONE
            else LineMotifMatch(manualOverride, confidence = 1f, matchedWords = tokenize(line))
        }
        val tokens = tokenize(line)
        if (tokens.isEmpty()) return LineMotifMatch.NONE
        val scores = HashMap<LyricMotif, Float>()
        val matches = HashMap<LyricMotif, MutableList<String>>()
        val energy = if (normalizedEnergy.isNaN() || normalizedEnergy.isInfinite()) 0f else normalizedEnergy.coerceIn(0f, 1f)
        tokens.forEachIndexed { index, token ->
            val motif = MetaphorLexicon.motifOf(token)
            if (motif == LyricMotif.NONE) return@forEachIndexed
            val positionWeight = 1f + 0.25f * (index.toFloat() / tokens.size.coerceAtLeast(1))
            val score = positionWeight * (1f + 0.5f * energy)
            scores[motif] = (scores[motif] ?: 0f) + score
            matches.getOrPut(motif) { mutableListOf() }.add(token)
        }
        val best = scores.maxByOrNull { it.value } ?: return LineMotifMatch.NONE
        val total = scores.values.sum().coerceAtLeast(1e-4f)
        val confidence = (best.value / total).coerceIn(0f, 1f) * settings.intensity.scale.coerceIn(0f, 1f)
        return LineMotifMatch(best.key, confidence, matches[best.key].orEmpty())
    }
}
