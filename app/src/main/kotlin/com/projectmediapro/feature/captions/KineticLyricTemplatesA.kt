package com.projectmediapro.feature.captions

import com.projectmediapro.core.model.MotionCurves
import kotlin.math.max

/** Font family slot a template asks for. The renderer maps this to a platform Typeface. */
internal enum class KineticFont {
    CONDENSED_BOLD,
    SANS_BOLD,
    SANS_BLACK,
    ROUNDED_BOLD,
    SERIF,
    MONO,
    SANS_MEDIUM,
    SANS_LIGHT
}

/** Entrance easing family. None of these is a flat linear ramp. */
internal enum class KineticCurve { POP, SPRING, BACK, CUBIC, SMOOTH }

/** How the spoken word is recoloured while it is active. */
internal enum class KineticActiveFill { KEEP_PRIMARY, ACCENT, BRIGHT }

/** Line arrangement. HERO_* modes show the whole line small plus one large "hero" word. */
internal enum class KineticLayoutMode { INLINE, HERO_BELOW, HERO_ABOVE }

/** Per-template visual behaviours, stored as a bit mask inside [KineticTemplateSpec]. */
internal enum class KineticFx {
    GRADIENT_FILL,
    DUAL_NEON,
    NEON_FLICKER,
    HEADLIGHT,
    MOTION_ECHO,
    PILL,
    SWEEP,
    MARKER,
    RGB_SPLIT,
    TYPEWRITER,
    HOLLOW,
    WAVE,
    ALT_TILT,
    HARD_SHADOW,
    JITTER,
    GLASS,
    SINE_FLOAT;

    val bit: Int get() = 1 shl ordinal

    companion object {
        fun maskOf(vararg effects: KineticFx): Int {
            var mask = 0
            for (effect in effects) {
                mask = mask or effect.bit
            }
            return mask
        }
    }
}

/**
 * Pure-data description of one kinetic lyric template. All sizes are fractions of the
 * resolved font size so a template looks identical in 9:16, 16:9, 1:1 and 4:5 frames.
 */
internal data class KineticTemplateSpec(
    val id: CaptionTemplateId,
    val displayName: String,
    val font: KineticFont,
    val sizeFraction: Float,
    val letterSpacingEm: Float = 0f,
    val textSkewX: Float = 0f,
    val forceUppercase: Boolean = false,
    val forceLowercase: Boolean = false,
    val signaturePrimaryArgb: Long? = null,
    val signatureAccentArgb: Long? = null,
    val activeFill: KineticActiveFill = KineticActiveFill.KEEP_PRIMARY,
    val activeTextArgb: Long? = null,
    val glowRadiusFrac: Float = 0f,
    val glowAlpha: Float = 0f,
    val glowUsesAccent: Boolean = true,
    val glowArgb: Long = 0xFFFFFFFFL,
    val shadowDxFrac: Float = 0f,
    val shadowDyFrac: Float = 0f,
    val shadowBlurFrac: Float = 0f,
    val shadowAlpha: Float = 0f,
    val shadowArgb: Long = 0xFF000000L,
    val strokeWidthFrac: Float = 0f,
    val strokeArgb: Long = 0xFF000000L,
    val entranceMs: Float = 190f,
    val exitMs: Float = 145f,
    val staggerMs: Float = 36f,
    val entranceCurve: KineticCurve = KineticCurve.CUBIC,
    val entranceDxFrac: Float = 0f,
    val entranceDyFrac: Float = 0.12f,
    val entranceScaleFrom: Float = 0.92f,
    val entranceSpread: Float = 0f,
    val exitDriftFrac: Float = 0.08f,
    val exitDxFrac: Float = 0f,
    val upcomingAlpha: Float = 0.5f,
    val pastAlpha: Float = 0.88f,
    val activePop: Float = 1.14f,
    val activeLiftFrac: Float = 0f,
    val beatLiftFrac: Float = 0.04f,
    val beatSwayFrac: Float = 0.012f,
    val beatGlowGain: Float = 0.6f,
    val tiltDeg: Float = 0f,
    val waveAmpFrac: Float = 0f,
    val jitterPx: Float = 0f,
    val layoutMode: KineticLayoutMode = KineticLayoutMode.INLINE,
    val leadScale: Float = 1f,
    val heroScale: Float = 1f,
    val leadDim: Float = 1f,
    val fxMask: Int = 0
) {
    fun has(effect: KineticFx): Boolean = (fxMask and effect.bit) != 0
}

