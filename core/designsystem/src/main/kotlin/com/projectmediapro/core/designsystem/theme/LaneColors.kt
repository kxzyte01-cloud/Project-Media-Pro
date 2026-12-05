package com.projectmediapro.core.designsystem.theme

import androidx.compose.ui.graphics.Color

/** Color-coded timeline lanes (Section 6.4). Every lane is visually distinct in both themes. */
enum class StudioLane {
    VIDEO,
    MUSIC,
    VOICEOVER,
    SFX,
    OVERLAY,
    TEXT,
    CAPTIONS,
    NEWS,
}

object MediaProLaneColors {
    val VideoDark = Color(0xFF38BDF8)
    val MusicDark = Color(0xFF2DD4BF)
    val VoiceoverDark = Color(0xFFA78BFA)
    val SfxDark = Color(0xFF4ADE80)
    val OverlayDark = Color(0xFFFBBF24)
    val TextDark = Color(0xFF7DD3FC)
    val CaptionsDark = Color(0xFFF472B6)
    val NewsDark = Color(0xFFF87171)

    val VideoLight = Color(0xFF0284C7)
    val MusicLight = Color(0xFF0D9488)
    val VoiceoverLight = Color(0xFF7C3AED)
    val SfxLight = Color(0xFF16A34A)
    val OverlayLight = Color(0xFFB45309)
    val TextLight = Color(0xFF0369A1)
    val CaptionsLight = Color(0xFFDB2777)
    val NewsLight = Color(0xFFDC2626)

    val BeatMarkerDark = Color(0xFFFACC15)
    val BeatMarkerLight = Color(0xFFCA8A04)
    val PlayheadDark = Color(0xFFF8FAFC)
    val PlayheadLight = Color(0xFF0F172A)
    val PlayheadGlowDark = Color(0xFF22D3EE)
    val PlayheadGlowLight = Color(0xFF0EA5E9)
    val SilenceHighlightDark = Color(0xFFEF4444)
    val SilenceHighlightLight = Color(0xFFB91C1C)

    fun forLane(lane: StudioLane, darkTheme: Boolean): Color = if (darkTheme) {
        when (lane) {
            StudioLane.VIDEO -> VideoDark
            StudioLane.MUSIC -> MusicDark
            StudioLane.VOICEOVER -> VoiceoverDark
            StudioLane.SFX -> SfxDark
            StudioLane.OVERLAY -> OverlayDark
            StudioLane.TEXT -> TextDark
            StudioLane.CAPTIONS -> CaptionsDark
            StudioLane.NEWS -> NewsDark
        }
    } else {
        when (lane) {
            StudioLane.VIDEO -> VideoLight
            StudioLane.MUSIC -> MusicLight
            StudioLane.VOICEOVER -> VoiceoverLight
            StudioLane.SFX -> SfxLight
            StudioLane.OVERLAY -> OverlayLight
            StudioLane.TEXT -> TextLight
            StudioLane.CAPTIONS -> CaptionsLight
            StudioLane.NEWS -> NewsLight
        }
    }

    fun beatMarker(darkTheme: Boolean): Color = if (darkTheme) BeatMarkerDark else BeatMarkerLight
    fun playhead(darkTheme: Boolean): Color = if (darkTheme) PlayheadDark else PlayheadLight
    fun playheadGlow(darkTheme: Boolean): Color = if (darkTheme) PlayheadGlowDark else PlayheadGlowLight
    fun silenceHighlight(darkTheme: Boolean): Color =
        if (darkTheme) SilenceHighlightDark else SilenceHighlightLight
}
