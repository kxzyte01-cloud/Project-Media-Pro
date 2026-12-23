package com.projectmediapro.app.editor

import androidx.lifecycle.Lifecycle
import androidx.media3.common.util.UnstableApi
import com.projectmediapro.app.playback.AudioLaneKind
import com.projectmediapro.app.playback.PlaybackAudioClip
import com.projectmediapro.app.playback.PlaybackDiagnostic
import com.projectmediapro.app.playback.PlaybackLane
import com.projectmediapro.app.playback.PlaybackPipClip
import com.projectmediapro.app.playback.PlaybackTimeline
import com.projectmediapro.app.playback.PlaybackVideoSegment
import com.projectmediapro.app.playback.StudioPlaybackEngine
import com.projectmediapro.app.playback.dsp.AudioDspConfig
import com.projectmediapro.app.playback.dsp.DspEqPreset
import com.projectmediapro.app.playback.dsp.DspMuffledSweep
import com.projectmediapro.app.playback.dsp.DspSweepMode
import com.projectmediapro.app.playback.effects.BeatFxSnapshot
import com.projectmediapro.app.playback.effects.ChromaKeyParams
import com.projectmediapro.app.playback.effects.ColorGradeParams
import com.projectmediapro.app.playback.effects.MorphCutClipSpan
import com.projectmediapro.app.playback.effects.MorphCutMath
import com.projectmediapro.app.playback.effects.CornerPinParams
import com.projectmediapro.app.playback.effects.CubeLutParams
import com.projectmediapro.app.playback.effects.GlowParams
import com.projectmediapro.app.playback.effects.RainGlassParams
import com.projectmediapro.app.playback.effects.AutoCutoutParams
import com.projectmediapro.app.playback.effects.DepthBlurParams
import com.projectmediapro.app.playback.effects.ShapeMaskParams
import com.projectmediapro.app.playback.effects.StudioLook
import com.projectmediapro.core.model.AudioDuckingEnvelope
import com.projectmediapro.core.model.AudioEnhanceConfig
import com.projectmediapro.core.model.AudioEqPreset
import com.projectmediapro.core.model.AudioLane
import com.projectmediapro.core.model.BeatEffectEvaluator
import com.projectmediapro.core.model.BeatEffectKind
import com.projectmediapro.core.model.ChromaKeyConfig
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipAnimationConfig
import com.projectmediapro.core.model.ClipAnimationEvaluator
import com.projectmediapro.core.model.ClipTransitionTransform
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.ExportFrameRate
import com.projectmediapro.core.model.MuffledSweepConfig
import com.projectmediapro.core.model.MuffledSweepMode
import com.projectmediapro.core.model.OverlayBlendMode
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.CustomLutConfig
import com.projectmediapro.core.model.GlowConfig
import com.projectmediapro.core.model.RainGlassConfig
import com.projectmediapro.core.model.SpeechWindowMs
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.VideoFilterPreset
import com.projectmediapro.core.model.overlayClips
import com.projectmediapro.core.model.tracksOf
import com.projectmediapro.core.model.videoClips
import com.projectmediapro.feature.captions.CaptionDocument
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure-JVM mapper from `:core:model` [Project] + resolved media paths onto Chunk 3's
 * [PlaybackTimeline] snapshot. Keeps the playback engine decoupled from project persistence
 * while preserving 1:1 WYSIWYG parity for color grade, motion blur, raindrop glass, chroma key,
 * positioned multi-lane audio, and DSP audio enhance.
 */
object EditorPlaybackMapper {