/** Result of splitting a line into evenly paced pseudo-words when no word timings exist. */
internal class SynthesizedWords(
    val texts: Array<String>,
    val startUs: LongArray,
    val endUs: LongArray
)

/**
 * Allocation-free motion and layout math shared by the renderer and the unit tests.
 * Everything here is pure Kotlin: no android.* types, so it runs on the plain JVM.
 */
internal object KineticMotion {
    const val SAFE_MARGIN_FRACTION: Float = 0.10f
    const val REQUIRED_MARGIN_FRACTION: Float = 0.07f
    const val INACTIVE_GLOW_FACTOR: Float = 0.55f
    const val MAX_STAGGER_TOTAL_MS: Float = 130f
    const val POP_IN_MS: Float = 150f
    const val SETTLE_MS: Float = 170f
    const val ALPHA_IN_MS: Float = 120f
    const val ALPHA_OUT_MS: Float = 190f
    const val MAX_ROWS: Int = 3

    private val whitespace = Regex("\\s+")

    fun clamp01(value: Float): Float = if (!(value > 0f)) 0f else if (value > 1f) 1f else value

    fun lerp(from: Float, to: Float, t: Float): Float = from + (to - from) * t

    /** Width available for text: the frame minus [SAFE_MARGIN_FRACTION] on each side. */
    fun safeTextWidthPx(widthPx: Int): Float = widthPx * (1f - 2f * SAFE_MARGIN_FRACTION)

    fun staggerDelayMs(spec: KineticTemplateSpec, wordIndex: Int, wordCount: Int): Float =
        staggerDelayMs(spec, wordIndex, wordCount, 1f, Float.MAX_VALUE)

    fun staggerDelayMs(
        spec: KineticTemplateSpec,
        wordIndex: Int,
        wordCount: Int,
        tempoScale: Float,
        lineDurationMs: Float
    ): Float {
        if (wordCount <= 1) return 0f
        val maxTotal = minOf(MAX_STAGGER_TOTAL_MS * tempoScale, lineDurationMs * 0.28f).coerceAtLeast(0f)
        val perWord = minOf(spec.staggerMs * tempoScale, maxTotal / (wordCount - 1))
        return perWord * wordIndex
    }

    fun adaptiveEntranceMs(spec: KineticTemplateSpec, tempoScale: Float, lineDurationMs: Float): Float =
        minOf(spec.entranceMs * tempoScale, lineDurationMs * 0.35f).coerceAtLeast(24f)

    fun adaptiveExitMs(spec: KineticTemplateSpec, tempoScale: Float, lineDurationMs: Float): Float =
        minOf(spec.exitMs * tempoScale, lineDurationMs * 0.32f).coerceAtLeast(24f)

    fun adaptiveWordWindowMs(baseMs: Float, tempoScale: Float, wordDurationMs: Float, maxFrac: Float, minMs: Float = 16f): Float =
        minOf(baseMs * tempoScale, wordDurationMs * maxFrac).coerceAtLeast(minMs)

    fun entranceRaw(spec: KineticTemplateSpec, lineElapsedMs: Float, delayMs: Float): Float =
        clamp01((lineElapsedMs - delayMs) / spec.entranceMs)

    fun entranceRawScaled(
        spec: KineticTemplateSpec,
        lineElapsedMs: Float,
        delayMs: Float,
        tempoScale: Float,
        lineDurationMs: Float
    ): Float = clamp01((lineElapsedMs - delayMs) / adaptiveEntranceMs(spec, tempoScale, lineDurationMs))

