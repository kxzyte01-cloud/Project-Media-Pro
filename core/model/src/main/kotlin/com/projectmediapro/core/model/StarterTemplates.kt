package com.projectmediapro.core.model

object StarterTemplates {
    const val MUSIC_LYRICS_REEL_ID = "starter-music-lyrics-reel"
    const val AESTHETIC_LYRIC_SQUARE_ID = "starter-aesthetic-lyric-square"
    const val YOUTUBE_INTRO_OUTRO_ID = "starter-youtube-intro-outro"
    const val QUICK_BEAT_MONTAGE_ID = "starter-quick-beat-montage"
    const val MISTY_KINETIC_LYRICS_ID = "starter-misty-kinetic-lyrics"
    const val SUNSET_MASK_MONTAGE_ID = "starter-sunset-mask-montage"
    const val CRIMSON_ZINE_EDIT_ID = "starter-crimson-zine-edit"
    const val COLD_INVERT_EDIT_ID = "starter-cold-invert-edit"
    const val CODE_POEM_EDIT_ID = "starter-code-poem-edit"
    const val BLACKOUT_LYRICS_16_9_ID = "starter-blackout-lyrics-16-9"
    const val VERTICAL_FACECAM_GAMEPLAY_ID = "starter-vertical-facecam-gameplay"

    fun all(): List<Template> = listOf(
        softGlowLyrics(), retroSquare(), cinemaWide(), rhythmCut(), kineticPop(),
        goldenHour(), editorialSerif(), neonPulse(), cyberNeon(), minimalClean(),
        facecamGameplay(),
    )

    fun findById(id: String): Template? = all().firstOrNull { it.id == id }