    fun buildPlaybackTimeline(
        project: Project,
        clipFilePaths: Map<String, String>,
        overlayFilePaths: Map<String, String>,
        captionDocument: CaptionDocument?,
    ): PlaybackTimeline {
        val rawVideoClips = project.videoClips()
        val videoSpans = ArrayList<MorphCutClipSpan>(rawVideoClips.size)
        var spanCursorMs = 0L
        for (clip in rawVideoClips) {
            val durMs = TimelineSanitizer.effectiveDurationMs(clip)
            videoSpans.add(MorphCutClipSpan(clip.id, spanCursorMs, durMs, clip.visualEffects))
            spanCursorMs += durMs.coerceAtLeast(0L)
        }
        val videoSegments = rawVideoClips.mapIndexed { idx, clip ->
            val trimStart = TimelineSanitizer.effectiveTrimStartMs(clip)
            val trimEnd = TimelineSanitizer.effectiveTrimEndMs(clip)
            val sourceDuration = TimelineSanitizer.effectiveSourceDurationMs(clip)
            val durMs = TimelineSanitizer.effectiveDurationMs(clip)
            val morphIn = idx > 0 && MorphCutMath.junctionDurationMs(videoSpans[idx - 1], videoSpans[idx]) > 0L
            val morphOut = idx + 1 < videoSpans.size && MorphCutMath.junctionDurationMs(videoSpans[idx], videoSpans[idx + 1]) > 0L
            val baseAudio = toAudioDspConfig(clip, durMs)
            val seamAudio = if (morphIn || morphOut) {
                baseAudio.copy(
                    fadeInMs = MorphCutMath.effectiveAudioSeamFadeMs(baseAudio.fadeInMs, morphIn, durMs),
                    fadeOutMs = MorphCutMath.effectiveAudioSeamFadeMs(baseAudio.fadeOutMs, morphOut, durMs),
                )
            } else {
                baseAudio
            }
            PlaybackVideoSegment(
                clipId = clip.id,
                path = clipFilePaths[clip.id].orEmpty(),
                trimStartMs = trimStart,
                trimEndMs = trimEnd,
                sourceDurationMs = sourceDuration,
                isStillImage = clip.isStillImage,
                stillDurationMs = if (clip.isStillImage) durMs else 0L,
                playbackSpeed = TimelineSanitizer.effectiveSpeed(clip),
                speedRamp = clip.speedRamp,
                audio = seamAudio,
                grade = toColorGradeParams(clip.visualEffects),
                rain = toRainGlassParams(clip.visualEffects?.rainGlass),
                visualEffects = clip.visualEffects,
                animation = clip.animation,
                depthBlur = DepthBlurParams.fromConfig(clip.visualEffects?.depthBlur),
                autoCutout = AutoCutoutParams.fromConfig(clip.visualEffects?.autoCutout),
                mask = ShapeMaskParams.fromStack(clip.mask),
                glow = toGlowParams(clip.visualEffects?.glow),
                lut = toCubeLutParams(clip.visualEffects?.customLut),
                cornerPin = CornerPinParams.fromConfig(clip.visualEffects?.cornerPin),
            )
        }

        val groupedAudio = LinkedHashMap<AudioLaneKind, MutableList<PlaybackAudioClip>>()
        for (track in project.tracksOf(TrackType.AUDIO)) {
            val kind = toAudioLaneKind(track.audioLane)
            val bucket = groupedAudio.getOrPut(kind) { mutableListOf() }
            for (clip in track.clips) {
                val durMs = TimelineSanitizer.effectiveDurationMs(clip)
                bucket.add(
                    PlaybackAudioClip(
                        clipId = clip.id,
                        path = clipFilePaths[clip.id].orEmpty(),
                        startTimeMs = clip.startTimeMs.coerceAtLeast(0L),
                        trimStartMs = TimelineSanitizer.effectiveTrimStartMs(clip),
                        trimEndMs = TimelineSanitizer.effectiveTrimEndMs(clip),
                        playbackSpeed = TimelineSanitizer.effectiveSpeed(clip),
                        speedRamp = clip.speedRamp,
                        audio = toAudioDspConfig(clip, durMs),
                        sourceDurationMs = TimelineSanitizer.effectiveSourceDurationMs(clip),
                    ),
                )
            }
        }
        val audioLanes = groupedAudio.entries.map { (kind, clips) ->
            PlaybackLane(kind = kind, clips = clips.sortedBy { it.startTimeMs })
        }

        val pips = project.overlayClips()
            .filter { it.isVideo }
            .map { clip ->
                val durMs = TimelineSanitizer.effectiveDurationMs(clip)
                PlaybackPipClip(
                    clipId = clip.id,
                    path = overlayFilePaths[clip.id] ?: clipFilePaths[clip.id].orEmpty(),
                    startTimeMs = clip.startTimeMs.coerceAtLeast(0L),
                    durationMs = durMs,
                    trimStartMs = TimelineSanitizer.effectiveTrimStartMs(clip),
                    trimEndMs = TimelineSanitizer.effectiveTrimEndMs(clip),
                    playbackSpeed = TimelineSanitizer.effectiveSpeed(clip),
                    volume = TimelineSanitizer.sanitizeVolume(clip.volume),
                    muted = clip.muted,
                    chroma = toChromaKeyParams(
                        clip.chromaKey,
                        clip.overlayStyle?.sanitized()?.blendMode ?: OverlayBlendMode.NORMAL,
                    ),
                )
            }

        val captionOffsetUs = captionDocument?.globalOffsetUs ?: 0L
        val speechWindows = AudioDuckingEnvelope.mergeWindows(
            captionDocument?.lines
                ?.filter { it.endTimeUs > it.startTimeUs }
                ?.mapNotNull { line ->
                    val startMs = ((line.startTimeUs + captionOffsetUs) / 1_000L).coerceAtLeast(0L)
                    val endMs = ((line.endTimeUs + captionOffsetUs) / 1_000L).coerceAtLeast(0L)
                    if (endMs > startMs) SpeechWindowMs(startMs = startMs, endMs = endMs) else null
                }
                .orEmpty(),
        )

        val fps = when (project.exportFrameRate) {
            ExportFrameRate.FPS_60 -> 60f
            ExportFrameRate.FPS_30, ExportFrameRate.AUTO -> 30f
        }

        return PlaybackTimeline(
            videoSegments = videoSegments,
            audioLanes = audioLanes,
            pips = pips,
            totalDurationMs = TimelineSanitizer.latestClipEndMs(project.tracks),
            frameRate = fps,
            speechWindows = speechWindows,
        )
    }