    /** Curved entrance progress. Exactly 0 at raw 0 and exactly 1 at raw 1; may overshoot between. */
    fun entranceCurved(spec: KineticTemplateSpec, raw: Float): Float {
        if (raw <= 0f) return 0f
        if (raw >= 1f) return 1f
        val curved = when (spec.entranceCurve) {
            KineticCurve.POP -> MotionCurves.lyricPopIn(raw)
            KineticCurve.SPRING -> MotionCurves.spring(raw)
            KineticCurve.BACK -> MotionCurves.easeOutBack(raw)
            KineticCurve.CUBIC -> MotionCurves.easeOutCubic(raw)
            KineticCurve.SMOOTH -> MotionCurves.smoothstep(raw)
        }
        return if (curved.isNaN()) raw else curved.coerceIn(0f, 1.3f)
    }

    fun exitProgress(spec: KineticTemplateSpec, remainingMs: Float): Float =
        clamp01(1f - remainingMs / spec.exitMs)

    fun exitProgressScaled(
        spec: KineticTemplateSpec,
        remainingMs: Float,
        tempoScale: Float,
        lineDurationMs: Float
    ): Float = clamp01(1f - remainingMs / adaptiveExitMs(spec, tempoScale, lineDurationMs))

    /** 1 until the last [KineticTemplateSpec.exitMs] of the line, then an ease-in-cubic fade to 0. */
    fun exitFade(spec: KineticTemplateSpec, remainingMs: Float): Float =
        1f - MotionCurves.easeInCubic(exitProgress(spec, remainingMs))

    fun exitFadeScaled(
        spec: KineticTemplateSpec,
        remainingMs: Float,
        tempoScale: Float,
        lineDurationMs: Float
    ): Float = 1f - MotionCurves.easeInCubic(exitProgressScaled(spec, remainingMs, tempoScale, lineDurationMs))

    fun exitDrift(spec: KineticTemplateSpec, remainingMs: Float): Float =
        MotionCurves.easeInCubic(exitProgress(spec, remainingMs))

    fun exitDriftScaled(
        spec: KineticTemplateSpec,
        remainingMs: Float,
        tempoScale: Float,
        lineDurationMs: Float
    ): Float = MotionCurves.easeInCubic(exitProgressScaled(spec, remainingMs, tempoScale, lineDurationMs))

    /**
     * Scale of a word: pops to [KineticTemplateSpec.activePop] with an ease-out-back when it
     * starts, then settles smoothly back to 1 after it has been spoken.
     */
    fun activeScale(spec: KineticTemplateSpec, sinceStartMs: Float, sinceEndMs: Float): Float =
        activeScaleScaled(spec, sinceStartMs, sinceEndMs, 1f, Float.MAX_VALUE)

    fun activeScaleScaled(
        spec: KineticTemplateSpec,
        sinceStartMs: Float,
        sinceEndMs: Float,
        tempoScale: Float,
        wordDurationMs: Float
    ): Float {
        if (sinceStartMs < 0f) return 1f
        val pop = spec.activePop - 1f
        if (sinceEndMs < 0f) {
            val popMs = adaptiveWordWindowMs(POP_IN_MS, tempoScale, wordDurationMs, 0.55f, 18f)
            return 1f + pop * MotionCurves.easeOutBack(clamp01(sinceStartMs / popMs))
        }
        val settleMs = adaptiveWordWindowMs(SETTLE_MS, tempoScale, wordDurationMs, 0.75f, 24f)
        val remaining = 1f - MotionCurves.smoothstep(clamp01(sinceEndMs / settleMs))
        return 1f + pop * remaining
    }

    /** Dimmed upcoming words, full-strength active word, settled past words. */
    fun stateAlpha(spec: KineticTemplateSpec, sinceStartMs: Float, sinceEndMs: Float): Float =
        stateAlphaScaled(spec, sinceStartMs, sinceEndMs, 1f, Float.MAX_VALUE)

    fun stateAlphaScaled(
        spec: KineticTemplateSpec,
        sinceStartMs: Float,
        sinceEndMs: Float,
        tempoScale: Float,
        wordDurationMs: Float
    ): Float {
        if (sinceStartMs < 0f) return spec.upcomingAlpha
        if (sinceEndMs < 0f) {
            val inMs = adaptiveWordWindowMs(ALPHA_IN_MS, tempoScale, wordDurationMs, 0.50f, 16f)
            val t = MotionCurves.smoothstep(clamp01(sinceStartMs / inMs))
            return lerp(spec.upcomingAlpha, 1f, t)
        }
        val outMs = adaptiveWordWindowMs(ALPHA_OUT_MS, tempoScale, wordDurationMs, 0.80f, 24f)
        val t = MotionCurves.smoothstep(clamp01(sinceEndMs / outMs))
        return lerp(1f, spec.pastAlpha, t)
    }