    private fun softGlowLyrics(): Template = Template(
        id = MUSIC_LYRICS_REEL_ID, name = "Soft Glow Lyrics",
        description = "Vertical lyrics edit with 3 clip slots, Soft Glow grade, song track, and cover overlay.",
        canvasAspect = CanvasAspect.RATIO_9_16, canvasBackground = CanvasBackground.BLACK, updatedAt = 0L,
        slots = listOf(
            Slot(id = "slr-in", label = "Intro", requiredType = TrackType.VIDEO, role = SlotRole.INTRO, isReplaceable = false),
            Slot(id = "slr-v1", label = "Hook Clip", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.DREAMY_GLOW, transitionIn = ClipTransition.FADE_BLACK, fadeInMs = 350L)),
            Slot(id = "slr-v2", label = "Verse Clip", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.DREAMY_GLOW, transitionIn = ClipTransition.ZOOM_IN, fadeInMs = 300L)),
            Slot(id = "slr-v3", label = "Drop Clip", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.DREAMY_GLOW, transitionIn = ClipTransition.WHIP_LEFT, fadeInMs = 300L)),
            Slot(id = "slr-out", label = "Outro", requiredType = TrackType.VIDEO, role = SlotRole.OUTRO, isReplaceable = false),
            Slot(id = "slr-a1", label = "Song Track", requiredType = TrackType.AUDIO, role = SlotRole.AUDIO, isReplaceable = true, audioEnhance = AudioEnhanceConfig(eqPreset = AudioEqPreset.STUDIO_WARMTH)),
            Slot(id = "slr-ov1", label = "Cover Art", requiredType = TrackType.OVERLAY, role = SlotRole.OVERLAY, isReplaceable = true, durationMs = TemplateBuilder.DEFAULT_OVERLAY_DURATION_MS, overlayStyle = OverlayVisualStyle(cornerRadiusFraction = 0.14f, opacity = 0.94f)),
        ),
    )

    private fun retroSquare(): Template = Template(
        id = AESTHETIC_LYRIC_SQUARE_ID, name = "Retro Square",
        description = "Square retro-film music edit with 2 background clips and warm Lo-Fi radio audio.",
        canvasAspect = CanvasAspect.RATIO_1_1, canvasBackground = CanvasBackground.BLACK, updatedAt = 0L,
        slots = listOf(
            Slot(id = "sls-in", label = "Intro", requiredType = TrackType.VIDEO, role = SlotRole.INTRO, isReplaceable = false),
            Slot(id = "sls-v1", label = "Background 1", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.RETRO_FILM, transitionIn = ClipTransition.FADE_BLACK, fadeInMs = 400L)),
            Slot(id = "sls-v2", label = "Background 2", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.RETRO_FILM, transitionIn = ClipTransition.FADE_BLACK, fadeInMs = 400L)),
            Slot(id = "sls-out", label = "Outro", requiredType = TrackType.VIDEO, role = SlotRole.OUTRO, isReplaceable = false),
            Slot(id = "sls-a1", label = "Song Track", requiredType = TrackType.AUDIO, role = SlotRole.AUDIO, isReplaceable = true, audioEnhance = AudioEnhanceConfig(eqPreset = AudioEqPreset.LOFI_RADIO)),
        ),
    )

    private fun cinemaWide(): Template = Template(
        id = YOUTUBE_INTRO_OUTRO_ID, name = "Cinema Wide",
        description = "Widescreen cinema format with locked intro/outro, vocal clarity EQ, and auto-ducking music.",
        canvasAspect = CanvasAspect.RATIO_16_9, canvasBackground = CanvasBackground.BLACK, updatedAt = 0L,
        slots = listOf(
            Slot(id = "syt-in", label = "Intro", requiredType = TrackType.VIDEO, role = SlotRole.INTRO, isReplaceable = false),
            Slot(id = "syt-v1", label = "Video 1", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.CINEMA, transitionIn = ClipTransition.FADE_BLACK, fadeInMs = 350L), audioEnhance = AudioEnhanceConfig(eqPreset = AudioEqPreset.VOCAL_CLARITY, noiseGateEnabled = true)),
            Slot(id = "syt-v2", label = "Video 2", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.CINEMA, transitionIn = ClipTransition.SLIDE_UP, fadeInMs = 300L), audioEnhance = AudioEnhanceConfig(eqPreset = AudioEqPreset.VOCAL_CLARITY, noiseGateEnabled = true)),
            Slot(id = "syt-out", label = "Outro", requiredType = TrackType.VIDEO, role = SlotRole.OUTRO, isReplaceable = false),
            Slot(id = "syt-a1", label = "Audio 1", requiredType = TrackType.AUDIO, role = SlotRole.AUDIO, isReplaceable = true, audioEnhance = AudioEnhanceConfig(eqPreset = AudioEqPreset.STUDIO_WARMTH, autoDuckMusicEnabled = true)),
            Slot(id = "syt-a2", label = "Audio 2", requiredType = TrackType.AUDIO, role = SlotRole.AUDIO, isReplaceable = true, audioEnhance = AudioEnhanceConfig(autoDuckMusicEnabled = true)),
        ),
    )

    private fun rhythmCut(): Template = Template(
        id = QUICK_BEAT_MONTAGE_ID, name = "Rhythm Cut",
        description = "Fast 4-clip vertical montage with Whip/Zoom transitions, speed ramps, and Bass Boost beat track.",
        canvasAspect = CanvasAspect.RATIO_9_16, canvasBackground = CanvasBackground.BLACK, soundReactiveEnabled = true, updatedAt = 0L,
        slots = listOf(
            Slot(id = "sqm-in", label = "Intro", requiredType = TrackType.VIDEO, role = SlotRole.INTRO, isReplaceable = false),
            Slot(id = "sqm-v1", label = "Clip 1", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.VIVID, transitionIn = ClipTransition.ZOOM_IN, fadeInMs = 250L), speedRamp = SpeedRampPreset.MONTAGE),
            Slot(id = "sqm-v2", label = "Clip 2", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.VIVID, transitionIn = ClipTransition.WHIP_LEFT, fadeInMs = 250L), speedRamp = SpeedRampPreset.JUMP_CUT),
            Slot(id = "sqm-v3", label = "Clip 3", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.VIVID, transitionIn = ClipTransition.WHIP_RIGHT, fadeInMs = 250L), speedRamp = SpeedRampPreset.MONTAGE),
            Slot(id = "sqm-v4", label = "Clip 4", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.VIVID, transitionIn = ClipTransition.ZOOM_OUT, fadeInMs = 250L), speedRamp = SpeedRampPreset.HERO),
            Slot(id = "sqm-out", label = "Outro", requiredType = TrackType.VIDEO, role = SlotRole.OUTRO, isReplaceable = false),
            Slot(id = "sqm-a1", label = "Beat Track", requiredType = TrackType.AUDIO, role = SlotRole.AUDIO, isReplaceable = true, audioEnhance = AudioEnhanceConfig(eqPreset = AudioEqPreset.BASS_BOOST)),
        ),
    )

    private fun kineticPop(): Template = Template(
        id = MISTY_KINETIC_LYRICS_ID, name = "Kinetic Pop",
        description = "Aerial or nature clip with Misty Moss LUT, warm studio audio, and kinetic typography.",
        canvasAspect = CanvasAspect.RATIO_9_16, canvasBackground = CanvasBackground.BLACK, captionStyleJson = "{\"templateId\":\"KINETIC_POP\"}", updatedAt = 0L,
        slots = listOf(
            Slot(id = "smk-v1", label = "Aerial / Nature Clip", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.MISTY_MOSS, transitionIn = ClipTransition.FADE_BLACK, fadeInMs = 450L)),
            Slot(id = "smk-a1", label = "Song Track", requiredType = TrackType.AUDIO, role = SlotRole.AUDIO, isReplaceable = true, audioEnhance = AudioEnhanceConfig(eqPreset = AudioEqPreset.STUDIO_WARMTH)),
        ),
    )

    private fun goldenHour(): Template = Template(
        id = SUNSET_MASK_MONTAGE_ID, name = "Golden Hour",
        description = "Golden Sunset LUT, video-through-text intro, 4 sky montage cuts with Whip/Zoom transitions, and Bass Boost.",
        canvasAspect = CanvasAspect.RATIO_9_16, canvasBackground = CanvasBackground.BLACK, captionStyleJson = "{\"templateId\":\"CINEMA_ANAMORPHIC\"}", updatedAt = 0L,
        slots = listOf(
            Slot(id = "ssm-v1", label = "Text Mask Clip (Clouds)", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.GOLDEN_SUNSET, transitionIn = ClipTransition.FADE_BLACK, fadeInMs = 350L)),
            Slot(id = "ssm-v2", label = "Montage Shot 1", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.GOLDEN_SUNSET, transitionIn = ClipTransition.ZOOM_IN, fadeInMs = 250L)),
            Slot(id = "ssm-v3", label = "Montage Shot 2", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.GOLDEN_SUNSET, transitionIn = ClipTransition.WHIP_LEFT, fadeInMs = 250L)),
            Slot(id = "ssm-v4", label = "Montage Shot 3", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.GOLDEN_SUNSET, transitionIn = ClipTransition.WHIP_RIGHT, fadeInMs = 250L)),
            Slot(id = "ssm-v5", label = "Montage Shot 4", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.GOLDEN_SUNSET, transitionIn = ClipTransition.ZOOM_OUT, fadeInMs = 250L)),
            Slot(id = "ssm-a1", label = "Song Track", requiredType = TrackType.AUDIO, role = SlotRole.AUDIO, isReplaceable = true, audioEnhance = AudioEnhanceConfig(eqPreset = AudioEqPreset.BASS_BOOST)),
        ),
    )

    private fun editorialSerif(): Template = Template(
        id = CRIMSON_ZINE_EDIT_ID, name = "Editorial Serif",
        description = "Crimson Mood LUT, multiply paper overlay, and editorial serif typography.",
        canvasAspect = CanvasAspect.RATIO_9_16, canvasBackground = CanvasBackground.BLACK, captionStyleJson = "{\"templateId\":\"EDITORIAL_SERIF\"}", updatedAt = 0L,
        slots = listOf(
            Slot(id = "scz-v1", label = "Sketch / Art Backdrop", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.CRIMSON_MOOD, transitionIn = ClipTransition.FADE_BLACK, fadeInMs = 400L)),
            Slot(id = "scz-a1", label = "Song Track", requiredType = TrackType.AUDIO, role = SlotRole.AUDIO, isReplaceable = true, audioEnhance = AudioEnhanceConfig(eqPreset = AudioEqPreset.STUDIO_WARMTH)),
            Slot(id = "scz-ov1", label = "Paper / Sketch Overlay", requiredType = TrackType.OVERLAY, role = SlotRole.OVERLAY, isReplaceable = true, durationMs = TemplateBuilder.DEFAULT_OVERLAY_DURATION_MS, overlayStyle = OverlayVisualStyle(blendMode = OverlayBlendMode.MULTIPLY, opacity = 0.85f)),
        ),
    )

    private fun neonPulse(): Template = Template(
        id = COLD_INVERT_EDIT_ID, name = "Neon Pulse",
        description = "High-contrast Noir strobe lyric edit with sound-reactive pulse and neon typography.",
        canvasAspect = CanvasAspect.RATIO_9_16, canvasBackground = CanvasBackground.BLACK, soundReactiveEnabled = true, captionStyleJson = "{\"templateId\":\"NEON_PULSE\"}", updatedAt = 0L,
        slots = listOf(
            Slot(id = "sci-v1", label = "Backdrop Clip", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.NOIR_PUNCH, transitionIn = ClipTransition.FADE_WHITE, fadeInMs = 200L)),
            Slot(id = "sci-a1", label = "Song Track", requiredType = TrackType.AUDIO, role = SlotRole.AUDIO, isReplaceable = true, audioEnhance = AudioEnhanceConfig(eqPreset = AudioEqPreset.BASS_BOOST)),
        ),
    )

    private fun cyberNeon(): Template = Template(
        id = CODE_POEM_EDIT_ID, name = "Cyber Neon",
        description = "Dark-room Cyber Neon IDE lyric edit with monospace code typography.",
        canvasAspect = CanvasAspect.RATIO_9_16, canvasBackground = CanvasBackground.BLACK, captionStyleJson = "{\"templateId\":\"TYPEWRITER_MONO\"}", updatedAt = 0L,
        slots = listOf(
            Slot(id = "scp-v1", label = "Dark Ambient Backdrop", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.CYBER_NEON, transitionIn = ClipTransition.FADE_BLACK, fadeInMs = 350L)),
            Slot(id = "scp-a1", label = "Song Track", requiredType = TrackType.AUDIO, role = SlotRole.AUDIO, isReplaceable = true, audioEnhance = AudioEnhanceConfig(eqPreset = AudioEqPreset.LOFI_RADIO)),
        ),
    )

    private fun minimalClean(): Template = Template(
        id = BLACKOUT_LYRICS_16_9_ID, name = "Minimal Clean",
        description = "Pure black 16:9 canvas with Noir contrast and crisp white kinetic lyrics.",
        canvasAspect = CanvasAspect.RATIO_16_9, canvasBackground = CanvasBackground.BLACK, captionStyleJson = "{\"templateId\":\"MINIMAL_STUDIO\"}", updatedAt = 0L,
        slots = listOf(
            Slot(id = "sbl-v1", label = "Black / Ambient Clip", requiredType = TrackType.VIDEO, role = SlotRole.MAIN_VIDEO, isReplaceable = true, visualEffects = ClipVisualEffects(filter = VideoFilterPreset.NOIR_PUNCH, transitionIn = ClipTransition.FADE_BLACK, fadeInMs = 350L)),
            Slot(id = "sbl-a1", label = "Song Track", requiredType = TrackType.AUDIO, role = SlotRole.AUDIO, isReplaceable = true, audioEnhance = AudioEnhanceConfig(eqPreset = AudioEqPreset.STUDIO_WARMTH)),
        ),
    )

    private fun facecamGameplay(): Template = Template(
        id = VERTICAL_FACECAM_GAMEPLAY_ID,
        name = "Facecam Gameplay",
        description = "Vertical 9:16 Shorts & Reels layout with blurred-fill gameplay, framed Facecam PiP mask, auto-ducked music, and editable hook & handle.",
        canvasAspect = CanvasAspect.RATIO_9_16,
        canvasBackground = CanvasBackground.BLURRED_FILL,
        captionStyleJson = "{\"templateId\":\"KINETIC_POP\"}",
        updatedAt = 0L,
        variables = listOf(
            TemplateVariable(
                key = "hook_title",
                label = "Hook Headline",
                defaultValue = "INSANE CLUTCH!",
                maxLength = 42,
            ),
            TemplateVariable(
                key = "creator_handle",
                label = "Creator Handle",
                defaultValue = "@YourChannel",
                maxLength = 32,
            ),
        ),
        slots = listOf(
            Slot(
                id = "fg-v1",
                label = "Gameplay Clip",
                requiredType = TrackType.VIDEO,
                role = SlotRole.MAIN_VIDEO,
                isReplaceable = true,
                volume = 0.70f,
                visualEffects = ClipVisualEffects(
                    filter = VideoFilterPreset.VIVID,
                    transitionIn = ClipTransition.FADE_BLACK,
                    fadeInMs = 250L,
                ),
                audioEnhance = AudioEnhanceConfig(eqPreset = AudioEqPreset.STUDIO_WARMTH),
            ),
            Slot(
                id = "fg-ov1",
                label = "Facecam Video (PiP)",
                requiredType = TrackType.OVERLAY,
                role = SlotRole.OVERLAY,
                isReplaceable = true,
                isVideo = true,
                durationMs = 0L,
                overlayCenterX = 0.5f,
                overlayCenterY = 0.18f,
                overlayWidthFraction = 0.46f,
                animation = ClipAnimationConfig(
                    inPreset = ClipInAnimation.POP_IN,
                    inDurationMs = 350L,
                ),
                mask = ClipMaskStack(
                    layers = listOf(
                        ClipMaskLayer(
                            shape = ClipMaskShape.ROUNDED_RECT,
                            centerX = 0.5f,
                            centerY = 0.5f,
                            widthFraction = 1.0f,
                            heightFraction = 1.0f,
                            cornerRadius = 0.16f,
                            feather = 0.012f,
                        ),
                    ),
                ),
            ),
            Slot(
                id = "fg-a1",
                label = "Background Music",
                requiredType = TrackType.AUDIO,
                role = SlotRole.AUDIO,
                isReplaceable = true,
                volume = 0.35f,
                audioEnhance = AudioEnhanceConfig(
                    eqPreset = AudioEqPreset.BASS_BOOST,
                    autoDuckMusicEnabled = true,
                ),
            ),
        ),
        textClips = listOf(
            TemplateTextClip(
                id = "fg-txt-hook",
                textContent = "{{hook_title}}",
                startTimeMs = 0L,
                durationMs = 3_500L,
                centerX = 0.5f,
                centerY = 0.48f,
                widthFraction = 0.88f,
                textStyle = TextOverlayStyle(
                    fontFamily = TextFontFamily.CONDENSED,
                    isBold = true,
                    textSizeFraction = 0.075f,
                    textColorArgb = TextOverlayStyle.COLOR_WHITE,
                    strokeColorArgb = TextOverlayStyle.COLOR_BLACK,
                    strokeWidthFraction = 0.10f,
                    hasShadow = true,
                    alignment = TextAlignment.CENTER,
                ),
                animation = ClipAnimationConfig(
                    inPreset = ClipInAnimation.POP_IN,
                    inDurationMs = 300L,
                    outPreset = ClipOutAnimation.FADE_OUT,
                    outDurationMs = 250L,
                ),
            ),
            TemplateTextClip(
                id = "fg-txt-handle",
                textContent = "{{creator_handle}}",
                startTimeMs = 0L,
                durationMs = 0L,
                centerX = 0.5f,
                centerY = 0.80f,
                widthFraction = 0.60f,
                textStyle = TextOverlayStyle(
                    fontFamily = TextFontFamily.SANS,
                    isBold = true,
                    textSizeFraction = 0.042f,
                    textColorArgb = TextOverlayStyle.COLOR_WHITE,
                    backgroundColorArgb = TextOverlayStyle.COLOR_BG_DARK_GLASS,
                    hasBackground = true,
                    hasShadow = false,
                    alignment = TextAlignment.CENTER,
                ),
                animation = ClipAnimationConfig(
                    inPreset = ClipInAnimation.FADE_IN,
                    inDurationMs = 350L,
                ),
            ),
        ),
    )
}