    fun toAudioLaneKind(lane: AudioLane): AudioLaneKind = when (lane) {
        AudioLane.MUSIC, AudioLane.EXTRACTED -> AudioLaneKind.MUSIC
        AudioLane.VOICEOVER -> AudioLaneKind.VOICEOVER
        AudioLane.SFX -> AudioLaneKind.SFX
    }

    fun toColorGradeParams(effects: ClipVisualEffects?): ColorGradeParams {
        if (effects == null) return ColorGradeParams()
        val safe = effects.sanitized()
        val blur = safe.motionBlur?.sanitized()
        return ColorGradeParams(
            look = toStudioLook(safe.filter),
            lookIntensity = safe.lookIntensity.coerceIn(0f, 1f),
            brightness = (safe.brightness * 2f).coerceIn(-1f, 1f),
            contrast = (safe.contrast * 2f).coerceIn(-1f, 1f),
            saturation = (safe.saturation / 100f).coerceIn(-1f, 1f),
            warmth = (safe.warmth * 2f).coerceIn(-1f, 1f),
            tint = (safe.tint * 2f).coerceIn(-1f, 1f),
            highlights = safe.highlights.coerceIn(-1f, 1f),
            shadows = safe.shadows.coerceIn(-1f, 1f),
            vignette = safe.vignette.coerceIn(0f, 1f),
            sharpen = safe.sharpen.coerceIn(0f, 1f),
            filmGrain = safe.filmGrain.coerceIn(0f, 1f),
            halation = safe.halation.coerceIn(0f, 1f),
            halftone = safe.halftone.coerceIn(0f, 1f),
            flowWarp = safe.flowWarp.coerceIn(0f, 1f),
            flowAura = safe.flowAura.coerceIn(0f, 1f),
            selectiveHueStrength = safe.selectiveHueStrength.coerceIn(0f, 1f),
            selectiveHueTarget = safe.selectiveHueTarget,
            crtRetro = safe.crtRetro.coerceIn(0f, 1f),
            slitScan = safe.slitScan.coerceIn(0f, 1f),
            motionBlurIntensity = blur?.intensity ?: 0f,
            motionBlurAngleDegrees = blur?.angleDegrees ?: 0f,
        ).sanitized()
    }

    fun toColorGradeParamsAt(
        effects: ClipVisualEffects?,
        positionInClipMs: Long,
        clipDurationMs: Long,
        animation: ClipAnimationConfig? = null,
    ): ColorGradeParams {
        val base = toColorGradeParams(effects)
        val hasTrans = effects != null && effects.hasGradeTransitions
        val hasAnim = animation != null && !animation.isIdentity
        if (!hasTrans && !hasAnim) return base
        val trans = if (effects != null && effects.hasGradeTransitions) {
            effects.transitionTransformAt(positionInClipMs, clipDurationMs)
        } else {
            ClipTransitionTransform.IDENTITY
        }
        val animTrans = if (hasAnim) {
            ClipAnimationEvaluator.toVideoTransitionTransform(
                ClipAnimationEvaluator.evaluate(animation, positionInClipMs, clipDurationMs),
            )
        } else {
            ClipTransitionTransform.IDENTITY
        }
        return base.withTransition(trans.combine(animTrans))
    }