    /** Typewriter reveal curve: front-loaded so the word is fully typed slightly before it ends. */
    fun typeReveal(progress: Float): Float =
        MotionCurves.easeOutCubic(clamp01(progress * 1.25f))

    fun lerpColor(from: Int, to: Int, t: Float): Int {
        val k = clamp01(t)
        val a = lerpChannel((from ushr 24) and 0xFF, (to ushr 24) and 0xFF, k)
        val r = lerpChannel((from ushr 16) and 0xFF, (to ushr 16) and 0xFF, k)
        val g = lerpChannel((from ushr 8) and 0xFF, (to ushr 8) and 0xFF, k)
        val b = lerpChannel(from and 0xFF, to and 0xFF, k)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun lerpChannel(from: Int, to: Int, k: Float): Int =
        (from + (to - from) * k + 0.5f).toInt().coerceIn(0, 255)

    /** Multiplies the colour's own alpha by [alpha01]. */
    fun withAlpha(color: Int, alpha01: Float): Int {
        val base = (color ushr 24) and 0xFF
        val a = (base * clamp01(alpha01) + 0.5f).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (a shl 24)
    }

    /**
     * Greedy word wrap. Widths are multiplied by [widthScale]; [spaceWidth] is the unscaled
     * space advance. Writes each word's row into [rowOut] and returns the row count.
     */
    fun assignRows(
        widths: FloatArray,
        count: Int,
        widthScale: Float,
        spaceWidth: Float,
        maxWidth: Float,
        rowOut: IntArray
    ): Int {
        if (count <= 0) return 0
        val space = spaceWidth * widthScale
        var row = 0
        var used = 0f
        var inRow = 0
        for (i in 0 until count) {
            val w = widths[i] * widthScale
            val needed = if (inRow == 0) w else used + space + w
            if (inRow > 0 && needed > maxWidth) {
                row++
                used = w
                inRow = 1
            } else {
                used = needed
                inRow++
            }
            rowOut[i] = row
        }
        return row + 1
    }

    /** Splits [text] on whitespace and paces the tokens across the span by character count. */
    fun synthesizeWords(text: String, startUs: Long, endUs: Long): SynthesizedWords {
        val tokens = text.trim().split(whitespace).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            return SynthesizedWords(emptyArray<String>(), LongArray(0), LongArray(0))
        }
        val total = max(1L, endUs - startUs)
        var weightSum = 0f
        for (token in tokens) {
            weightSum += (token.length + 1).toFloat()
        }
        val starts = LongArray(tokens.size)
        val ends = LongArray(tokens.size)
        var accumulated = 0f
        for (i in tokens.indices) {
            val from = accumulated / weightSum
            accumulated += (tokens[i].length + 1).toFloat()
            val to = accumulated / weightSum
            starts[i] = startUs + (total * from.toDouble()).toLong()
            ends[i] = if (i == tokens.lastIndex) startUs + total else startUs + (total * to.toDouble()).toLong()
        }
        return SynthesizedWords(tokens.toTypedArray(), starts, ends)
    }
}

/** Kinetic lyric templates 1-10. */
internal object KineticLyricTemplatesA {

    val templates: List<KineticTemplateSpec> = listOf(
        midnightRide(),
        chromeVelocity(),
        kineticPop(),
        editorialSerif(),
        neonPulse(),
        karaokeSweep(),
        cinemaAnamorphic(),
        minimalStudio(),
        streetBold(),
        glitchSync()
    )

