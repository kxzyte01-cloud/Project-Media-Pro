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
        whisperSoft(),
        codeIdeSpotlight(),
        codeIdeMultiplayer(),
        codeIdeMacro(),
        codeIdeBridge(),
        crimsonCutout(),
        editorialCollage(),
        grungeFlash(),
        mistyWordStack(),
        rgbMonitor(),
        matteWindow(),
        crimsonDomeRain(),
        thermalReceipt(),
        splitFlapBoard(),
        risographOverprint(),
        draftingBlueprint(),
        cassetteJCard(),
        transitLedStrip(),
        singScroll(),
        vinylTurntable3D(),
        chromeMonolith3D(),
        clockworkGear3D(),
        speechCadenceEssay(),
        refractGlassLyric(),
        wireDeskDispatch(),
        kineticRedactReveal(),
        chapterIndexCard(),
        pulseWaveLyric(),
        shutterDragSerif()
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

    private fun codeIdeSpotlight() = KineticTemplateSpec(
        id = CaptionTemplateId.CODE_IDE_SPOTLIGHT,
        displayName = "Code IDE Spotlight",
        font = KineticFont.MONO,
        sizeFraction = 0.061f,
        letterSpacingEm = 0.015f,
        signaturePrimaryArgb = 0xFFEAECEFL,
        signatureAccentArgb = 0xFFFF1E2DL,
        glowRadiusFrac = 0.24f,
        glowAlpha = 0.45f,
        entranceMs = 195f,
        exitMs = 150f,
        activePop = 1.13f,
        upcomingAlpha = 0.48f,
        pastAlpha = 0.88f,
        fxMask = KineticFx.maskOf(KineticFx.TYPEWRITER, KineticFx.HEADLIGHT)
    )

    private fun codeIdeMultiplayer() = KineticTemplateSpec(
        id = CaptionTemplateId.CODE_IDE_MULTIPLAYER,
        displayName = "Code IDE Multiplayer",
        font = KineticFont.MONO,
        sizeFraction = 0.062f,
        letterSpacingEm = 0.02f,
        signaturePrimaryArgb = 0xFFEAECEFL,
        signatureAccentArgb = 0xFF7EC8D4L,
        glowRadiusFrac = 0.22f,
        glowAlpha = 0.42f,
        entranceMs = 190f,
        exitMs = 148f,
        activePop = 1.14f,
        upcomingAlpha = 0.50f,
        pastAlpha = 0.87f,
        fxMask = KineticFx.maskOf(KineticFx.TYPEWRITER, KineticFx.RGB_SPLIT)
    )

    private fun codeIdeMacro() = KineticTemplateSpec(
        id = CaptionTemplateId.CODE_IDE_MACRO,
        displayName = "Code IDE Macro",
        font = KineticFont.MONO,
        sizeFraction = 0.064f,
        letterSpacingEm = 0.01f,
        signaturePrimaryArgb = 0xFFEAECEFL,
        signatureAccentArgb = 0xFFF4B840L,
        glowRadiusFrac = 0.28f,
        glowAlpha = 0.52f,
        entranceMs = 205f,
        exitMs = 155f,
        activePop = 1.12f,
        upcomingAlpha = 0.46f,
        pastAlpha = 0.86f,
        fxMask = KineticFx.maskOf(KineticFx.TYPEWRITER, KineticFx.SINE_FLOAT)
    )

    private fun codeIdeBridge() = KineticTemplateSpec(
        id = CaptionTemplateId.CODE_IDE_BRIDGE,
        displayName = "Code IDE Bridge 3D",
        font = KineticFont.MONO,
        sizeFraction = 0.063f,
        letterSpacingEm = 0.025f,
        signaturePrimaryArgb = 0xFFEAECEFL,
        signatureAccentArgb = 0xFFFF5500L,
        glowRadiusFrac = 0.30f,
        glowAlpha = 0.55f,
        entranceMs = 200f,
        exitMs = 152f,
        activePop = 1.15f,
        upcomingAlpha = 0.47f,
        pastAlpha = 0.89f,
        fxMask = KineticFx.maskOf(KineticFx.TYPEWRITER, KineticFx.MOTION_ECHO)
    )

    private fun crimsonCutout() = KineticTemplateSpec(
        id = CaptionTemplateId.CRIMSON_CUTOUT,
        displayName = "Crimson Cutout",
        font = KineticFont.SANS_BLACK,
        sizeFraction = 0.082f,
        letterSpacingEm = -0.02f,
        forceUppercase = true,
        signaturePrimaryArgb = 0xFFE81010L,
        signatureAccentArgb = 0xFFFF3030L,
        entranceMs = 165f,
        exitMs = 135f,
        activePop = 1.17f,
        upcomingAlpha = 0.52f,
        pastAlpha = 0.90f,
        fxMask = KineticFx.maskOf(KineticFx.HARD_SHADOW)
    )

    private fun editorialCollage() = KineticTemplateSpec(
        id = CaptionTemplateId.EDITORIAL_COLLAGE,
        displayName = "Editorial Collage",
        font = KineticFont.SERIF,
        sizeFraction = 0.068f,
        letterSpacingEm = 0.01f,
        signaturePrimaryArgb = 0xFFEAEAD2L,
        signatureAccentArgb = 0xFFFF148EL,
        glowRadiusFrac = 0.25f,
        glowAlpha = 0.48f,
        tiltDeg = 1.5f,
        entranceMs = 175f,
        exitMs = 140f,
        activePop = 1.16f,
        upcomingAlpha = 0.54f,
        pastAlpha = 0.90f,
        fxMask = KineticFx.maskOf(KineticFx.ALT_TILT, KineticFx.MARKER)
    )

    private fun grungeFlash() = KineticTemplateSpec(
        id = CaptionTemplateId.GRUNGE_FLASH,
        displayName = "Grunge Flash",
        font = KineticFont.CONDENSED_BOLD,
        sizeFraction = 0.084f,
        letterSpacingEm = -0.03f,
        forceUppercase = true,
        signaturePrimaryArgb = 0xFFF6F6F6L,
        signatureAccentArgb = 0xFF94A3B8L,
        jitterPx = 1.2f,
        entranceMs = 162f,
        exitMs = 132f,
        activePop = 1.18f,
        upcomingAlpha = 0.50f,
        pastAlpha = 0.91f,
        fxMask = KineticFx.maskOf(KineticFx.JITTER)
    )

    private fun mistyWordStack() = KineticTemplateSpec(
        id = CaptionTemplateId.MISTY_WORD_STACK,
        displayName = "Misty Word Stack",
        font = KineticFont.SANS_LIGHT,
        sizeFraction = 0.060f,
        letterSpacingEm = 0.03f,
        signaturePrimaryArgb = 0xFFD0DADAL,
        signatureAccentArgb = 0xFF5A6B66L,
        entranceMs = 212f,
        exitMs = 158f,
        activePop = 1.12f,
        upcomingAlpha = 0.48f,
        pastAlpha = 0.88f,
        fxMask = KineticFx.maskOf(KineticFx.SINE_FLOAT)
    )

    private fun rgbMonitor() = KineticTemplateSpec(
        id = CaptionTemplateId.RGB_MONITOR,
        displayName = "RGB Monitor",
        font = KineticFont.SANS_BOLD,
        sizeFraction = 0.065f,
        letterSpacingEm = -0.025f,
        signaturePrimaryArgb = 0xFFF2F2EEL,
        signatureAccentArgb = 0xFF0EE0D8L,
        entranceMs = 168f,
        exitMs = 138f,
        activePop = 1.15f,
        upcomingAlpha = 0.55f,
        pastAlpha = 0.91f,
        fxMask = KineticFx.maskOf(KineticFx.RGB_SPLIT, KineticFx.HOLLOW)
    )

    private fun matteWindow() = KineticTemplateSpec(
        id = CaptionTemplateId.MATTE_WINDOW,
        displayName = "Matte Window",
        font = KineticFont.SANS_BLACK,
        sizeFraction = 0.086f,
        letterSpacingEm = 0.02f,
        forceUppercase = true,
        signaturePrimaryArgb = 0xFFFFFFFFL,
        signatureAccentArgb = 0xFFF59E0BL,
        entranceMs = 185f,
        exitMs = 146f,
        activePop = 1.13f,
        upcomingAlpha = 0.50f,
        pastAlpha = 0.89f,
        fxMask = KineticFx.maskOf(KineticFx.HEADLIGHT)
    )

    private fun crimsonDomeRain() = KineticTemplateSpec(
        id = CaptionTemplateId.CRIMSON_DOME_RAIN,
        displayName = "Crimson Dome Rain",
        font = KineticFont.CONDENSED_BOLD,
        sizeFraction = 0.076f,
        letterSpacingEm = -0.015f,
        forceUppercase = true,
        signaturePrimaryArgb = 0xFFFFFFFFL,
        signatureAccentArgb = 0xFFFF1E1EL,
        glowRadiusFrac = 0.32f,
        glowAlpha = 0.58f,
        entranceMs = 200f,
        exitMs = 152f,
        activePop = 1.14f,
        upcomingAlpha = 0.48f,
        pastAlpha = 0.89f,
        layoutMode = KineticLayoutMode.HERO_BELOW,
        leadScale = 0.68f,
        heroScale = 1.42f,
        fxMask = KineticFx.maskOf(KineticFx.HOLLOW, KineticFx.HEADLIGHT)
    )

    private fun thermalReceipt() = KineticTemplateSpec(
        id = CaptionTemplateId.THERMAL_RECEIPT,
        displayName = "Thermal Receipt",
        font = KineticFont.MONO,
        sizeFraction = 0.056f,
        letterSpacingEm = 0.04f,
        forceUppercase = true,
        signaturePrimaryArgb = 0xFFF4EFE6L,
        signatureAccentArgb = 0xFFD92D20L,
        entranceMs = 166f,
        exitMs = 136f,
        activePop = 1.15f,
        upcomingAlpha = 0.46f,
        pastAlpha = 0.88f,
        fxMask = KineticFx.maskOf(KineticFx.TYPEWRITER, KineticFx.JITTER)
    )

    private fun splitFlapBoard() = KineticTemplateSpec(
        id = CaptionTemplateId.SPLIT_FLAP_BOARD,
        displayName = "Split Flap Board",
        font = KineticFont.CONDENSED_BOLD,
        sizeFraction = 0.068f,
        letterSpacingEm = 0.05f,
        forceUppercase = true,
        signaturePrimaryArgb = 0xFFFDE68AL,
        signatureAccentArgb = 0xFFF59E0BL,
        entranceMs = 178f,
        exitMs = 142f,
        activePop = 1.14f,
        upcomingAlpha = 0.48f,
        pastAlpha = 0.87f,
        fxMask = KineticFx.maskOf(KineticFx.SWEEP, KineticFx.JITTER)
    )

    private fun risographOverprint() = KineticTemplateSpec(
        id = CaptionTemplateId.RISOGRAPH_OVERPRINT,
        displayName = "Risograph Overprint",
        font = KineticFont.SANS_BLACK,
        sizeFraction = 0.082f,
        letterSpacingEm = -0.02f,
        forceUppercase = true,
        signaturePrimaryArgb = 0xFFFFFBF2L,
        signatureAccentArgb = 0xFFFF3D8BL,
        entranceMs = 172f,
        exitMs = 140f,
        activePop = 1.16f,
        upcomingAlpha = 0.50f,
        pastAlpha = 0.90f,
        fxMask = KineticFx.maskOf(KineticFx.RGB_SPLIT, KineticFx.HEADLIGHT)
    )

    private fun draftingBlueprint() = KineticTemplateSpec(
        id = CaptionTemplateId.DRAFTING_BLUEPRINT,
        displayName = "Drafting Blueprint",
        font = KineticFont.CONDENSED_BOLD,
        sizeFraction = 0.064f,
        letterSpacingEm = 0.06f,
        forceUppercase = true,
        signaturePrimaryArgb = 0xFFF0F7FFL,
        signatureAccentArgb = 0xFFFBBF24L,
        entranceMs = 188f,
        exitMs = 148f,
        activePop = 1.13f,
        upcomingAlpha = 0.49f,
        pastAlpha = 0.89f,
        fxMask = KineticFx.maskOf(KineticFx.HOLLOW, KineticFx.TYPEWRITER)
    )

    private fun cassetteJCard() = KineticTemplateSpec(
        id = CaptionTemplateId.CASSETTE_JCARD,
        displayName = "Cassette J-Card",
        font = KineticFont.CONDENSED_BOLD,
        sizeFraction = 0.062f,
        letterSpacingEm = 0.01f,
        forceUppercase = true,
        signaturePrimaryArgb = 0xFFEFECE4L,
        signatureAccentArgb = 0xFFD9381EL,
        entranceMs = 182f,
        exitMs = 144f,
        activePop = 1.14f,
        upcomingAlpha = 0.47f,
        pastAlpha = 0.86f,
        fxMask = KineticFx.maskOf(KineticFx.SWEEP, KineticFx.GLASS)
    )

    private fun transitLedStrip() = KineticTemplateSpec(
        id = CaptionTemplateId.TRANSIT_LED_STRIP,
        displayName = "Transit Signal",
        font = KineticFont.SANS_BOLD,
        sizeFraction = 0.063f,
        letterSpacingEm = 0.02f,
        signaturePrimaryArgb = 0xFFF8FAFCL,
        signatureAccentArgb = 0xFF10B981L,
        entranceMs = 164f,
        exitMs = 135f,
        activePop = 1.15f,
        upcomingAlpha = 0.52f,
        pastAlpha = 0.91f,
        fxMask = KineticFx.maskOf(KineticFx.GLASS, KineticFx.HEADLIGHT)
    )

    private fun singScroll() = KineticTemplateSpec(
        id = CaptionTemplateId.SING_SCROLL,
        displayName = "Sing Scroll",
        font = KineticFont.SANS_BOLD,
        sizeFraction = 0.056f,
        letterSpacingEm = 0.01f,
        signaturePrimaryArgb = 0xFFFFFFFFL,
        signatureAccentArgb = 0xFFE2E8F0L,
        entranceMs = 210f,
        exitMs = 155f,
        activePop = 1.12f,
        upcomingAlpha = 0.45f,
        pastAlpha = 0.92f,
        entranceCurve = KineticCurve.SMOOTH,
        fxMask = KineticFx.maskOf(KineticFx.SWEEP)
    )

    private fun vinylTurntable3D() = KineticTemplateSpec(
        id = CaptionTemplateId.VINYL_TURNTABLE_3D,
        displayName = "Vinyl Turntable 3D",
        font = KineticFont.SERIF,
        sizeFraction = 0.067f,
        letterSpacingEm = 0.015f,
        signaturePrimaryArgb = 0xFFFFFBEBL,
        signatureAccentArgb = 0xFFF59E0BL,
        entranceMs = 205f,
        exitMs = 152f,
        activePop = 1.14f,
        upcomingAlpha = 0.48f,
        pastAlpha = 0.88f,
        entranceCurve = KineticCurve.SMOOTH,
        fxMask = KineticFx.maskOf(KineticFx.HEADLIGHT, KineticFx.SWEEP)
    )

    private fun chromeMonolith3D() = KineticTemplateSpec(
        id = CaptionTemplateId.CHROME_MONOLITH_3D,
        displayName = "Chrome Monolith 3D",
        font = KineticFont.SANS_BLACK,
        sizeFraction = 0.071f,
        letterSpacingEm = 0.045f,
        forceUppercase = true,
        signaturePrimaryArgb = 0xFFF8FAFCL,
        signatureAccentArgb = 0xFF38BDF8L,
        entranceMs = 178f,
        exitMs = 142f,
        activePop = 1.16f,
        upcomingAlpha = 0.50f,
        pastAlpha = 0.90f,
        entranceCurve = KineticCurve.SPRING,
        fxMask = KineticFx.maskOf(KineticFx.GRADIENT_FILL, KineticFx.GLASS)
    )

    private fun clockworkGear3D() = KineticTemplateSpec(
        id = CaptionTemplateId.CLOCKWORK_GEAR_3D,
        displayName = "Clockwork Gear 3D",
        font = KineticFont.CONDENSED_BOLD,
        sizeFraction = 0.069f,
        letterSpacingEm = 0.035f,
        forceUppercase = true,
        signaturePrimaryArgb = 0xFFFFFBEBL,
        signatureAccentArgb = 0xFFF59E0BL,
        entranceMs = 166f,
        exitMs = 136f,
        activePop = 1.15f,
        upcomingAlpha = 0.52f,
        pastAlpha = 0.91f,
        entranceCurve = KineticCurve.BACK,
        fxMask = KineticFx.maskOf(KineticFx.HARD_SHADOW, KineticFx.MOTION_ECHO)
    )

    private fun speechCadenceEssay() = KineticTemplateSpec(
        id = CaptionTemplateId.SPEECH_CADENCE_ESSAY,
        displayName = "Speech Cadence Essay",
        font = KineticFont.SERIF,
        sizeFraction = 0.056f,
        letterSpacingEm = 0.015f,
        signaturePrimaryArgb = 0xFFFFFBF5L,
        signatureAccentArgb = 0xFFF59E0BL,
        entranceMs = 165f,
        exitMs = 132f,
        activePop = 1.14f,
        upcomingAlpha = 0.45f,
        pastAlpha = 0.86f,
        entranceCurve = KineticCurve.SMOOTH,
        fxMask = KineticFx.maskOf(KineticFx.HARD_SHADOW)
    )

    private fun refractGlassLyric() = KineticTemplateSpec(
        id = CaptionTemplateId.REFRACT_GLASS_LYRIC,
        displayName = "Refract Glass Lyric",
        font = KineticFont.SANS_MEDIUM,
        sizeFraction = 0.048f,
        letterSpacingEm = 0.02f,
        signaturePrimaryArgb = 0xFFFFFFFFL,
        signatureAccentArgb = 0xFF67E8F9L,
        entranceMs = 168f,
        exitMs = 135f,
        activePop = 1.12f,
        upcomingAlpha = 0.52f,
        pastAlpha = 0.85f,
        entranceCurve = KineticCurve.SMOOTH,
        fxMask = KineticFx.maskOf(KineticFx.GLASS, KineticFx.GRADIENT_FILL)
    )

    private fun wireDeskDispatch() = KineticTemplateSpec(
        id = CaptionTemplateId.WIRE_DESK_DISPATCH,
        displayName = "Wire Desk Dispatch",
        font = KineticFont.SANS_BOLD,
        sizeFraction = 0.050f,
        letterSpacingEm = 0.018f,
        signaturePrimaryArgb = 0xFFF8FAFCL,
        signatureAccentArgb = 0xFFF97316L,
        entranceMs = 164f,
        exitMs = 134f,
        activePop = 1.13f,
        upcomingAlpha = 0.48f,
        pastAlpha = 0.88f,
        entranceCurve = KineticCurve.SMOOTH,
        fxMask = KineticFx.maskOf(KineticFx.SWEEP, KineticFx.HARD_SHADOW)
    )

    private fun kineticRedactReveal() = KineticTemplateSpec(
        id = CaptionTemplateId.KINETIC_REDACT_REVEAL,
        displayName = "Kinetic Redact Reveal",
        font = KineticFont.CONDENSED_BOLD,
        sizeFraction = 0.055f,
        letterSpacingEm = 0.035f,
        forceUppercase = true,
        signaturePrimaryArgb = 0xFFF1F5F9L,
        signatureAccentArgb = 0xFFEAB308L,
        entranceMs = 162f,
        exitMs = 132f,
        activePop = 1.15f,
        upcomingAlpha = 0.46f,
        pastAlpha = 0.90f,
        entranceCurve = KineticCurve.POP,
        fxMask = KineticFx.maskOf(KineticFx.HARD_SHADOW, KineticFx.SWEEP)
    )

    private fun chapterIndexCard() = KineticTemplateSpec(
        id = CaptionTemplateId.CHAPTER_INDEX_CARD,
        displayName = "Chapter Index Card",
        font = KineticFont.SANS_LIGHT,
        sizeFraction = 0.052f,
        letterSpacingEm = 0.012f,
        signaturePrimaryArgb = 0xFFFFFFFFL,
        signatureAccentArgb = 0xFF38BDF8L,
        entranceMs = 166f,
        exitMs = 136f,
        activePop = 1.13f,
        upcomingAlpha = 0.47f,
        pastAlpha = 0.89f,
        entranceCurve = KineticCurve.CUBIC,
        fxMask = KineticFx.maskOf(KineticFx.HARD_SHADOW, KineticFx.MARKER)
    )

    private fun pulseWaveLyric() = KineticTemplateSpec(
        id = CaptionTemplateId.PULSE_WAVE_LYRIC,
        displayName = "Pulse Wave Lyric",
        font = KineticFont.ROUNDED_BOLD,
        sizeFraction = 0.051f,
        letterSpacingEm = 0.022f,
        signaturePrimaryArgb = 0xFFF8FAFCL,
        signatureAccentArgb = 0xFF34D399L,
        entranceMs = 170f,
        exitMs = 138f,
        activePop = 1.14f,
        upcomingAlpha = 0.50f,
        pastAlpha = 0.87f,
        entranceCurve = KineticCurve.SPRING,
        fxMask = KineticFx.maskOf(KineticFx.WAVE, KineticFx.SINE_FLOAT)
    )

    private fun shutterDragSerif() = KineticTemplateSpec(
        id = CaptionTemplateId.SHUTTER_DRAG_SERIF,
        displayName = "Shutter Drag Serif",
        font = KineticFont.SERIF,
        sizeFraction = 0.052f,
        letterSpacingEm = 0.015f,
        signaturePrimaryArgb = 0xFFFFF6E5L,
        signatureAccentArgb = 0xFFFFB443L,
        entranceMs = 185f,
        exitMs = 160f,
        activePop = 1.12f,
        upcomingAlpha = 0.45f,
        pastAlpha = 0.92f,
        entranceCurve = KineticCurve.CUBIC,
        fxMask = KineticFx.maskOf(KineticFx.MOTION_ECHO, KineticFx.HARD_SHADOW)
    )
}

/** Registry of all 47 templates plus colour resolution against the user's [CaptionStyle]. */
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
