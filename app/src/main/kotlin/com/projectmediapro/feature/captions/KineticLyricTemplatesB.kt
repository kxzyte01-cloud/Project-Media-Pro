package com.projectmediapro.feature.captions

/** Kinetic lyric templates 11-20. */
internal object KineticLyricTemplatesB {

    val templates: List<KineticTemplateSpec> = listOf(
        typewriterMono(),
        velvetGlow(),
        highlightMarker(),
        stackedImpact(),
        analogTape(),
        outlineHollow(),
        waveDance(),
        splitFocus(),
        glassPill(),
        whisperSoft()
    )

    /** 11. Monospace progressive character reveal with a blinking cursor bar at the active tip. */
    private fun typewriterMono() = KineticTemplateSpec(
        id = CaptionTemplateId.TYPEWRITER_MONO,
        displayName = "Typewriter Mono",
        font = KineticFont.MONO,
        sizeFraction = 0.054f,
        signatureAccentArgb = 0xFF7CFFB2L,
        shadowDyFrac = 0.04f,
        shadowBlurFrac = 0.05f,
        shadowAlpha = 0.8f,
        shadowArgb = 0xFF020617L,
        entranceMs = 160f,
        exitMs = 140f,
        staggerMs = 18f,
        entranceCurve = KineticCurve.SMOOTH,
        entranceDyFrac = 0f,
        entranceScaleFrom = 1f,
        exitDriftFrac = 0.04f,
        upcomingAlpha = 0.5f,
        pastAlpha = 0.9f,
        activePop = 1.12f,
        beatLiftFrac = 0.015f,
        beatSwayFrac = 0f,
        fxMask = KineticFx.maskOf(KineticFx.TYPEWRITER)
    )

    /** 12. Soft pastel-warm glow, slow drift entrance, gentle sine wave floating across the line. */
    private fun velvetGlow() = KineticTemplateSpec(
        id = CaptionTemplateId.VELVET_GLOW,
        displayName = "Velvet Glow",
        font = KineticFont.SANS_MEDIUM,
        sizeFraction = 0.060f,
        letterSpacingEm = 0.04f,
        signaturePrimaryArgb = 0xFFFFE9F1L,
        signatureAccentArgb = 0xFFFFB5CCL,
        activeFill = KineticActiveFill.ACCENT,
        glowRadiusFrac = 0.42f,
        glowAlpha = 0.8f,
        shadowDyFrac = 0.03f,
        shadowBlurFrac = 0.06f,
        shadowAlpha = 0.35f,
        shadowArgb = 0xFF3B0A24L,
        entranceMs = 220f,
        exitMs = 160f,
        staggerMs = 55f,
        entranceCurve = KineticCurve.CUBIC,
        entranceDyFrac = 0.22f,
        entranceScaleFrom = 0.96f,
        exitDriftFrac = 0.09f,
        upcomingAlpha = 0.55f,
        pastAlpha = 0.9f,
        activePop = 1.12f,
        beatLiftFrac = 0.03f,
        beatSwayFrac = 0.012f,
        beatGlowGain = 0.7f,
        fxMask = KineticFx.maskOf(KineticFx.SINE_FLOAT)
    )

    /** 13. Highlighter brush sweeping behind the active word with rounded caps. */
    private fun highlightMarker() = KineticTemplateSpec(
        id = CaptionTemplateId.HIGHLIGHT_MARKER,
        displayName = "Highlight Marker",
        font = KineticFont.SANS_BOLD,
        sizeFraction = 0.064f,
        signatureAccentArgb = 0xFFFFC83DL,
        activeTextArgb = 0xFF1A1205L,
        shadowDyFrac = 0.04f,
        shadowBlurFrac = 0.05f,
        shadowAlpha = 0.8f,
        shadowArgb = 0xFF000000L,
        entranceMs = 180f,
        exitMs = 140f,
        staggerMs = 30f,
        entranceCurve = KineticCurve.CUBIC,
        entranceDyFrac = 0.08f,
        entranceScaleFrom = 0.95f,
        upcomingAlpha = 0.55f,
        pastAlpha = 0.9f,
        activePop = 1.12f,
        beatLiftFrac = 0.03f,
        beatSwayFrac = 0.008f,
        fxMask = KineticFx.maskOf(KineticFx.MARKER)
    )