    /** 1. Signature bike-POV night highway: condensed bold, cyan headlight glow, forward skew. */
    private fun midnightRide() = KineticTemplateSpec(
        id = CaptionTemplateId.MIDNIGHT_RIDE,
        displayName = "Midnight Ride",
        font = KineticFont.CONDENSED_BOLD,
        sizeFraction = 0.068f,
        letterSpacingEm = 0.02f,
        textSkewX = -0.16f,
        signatureAccentArgb = 0xFF22E5FFL,
        glowRadiusFrac = 0.34f,
        glowAlpha = 0.85f,
        shadowDxFrac = 0.02f,
        shadowDyFrac = 0.06f,
        shadowBlurFrac = 0.09f,
        shadowAlpha = 0.9f,
        shadowArgb = 0xFF020617L,
        entranceMs = 190f,
        exitMs = 150f,
        staggerMs = 34f,
        entranceCurve = KineticCurve.POP,
        entranceDxFrac = -0.38f,
        entranceDyFrac = 0.10f,
        entranceScaleFrom = 0.82f,
        exitDriftFrac = 0.05f,
        exitDxFrac = 0.28f,
        upcomingAlpha = 0.5f,
        pastAlpha = 0.88f,
        activePop = 1.16f,
        beatLiftFrac = 0.05f,
        beatSwayFrac = 0.02f,
        beatGlowGain = 0.9f,
        fxMask = KineticFx.maskOf(KineticFx.HEADLIGHT)
    )

    /** 2. Metallic silver gradient, tight uppercase, horizontal slide-in with motion echo. */
    private fun chromeVelocity() = KineticTemplateSpec(
        id = CaptionTemplateId.CHROME_VELOCITY,
        displayName = "Chrome Velocity",
        font = KineticFont.SANS_BLACK,
        sizeFraction = 0.064f,
        letterSpacingEm = -0.01f,
        forceUppercase = true,
        signaturePrimaryArgb = 0xFFE9EEF4L,
        glowRadiusFrac = 0.14f,
        glowAlpha = 0.35f,
        glowUsesAccent = false,
        glowArgb = 0xFFE6EEF7L,
        shadowDxFrac = 0f,
        shadowDyFrac = 0.04f,
        shadowBlurFrac = 0.05f,
        shadowAlpha = 0.75f,
        shadowArgb = 0xFF0B1220L,
        strokeWidthFrac = 0.03f,
        strokeArgb = 0xFF1B2330L,
        entranceMs = 180f,
        exitMs = 140f,
        staggerMs = 40f,
        entranceCurve = KineticCurve.BACK,
        entranceDxFrac = -0.9f,
        entranceDyFrac = 0f,
        entranceScaleFrom = 0.92f,
        exitDriftFrac = 0.03f,
        exitDxFrac = 0.35f,
        upcomingAlpha = 0.5f,
        pastAlpha = 0.9f,
        activePop = 1.14f,
        beatLiftFrac = 0.035f,
        beatSwayFrac = 0.015f,
        fxMask = KineticFx.maskOf(KineticFx.GRADIENT_FILL, KineticFx.MOTION_ECHO)
    )

    /** 3. Bold rounded display with spring bounce and a sliding accent pill. */
    private fun kineticPop() = KineticTemplateSpec(
        id = CaptionTemplateId.KINETIC_POP,
        displayName = "Kinetic Pop",
        font = KineticFont.ROUNDED_BOLD,
        sizeFraction = 0.068f,
        signatureAccentArgb = 0xFFFF3D81L,
        shadowDyFrac = 0.04f,
        shadowBlurFrac = 0.06f,
        shadowAlpha = 0.5f,
        shadowArgb = 0xFF1B0610L,
        entranceMs = 200f,
        exitMs = 140f,
        staggerMs = 38f,
        entranceCurve = KineticCurve.SPRING,
        entranceDyFrac = 0.28f,
        entranceScaleFrom = 0.6f,
        upcomingAlpha = 0.55f,
        pastAlpha = 0.9f,
        activePop = 1.18f,
        beatLiftFrac = 0.06f,
        beatSwayFrac = 0.015f,
        fxMask = KineticFx.maskOf(KineticFx.PILL)
    )