    fun toStudioLook(preset: VideoFilterPreset): StudioLook = when (preset) {
        VideoFilterPreset.NONE -> StudioLook.NONE
        VideoFilterPreset.CINEMA -> StudioLook.CINEMA
        VideoFilterPreset.VINTAGE, VideoFilterPreset.RETRO_FILM -> StudioLook.VINTAGE
        VideoFilterPreset.BW, VideoFilterPreset.NOIR_PUNCH -> StudioLook.NOIR
        VideoFilterPreset.CYBER_NEON -> StudioLook.CYBER_NEON
        VideoFilterPreset.MOODY, VideoFilterPreset.MISTY_MOSS, VideoFilterPreset.CRIMSON_MOOD -> StudioLook.MOODY
        VideoFilterPreset.WARM, VideoFilterPreset.GOLDEN_SUNSET, VideoFilterPreset.DREAMY_GLOW -> StudioLook.WARM
        VideoFilterPreset.COOL -> StudioLook.COOL
        VideoFilterPreset.VIVID -> StudioLook.VIVID
        VideoFilterPreset.MATTE, VideoFilterPreset.FADE_FILM -> StudioLook.MATTE
    }

    fun toRainGlassParams(config: RainGlassConfig?): RainGlassParams {
        if (config == null || !config.enabled) return RainGlassParams(enabled = false)
        val safe = config.sanitized()
        return RainGlassParams(
            enabled = true,
            density = safe.density,
            dropSize = safe.dropSize,
            fallSpeed = safe.fallSpeed,
            refraction = safe.refraction,
            fogBlur = safe.fogBlur,
            gloss = safe.gloss,
            blurType = safe.blurType,
            preset = safe.preset,
        ).sanitized()
    }

    fun toGlowParams(config: GlowConfig?): GlowParams {
        if (config == null || !config.enabled) return GlowParams.DISABLED
        val safe = config.sanitized()
        if (safe.isIdentity) return GlowParams.DISABLED
        return GlowParams(
            enabled = true,
            scattering = safe.scattering,
            threshold = safe.threshold,
            intensity = safe.intensity,
            glowColorArgb = safe.glowColorArgb,
        ).sanitized()
    }

    fun toCubeLutParams(config: CustomLutConfig?): CubeLutParams {
        if (config == null) return CubeLutParams.DISABLED
        val safe = config.sanitized()
        if (safe.isIdentity) return CubeLutParams.DISABLED
        return CubeLutParams(
            enabled = true,
            lutId = safe.lutId,
            intensity = safe.intensity,
        ).sanitized()
    }

    fun toChromaKeyParams(
        config: ChromaKeyConfig,
        blendMode: OverlayBlendMode = OverlayBlendMode.NORMAL,
    ): ChromaKeyParams {
        val safe = config.sanitized()
        return ChromaKeyParams(
            enabled = safe.enabled,
            keyColorArgb = safe.keyColorArgb(),
            similarity = safe.similarity,
            smoothness = safe.smoothness,
            spillSuppression = safe.spillSuppression,
            edgeChoke = safe.edgeChoke,
            edgeFeather = safe.edgeFeather,
            blendMode = blendMode,
        ).sanitized()
    }