    /** 14. Two-tier stack: compact lead line on top, 1.35x hero word below with ease-out-back. */
    private fun stackedImpact() = KineticTemplateSpec(
        id = CaptionTemplateId.STACKED_IMPACT,
        displayName = "Stacked Impact",
        font = KineticFont.SANS_BLACK,
        sizeFraction = 0.064f,
        forceUppercase = true,
        signatureAccentArgb = 0xFFFF5A36L,
        activeFill = KineticActiveFill.ACCENT,
        shadowDyFrac = 0.05f,
        shadowBlurFrac = 0.06f,
        shadowAlpha = 0.85f,
        shadowArgb = 0xFF0B0B10L,
        strokeWidthFrac = 0.04f,
        strokeArgb = 0xFF0B0B10L,
        entranceMs = 190f,
        exitMs = 145f,
        staggerMs = 28f,
        entranceCurve = KineticCurve.BACK,
        entranceDyFrac = 0.16f,
        entranceScaleFrom = 0.9f,
        upcomingAlpha = 0.5f,
        pastAlpha = 0.88f,
        activePop = 1.14f,
        beatLiftFrac = 0.05f,
        beatSwayFrac = 0f,
        layoutMode = KineticLayoutMode.HERO_BELOW,
        leadScale = 0.6f,
        heroScale = 1.35f,
        leadDim = 1f
    )

    /** 15. Warm film-cream with halation bloom and sub-1.5px vertical jitter on word change. */
    private fun analogTape() = KineticTemplateSpec(
        id = CaptionTemplateId.ANALOG_TAPE,
        displayName = "Analog Tape",
        font = KineticFont.SANS_MEDIUM,
        sizeFraction = 0.060f,
        letterSpacingEm = 0.03f,
        signaturePrimaryArgb = 0xFFFFF7E6L,
        signatureAccentArgb = 0xFFFFB38AL,
        glowRadiusFrac = 0.5f,
        glowAlpha = 0.55f,
        glowUsesAccent = false,
        glowArgb = 0xFFFF7A45L,
        shadowDyFrac = 0.03f,
        shadowBlurFrac = 0.045f,
        shadowAlpha = 0.6f,
        shadowArgb = 0xFF1A0E05L,
        entranceMs = 200f,
        exitMs = 150f,
        staggerMs = 42f,
        entranceCurve = KineticCurve.SMOOTH,
        entranceDyFrac = 0.10f,
        entranceScaleFrom = 0.97f,
        exitDriftFrac = 0.06f,
        upcomingAlpha = 0.5f,
        pastAlpha = 0.9f,
        activePop = 1.12f,
        beatLiftFrac = 0.02f,
        beatSwayFrac = 0.006f,
        jitterPx = 1.4f,
        fxMask = KineticFx.maskOf(KineticFx.JITTER)
    )

    /** 16. Hollow stroked words that fill solid accent with a lyricPopIn pop when spoken. */
    private fun outlineHollow() = KineticTemplateSpec(
        id = CaptionTemplateId.OUTLINE_HOLLOW,
        displayName = "Outline Hollow",
        font = KineticFont.SANS_BLACK,
        sizeFraction = 0.070f,
        letterSpacingEm = 0.02f,
        forceUppercase = true,
        activeFill = KineticActiveFill.ACCENT,
        glowRadiusFrac = 0.25f,
        glowAlpha = 0.5f,
        strokeWidthFrac = 0.045f,
        entranceMs = 170f,
        exitMs = 140f,
        staggerMs = 34f,
        entranceCurve = KineticCurve.POP,
        entranceDyFrac = 0.10f,
        entranceScaleFrom = 0.85f,
        upcomingAlpha = 0.6f,
        pastAlpha = 0.88f,
        activePop = 1.18f,
        beatLiftFrac = 0.04f,
        beatSwayFrac = 0.01f,
        fxMask = KineticFx.maskOf(KineticFx.HOLLOW)
    )

    /** 17. Continuous sinusoidal word wave, amplitude driven by beatGlow, active word at the crest. */
    private fun waveDance() = KineticTemplateSpec(
        id = CaptionTemplateId.WAVE_DANCE,
        displayName = "Wave Dance",
        font = KineticFont.ROUNDED_BOLD,
        sizeFraction = 0.066f,
        letterSpacingEm = 0.02f,
        signatureAccentArgb = 0xFF5EEAD4L,
        activeFill = KineticActiveFill.ACCENT,
        glowRadiusFrac = 0.22f,
        glowAlpha = 0.5f,
        shadowDyFrac = 0.04f,
        shadowBlurFrac = 0.06f,
        shadowAlpha = 0.6f,
        shadowArgb = 0xFF03120FL,
        entranceMs = 200f,
        exitMs = 145f,
        staggerMs = 40f,
        entranceCurve = KineticCurve.SPRING,
        entranceDyFrac = 0.28f,
        entranceScaleFrom = 0.85f,
        upcomingAlpha = 0.55f,
        pastAlpha = 0.9f,
        activePop = 1.16f,
        beatLiftFrac = 0.03f,
        beatSwayFrac = 0.012f,
        beatGlowGain = 0.8f,
        waveAmpFrac = 0.085f,
        fxMask = KineticFx.maskOf(KineticFx.WAVE)
    )