    /** 4. Luxury serif, generous tracking, delicate upward float, soft vignette shadow. */
    private fun editorialSerif() = KineticTemplateSpec(
        id = CaptionTemplateId.EDITORIAL_SERIF,
        displayName = "Editorial Serif",
        font = KineticFont.SERIF,
        sizeFraction = 0.062f,
        letterSpacingEm = 0.06f,
        shadowDyFrac = 0.06f,
        shadowBlurFrac = 0.22f,
        shadowAlpha = 0.75f,
        shadowArgb = 0xFF000000L,
        entranceMs = 220f,
        exitMs = 160f,
        staggerMs = 46f,
        entranceCurve = KineticCurve.CUBIC,
        entranceDyFrac = 0.22f,
        entranceScaleFrom = 0.97f,
        exitDriftFrac = 0.10f,
        upcomingAlpha = 0.5f,
        pastAlpha = 0.9f,
        activePop = 1.12f,
        beatLiftFrac = 0.02f,
        beatSwayFrac = 0.008f
    )

    /** 5. Dual-layer neon tube bloom with white filament, beat-reactive glow, flicker entrance. */
    private fun neonPulse() = KineticTemplateSpec(
        id = CaptionTemplateId.NEON_PULSE,
        displayName = "Neon Pulse",
        font = KineticFont.SANS_BOLD,
        sizeFraction = 0.064f,
        letterSpacingEm = 0.03f,
        signatureAccentArgb = 0xFFFF3DE5L,
        glowRadiusFrac = 0.5f,
        glowAlpha = 1f,
        shadowDyFrac = 0.02f,
        shadowBlurFrac = 0.04f,
        shadowAlpha = 0.5f,
        shadowArgb = 0xFF050010L,
        strokeWidthFrac = 0.055f,
        entranceMs = 170f,
        exitMs = 130f,
        staggerMs = 32f,
        entranceCurve = KineticCurve.SMOOTH,
        entranceDyFrac = 0.05f,
        entranceScaleFrom = 0.96f,
        exitDriftFrac = 0.04f,
        upcomingAlpha = 0.5f,
        pastAlpha = 0.88f,
        activePop = 1.14f,
        beatLiftFrac = 0.03f,
        beatSwayFrac = 0.01f,
        beatGlowGain = 1f,
        fxMask = KineticFx.maskOf(KineticFx.DUAL_NEON, KineticFx.NEON_FLICKER)
    )

    /** 6. Exact left-to-right clip-rect sweep across each word, synced to word progress. */
    private fun karaokeSweep() = KineticTemplateSpec(
        id = CaptionTemplateId.KARAOKE_SWEEP,
        displayName = "Karaoke Sweep",
        font = KineticFont.SANS_BOLD,
        sizeFraction = 0.066f,
        letterSpacingEm = 0.01f,
        signatureAccentArgb = 0xFFFFD84DL,
        shadowDyFrac = 0.05f,
        shadowBlurFrac = 0.07f,
        shadowAlpha = 0.85f,
        shadowArgb = 0xFF0B0B10L,
        strokeWidthFrac = 0.035f,
        strokeArgb = 0xFF0B0B10L,
        entranceMs = 180f,
        exitMs = 145f,
        staggerMs = 34f,
        entranceCurve = KineticCurve.CUBIC,
        entranceDyFrac = 0.16f,
        entranceScaleFrom = 0.94f,
        upcomingAlpha = 0.55f,
        pastAlpha = 0.9f,
        activePop = 1.12f,
        beatLiftFrac = 0.035f,
        beatSwayFrac = 0.01f,
        fxMask = KineticFx.maskOf(KineticFx.SWEEP)
    )

    /** 7. Widescreen tracked-out uppercase, slow fade-and-expand entrance, warm tungsten tint. */
    private fun cinemaAnamorphic() = KineticTemplateSpec(
        id = CaptionTemplateId.CINEMA_ANAMORPHIC,
        displayName = "Cinema Anamorphic",
        font = KineticFont.SANS_MEDIUM,
        sizeFraction = 0.052f,
        letterSpacingEm = 0.28f,
        forceUppercase = true,
        signaturePrimaryArgb = 0xFFFFEBC9L,
        signatureAccentArgb = 0xFFFFB347L,
        glowRadiusFrac = 0.2f,
        glowAlpha = 0.35f,
        glowUsesAccent = false,
        glowArgb = 0xFFFFA94DL,
        shadowDyFrac = 0.04f,
        shadowBlurFrac = 0.08f,
        shadowAlpha = 0.7f,
        shadowArgb = 0xFF0A0603L,
        entranceMs = 220f,
        exitMs = 160f,
        staggerMs = 22f,
        entranceCurve = KineticCurve.SMOOTH,
        entranceDyFrac = 0f,
        entranceScaleFrom = 0.98f,
        entranceSpread = 0.06f,
        exitDriftFrac = 0.03f,
        upcomingAlpha = 0.5f,
        pastAlpha = 0.9f,
        activePop = 1.12f,
        beatLiftFrac = 0.015f,
        beatSwayFrac = 0.006f
    )