    fun toAudioDspConfig(clip: Clip, clipDurationMs: Long): AudioDspConfig {
        val safeEnhance: AudioEnhanceConfig? = clip.audioEnhance?.sanitized()
        val eq = when (safeEnhance?.eqPreset ?: AudioEqPreset.NONE) {
            AudioEqPreset.NONE -> DspEqPreset.NONE
            AudioEqPreset.VOCAL_CLARITY -> DspEqPreset.VOCAL_CLARITY
            AudioEqPreset.BASS_BOOST -> DspEqPreset.BASS_BOOST
            AudioEqPreset.STUDIO_WARMTH -> DspEqPreset.WARM
            AudioEqPreset.LOFI_RADIO -> DspEqPreset.PODCAST
        }
        val sweep = toDspSweep(safeEnhance?.muffledSweep)
        return AudioDspConfig(
            volume = TimelineSanitizer.sanitizeVolume(clip.volume),
            muted = clip.muted,
            boost = TimelineSanitizer.sanitizeAudioBoost(clip.audioBoost),
            fadeInMs = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeInMs, clipDurationMs),
            fadeOutMs = TimelineSanitizer.sanitizeAudioFadeMs(clip.audioFadeOutMs, clipDurationMs),
            clipDurationMs = clipDurationMs.coerceAtLeast(0L),
            eqPreset = eq,
            noiseGateEnabled = safeEnhance?.noiseGateEnabled == true,
            sweep = sweep,
            autoDuckEnabled = safeEnhance?.autoDuckMusicEnabled == true,
            voiceDenoiseStrength = safeEnhance?.voiceDenoiseStrength ?: 0f,
            pitchSemitones = safeEnhance?.pitchSemitones ?: 0f,
            formantPreserve = safeEnhance?.formantPreserve ?: true,
            preservePitch = clip.preservePitch,
            playbackSpeed = TimelineSanitizer.effectiveSpeed(clip),
            speedRamp = clip.speedRamp,
            eqBandsDb = safeEnhance?.eqBandsDb ?: emptyList(),
            compressorStrength = safeEnhance?.compressorStrength ?: 0f,
            loudnessNormalizeEnabled = safeEnhance?.loudnessNormalizeEnabled == true,
            stereoWidth = safeEnhance?.stereoWidth ?: 1f,
        )
    }

    fun toDspSweep(config: MuffledSweepConfig?): DspMuffledSweep? {
        if (config == null || !config.isActive) return null
        val mode = when (config.mode) {
            MuffledSweepMode.OFF -> DspSweepMode.OFF
            MuffledSweepMode.INTRO -> DspSweepMode.INTRO
            MuffledSweepMode.MIDDLE -> DspSweepMode.MIDDLE
            MuffledSweepMode.FULL -> DspSweepMode.FULL
            MuffledSweepMode.CUSTOM -> DspSweepMode.CUSTOM
        }
        return DspMuffledSweep(
            mode = mode,
            customStartMs = config.startMs.coerceAtLeast(0L),
            customEndMs = config.endMs.coerceAtLeast(0L),
            cutoffHz = config.cutoffHz.toFloat(),
        ).sanitized()
    }

    fun evaluateBeatFx(project: Project, timelineMs: Long): BeatFxSnapshot {
        val sample = BeatEffectEvaluator.evaluate(
            markers = project.beatMarkers,
            timeMs = timelineMs,
            soundReactiveEnabled = project.soundReactiveEnabled,
        )
        return BeatFxSnapshot(
            flashAlpha = sample.flashAlpha,
            glitchAmount = sample.glitchAmount,
            reactiveGlow = sample.reactiveGlow,
            scale = sample.scale,
            translationXFraction = sample.translationXFraction,
            translationYFraction = sample.translationYFraction,
        ).sanitized()
    }
}

/**
 * Thin controller binding [StudioPlaybackEngine] to [EditorProjectStore].
 * High-frequency playhead reads stay inside the engine's isolated [StateFlow] and never
 * write back into [EditorUiState.Loaded].
 */
@androidx.annotation.OptIn(UnstableApi::class)
class EditorPlaybackCoordinator {

    @Volatile
    private var engine: StudioPlaybackEngine? = null
    private var lastLoaded: EditorUiState.Loaded? = null

    private val fallbackPlayhead = MutableStateFlow(0L)
    private val fallbackPlaying = MutableStateFlow(false)
    private val fallbackMuted = MutableStateFlow(false)
    private val fallbackDiagnostic = MutableStateFlow<PlaybackDiagnostic?>(null)
    private val fallbackAuditionId = MutableStateFlow<String?>(null)

    private val fallbackPlayheadReadOnly: StateFlow<Long> = fallbackPlayhead.asStateFlow()
    private val fallbackPlayingReadOnly: StateFlow<Boolean> = fallbackPlaying.asStateFlow()
    private val fallbackMutedReadOnly: StateFlow<Boolean> = fallbackMuted.asStateFlow()
    private val fallbackDiagnosticReadOnly: StateFlow<PlaybackDiagnostic?> = fallbackDiagnostic.asStateFlow()
    private val fallbackAuditionIdReadOnly: StateFlow<String?> = fallbackAuditionId.asStateFlow()

    val playheadMs: StateFlow<Long> get() = engine?.playheadMs ?: fallbackPlayheadReadOnly
    val isPlaying: StateFlow<Boolean> get() = engine?.isPlaying ?: fallbackPlayingReadOnly
    val masterMuted: StateFlow<Boolean> get() = engine?.masterMuted ?: fallbackMutedReadOnly
    val diagnostic: StateFlow<PlaybackDiagnostic?> get() = engine?.diagnostic ?: fallbackDiagnosticReadOnly
    val auditionClipId: StateFlow<String?> get() = engine?.auditionClipId ?: fallbackAuditionIdReadOnly