    /** 18. Active word large and sharp above, the full line cleanly dimmed below. */
    private fun splitFocus() = KineticTemplateSpec(
        id = CaptionTemplateId.SPLIT_FOCUS,
        displayName = "Split Focus",
        font = KineticFont.SANS_BOLD,
        sizeFraction = 0.066f,
        glowRadiusFrac = 0.26f,
        glowAlpha = 0.6f,
        shadowDyFrac = 0.045f,
        shadowBlurFrac = 0.06f,
        shadowAlpha = 0.75f,
        shadowArgb = 0xFF020617L,
        entranceMs = 190f,
        exitMs = 150f,
        staggerMs = 32f,
        entranceCurve = KineticCurve.BACK,
        entranceDyFrac = 0.14f,
        entranceScaleFrom = 0.9f,
        upcomingAlpha = 0.5f,
        pastAlpha = 0.88f,
        activePop = 1.14f,
        beatLiftFrac = 0.035f,
        beatSwayFrac = 0f,
        layoutMode = KineticLayoutMode.HERO_ABOVE,
        leadScale = 0.62f,
        heroScale = 1.5f,
        leadDim = 0.62f
    )

    /** 19. Translucent frosted dark pill with a 1px light border wrapping the line. */
    private fun glassPill() = KineticTemplateSpec(
        id = CaptionTemplateId.GLASS_PILL,
        displayName = "Glass Pill",
        font = KineticFont.SANS_MEDIUM,
        sizeFraction = 0.058f,
        letterSpacingEm = 0.01f,
        activeFill = KineticActiveFill.ACCENT,
        shadowDyFrac = 0.02f,
        shadowBlurFrac = 0.03f,
        shadowAlpha = 0.5f,
        shadowArgb = 0xFF000000L,
        entranceMs = 190f,
        exitMs = 150f,
        staggerMs = 30f,
        entranceCurve = KineticCurve.SMOOTH,
        entranceDyFrac = 0.16f,
        entranceScaleFrom = 0.96f,
        upcomingAlpha = 0.55f,
        pastAlpha = 0.9f,
        activePop = 1.12f,
        beatLiftFrac = 0.02f,
        beatSwayFrac = 0.006f,
        fxMask = KineticFx.maskOf(KineticFx.GLASS)
    )

    /** 20. Intimate lowercase light type, wide airy spacing, silky fade with upward drift. */
    private fun whisperSoft() = KineticTemplateSpec(
        id = CaptionTemplateId.WHISPER_SOFT,
        displayName = "Whisper Soft",
        font = KineticFont.SANS_LIGHT,
        sizeFraction = 0.056f,
        letterSpacingEm = 0.14f,
        forceLowercase = true,
        glowRadiusFrac = 0.22f,
        glowAlpha = 0.35f,
        glowUsesAccent = false,
        glowArgb = 0xFFFFFFFFL,
        shadowDyFrac = 0.02f,
        shadowBlurFrac = 0.05f,
        shadowAlpha = 0.35f,
        shadowArgb = 0xFF000000L,
        entranceMs = 220f,
        exitMs = 160f,
        staggerMs = 60f,
        entranceCurve = KineticCurve.SMOOTH,
        entranceDyFrac = 0.20f,
        entranceScaleFrom = 0.98f,
        exitDriftFrac = 0.12f,
        upcomingAlpha = 0.5f,
        pastAlpha = 0.9f,
        activePop = 1.12f,
        beatLiftFrac = 0.015f,
        beatSwayFrac = 0.006f,
        beatGlowGain = 0.4f
    )
}

/** Registry of all 20 templates plus colour resolution against the user's [CaptionStyle]. */
internal object KineticLyricTemplates {

    private const val DEFAULT_PRIMARY_ARGB: Long = 0xFFFFFFFFL
    private const val DEFAULT_ACCENT_ARGB: Long = 0xFF38BDF8L

    val all: List<KineticTemplateSpec> =
        KineticLyricTemplatesA.templates + KineticLyricTemplatesB.templates

    private val byId: Map<CaptionTemplateId, KineticTemplateSpec> = all.associateBy { it.id }

    fun specFor(id: CaptionTemplateId): KineticTemplateSpec = byId[id] ?: all.first()

    /**
     * A template's signature colour is used only while the style still holds the default
     * colour; any colour the user picked always wins.
     */
    fun resolvePrimaryArgb(spec: KineticTemplateSpec, style: CaptionStyle): Int {
        val signature = spec.signaturePrimaryArgb
        return if (signature != null && style.primaryColorArgb == DEFAULT_PRIMARY_ARGB) {
            signature.toInt()
        } else {
            style.primaryColorArgb.toInt()
        }
    }

    fun resolveAccentArgb(spec: KineticTemplateSpec, style: CaptionStyle): Int {
        val signature = spec.signatureAccentArgb
        return if (signature != null && style.accentColorArgb == DEFAULT_ACCENT_ARGB) {
            signature.toInt()
        } else {
            style.accentColorArgb.toInt()
        }
    }
}