    /** 8. Clean geometric sans, crisp micro-shadow, smoothstep vertical glide, understated lift. */
    private fun minimalStudio() = KineticTemplateSpec(
        id = CaptionTemplateId.MINIMAL_STUDIO,
        displayName = "Minimal Studio",
        font = KineticFont.SANS_MEDIUM,
        sizeFraction = 0.058f,
        letterSpacingEm = 0.005f,
        shadowDyFrac = 0.025f,
        shadowBlurFrac = 0.03f,
        shadowAlpha = 0.55f,
        shadowArgb = 0xFF000000L,
        entranceMs = 190f,
        exitMs = 140f,
        staggerMs = 30f,
        entranceCurve = KineticCurve.SMOOTH,
        entranceDyFrac = 0.18f,
        entranceScaleFrom = 0.98f,
        upcomingAlpha = 0.55f,
        pastAlpha = 0.9f,
        activePop = 1.12f,
        activeLiftFrac = 0.05f,
        beatLiftFrac = 0.02f,
        beatSwayFrac = 0.006f
    )

    /** 9. Heavy uppercase poster type, alternating tilt, thick stroke, hard offset shadow, slam. */
    private fun streetBold() = KineticTemplateSpec(
        id = CaptionTemplateId.STREET_BOLD,
        displayName = "Street Bold",
        font = KineticFont.SANS_BLACK,
        sizeFraction = 0.072f,
        forceUppercase = true,
        signatureAccentArgb = 0xFFFFE14DL,
        activeFill = KineticActiveFill.ACCENT,
        shadowDxFrac = 0.07f,
        shadowDyFrac = 0.08f,
        shadowAlpha = 1f,
        shadowArgb = 0xFF000000L,
        strokeWidthFrac = 0.075f,
        strokeArgb = 0xFF0B0B10L,
        entranceMs = 200f,
        exitMs = 140f,
        staggerMs = 36f,
        entranceCurve = KineticCurve.SPRING,
        entranceDyFrac = -0.10f,
        entranceScaleFrom = 1.55f,
        upcomingAlpha = 0.55f,
        pastAlpha = 0.9f,
        activePop = 1.16f,
        beatLiftFrac = 0.05f,
        beatSwayFrac = 0.012f,
        tiltDeg = 2f,
        fxMask = KineticFx.maskOf(KineticFx.ALT_TILT, KineticFx.HARD_SHADOW)
    )

    /** 10. Brief cyan/magenta RGB split on word onset and strong beats, then a razor-sharp lock. */
    private fun glitchSync() = KineticTemplateSpec(
        id = CaptionTemplateId.GLITCH_SYNC,
        displayName = "Glitch Sync",
        font = KineticFont.SANS_BOLD,
        sizeFraction = 0.064f,
        letterSpacingEm = 0.02f,
        signatureAccentArgb = 0xFF22E5FFL,
        glowRadiusFrac = 0.1f,
        glowAlpha = 0.3f,
        shadowDyFrac = 0.04f,
        shadowBlurFrac = 0.05f,
        shadowAlpha = 0.8f,
        shadowArgb = 0xFF030712L,
        entranceMs = 160f,
        exitMs = 130f,
        staggerMs = 30f,
        entranceCurve = KineticCurve.CUBIC,
        entranceDyFrac = 0.06f,
        entranceScaleFrom = 1.05f,
        exitDriftFrac = 0.03f,
        upcomingAlpha = 0.5f,
        pastAlpha = 0.88f,
        activePop = 1.14f,
        beatLiftFrac = 0.04f,
        beatSwayFrac = 0.02f,
        beatGlowGain = 0.8f,
        fxMask = KineticFx.maskOf(KineticFx.RGB_SPLIT)
    )
}