    val attachedEngine: StudioPlaybackEngine? get() = engine
    val hasCachedState: Boolean get() = lastLoaded != null

    fun attachEngine(playbackEngine: StudioPlaybackEngine, lifecycle: Lifecycle? = null) {
        if (playbackEngine.isReleased) return
        if (engine === playbackEngine) {
            lifecycle?.let { playbackEngine.attachLifecycle(it) }
            return
        }
        engine?.release()
        engine = playbackEngine
        lifecycle?.let { playbackEngine.attachLifecycle(it) }
        lastLoaded?.let { syncFromState(it) }
    }

    fun detachEngine(playbackEngine: StudioPlaybackEngine) {
        if (engine === playbackEngine) {
            engine = null
        }
    }

    fun syncFromState(loaded: EditorUiState.Loaded) {
        lastLoaded = loaded
        val activeEngine = engine?.takeIf { !it.isReleased } ?: return
        val timeline = EditorPlaybackMapper.buildPlaybackTimeline(
            project = loaded.project,
            clipFilePaths = loaded.clipFilePaths,
            overlayFilePaths = loaded.overlayFilePaths,
            captionDocument = loaded.captionDocument,
        )
        val projectSnapshot = loaded.project
        activeEngine.setHasActiveBeatFx(
            projectSnapshot.beatMarkers.isNotEmpty() &&
                (projectSnapshot.soundReactiveEnabled || projectSnapshot.beatMarkers.any { it.effect != BeatEffectKind.NONE }),
        )
        activeEngine.setBeatFxProvider { timeMs ->
            EditorPlaybackMapper.evaluateBeatFx(projectSnapshot, timeMs)
        }
        activeEngine.submitTimeline(timeline)
    }

    fun currentPositionMs(): Long = engine?.currentPositionMs() ?: 0L

    private fun liveEngine(): StudioPlaybackEngine? = engine?.takeIf { !it.isReleased }

    fun togglePlayPause() {
        liveEngine()?.togglePlayPause()
    }

    fun pause() {
        liveEngine()?.pause()
    }

    fun seekTo(timelineMs: Long, isScrubbing: Boolean = false) {
        liveEngine()?.seekTo(timelineMs, isScrubbing)
    }

    fun stepFrames(frames: Int) {
        liveEngine()?.stepFrames(frames)
    }

    fun jumpToStart() {
        liveEngine()?.jumpToStart()
    }

    fun jumpToEnd() {
        liveEngine()?.jumpToEnd()
    }

    fun toggleMasterMute() {
        val activeEngine = liveEngine() ?: return
        activeEngine.setMasterMuted(!activeEngine.masterMuted.value)
    }

    fun clearDiagnostic() {
        liveEngine()?.clearDiagnostic()
    }

    fun trimMemory() {
        liveEngine()?.trimMemory()
    }

    fun toggleAuditionSelected(loaded: EditorUiState.Loaded) {
        val activeEngine = liveEngine() ?: return
        val location = loaded.selectedLocation() ?: return
        if (location.trackType != TrackType.AUDIO) return
        val clip = location.clip
        if (activeEngine.auditionClipId.value == clip.id) {
            activeEngine.stopAudition()
            return
        }
        val path = loaded.clipFilePaths[clip.id].orEmpty()
        if (path.isBlank()) return
        val durMs = TimelineSanitizer.effectiveDurationMs(clip)
        activeEngine.audition(
            PlaybackAudioClip(
                clipId = clip.id,
                path = path,
                startTimeMs = clip.startTimeMs.coerceAtLeast(0L),
                trimStartMs = TimelineSanitizer.effectiveTrimStartMs(clip),
                trimEndMs = TimelineSanitizer.effectiveTrimEndMs(clip),
                playbackSpeed = TimelineSanitizer.effectiveSpeed(clip),
                speedRamp = clip.speedRamp,
                audio = EditorPlaybackMapper.toAudioDspConfig(clip, durMs),
                sourceDurationMs = TimelineSanitizer.effectiveSourceDurationMs(clip),
            ),
        )
    }

    fun stopAudition() {
        liveEngine()?.stopAudition()
    }

    fun release() {
        engine?.release()
        engine = null
        lastLoaded = null
    }
}
