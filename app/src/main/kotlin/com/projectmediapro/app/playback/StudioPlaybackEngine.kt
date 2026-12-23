package com.projectmediapro.app.playback


import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.effect.GlEffect
import com.projectmediapro.app.playback.dsp.AudioDspConfig
import com.projectmediapro.app.playback.effects.BeatFxSnapshot
import com.projectmediapro.app.playback.effects.ColorGradeParams
import com.projectmediapro.app.playback.effects.LiveColorGradeGlEffect
import com.projectmediapro.app.playback.effects.MorphCutClipSpan
import com.projectmediapro.app.playback.effects.MorphCutGlEffect
import com.projectmediapro.app.playback.effects.MorphCutLiveState
import com.projectmediapro.app.playback.effects.MorphCutMath
import com.projectmediapro.app.playback.effects.CornerPinGlEffect
import com.projectmediapro.app.playback.effects.CornerPinParams
import com.projectmediapro.app.playback.effects.CubeLutGlEffect
import com.projectmediapro.app.playback.effects.CubeLutParams
import com.projectmediapro.app.playback.effects.GlowGlEffect
import com.projectmediapro.app.playback.effects.GlowParams
import com.projectmediapro.app.playback.effects.RainGlassGlEffect
import com.projectmediapro.app.playback.effects.RainGlassParams
import com.projectmediapro.app.playback.effects.AutoCutoutGlEffect
import com.projectmediapro.app.playback.effects.AutoCutoutParams
import com.projectmediapro.app.playback.effects.DepthBlurGlEffect
import com.projectmediapro.app.playback.effects.DepthBlurParams
import com.projectmediapro.app.playback.effects.ShapeMaskGlEffect
import com.projectmediapro.app.playback.effects.ShapeMaskParams
import com.projectmediapro.core.model.AudioDuckingEnvelope
import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.SpeedRampPreset
import java.io.File
import kotlin.math.abs


/**
 * Single headless, lifecycle-aware playback authority owned by the editor controller — never
 * constructed inside Composable effects. One master video player (persistent lock-free grade +
 * rain effects), one player per positioned audio lane, a bounded PiP pool, one audition player.
 * Structural diffing rebuilds media ONLY on URI/order/trim changes; playhead is an isolated
 * StateFlow so 60 Hz updates cause zero root recompositions. Every player has an explicit
 * onPlayerError with one safe retry, then a visible fatal diagnostic — never a silent death.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class StudioPlaybackEngine(
    context: Context,
    registerCacheTrimmer: ((() -> Unit) -> () -> Unit)? = null,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val focus = PlaybackFocusController(appContext)
    private val memoryBudget = DeviceMemoryBudget.resolve(appContext)


    private val videoProcessor = LiveAudioEnhanceProcessor()
    private val morphCutEffect = MorphCutGlEffect(
        maxWorkingDimension = memoryBudget.maxWorkingDimension,
    )
    private val gradeEffect = LiveColorGradeGlEffect()
    private val cubeLutEffect = CubeLutGlEffect(appContext)
    private val depthBlurEffect = DepthBlurGlEffect(runSynchronously = false)
    private val rainEffect = RainGlassGlEffect()
    private val glowEffect = GlowGlEffect()
    private val cornerPinEffect = CornerPinGlEffect()
    private val autoCutoutEffect = AutoCutoutGlEffect(runSynchronously = false)
    private val maskEffect = ShapeMaskGlEffect()


    /**
     * Master video player. Media3 1.4.1 does NOT support changing the video effects list of an
     * already-prepared player: mounting a GL effect on a live player re-registers the sink's
     * input stream with a new effect chain and fails with ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED.
     * Whenever the required effects set changes, [swapVideoPlayer] builds and configures a fresh
     * player with setVideoEffects() applied BEFORE setMediaItems()/prepare() (only releasing the
     * previous player after the new one succeeds). Transitions/clip animations preview in Compose
     * (EditorPreviewStage.MainVideoTransformLayer). If a GL effect or stack fails frame processing,
     * [reportError] records it in [failedSingleEffects]/[failedEffectSignatures], exposes the
     * bypassed names via [bypassedPreviewEffects], and surfaces up to 4 nested causes (220 chars).
     */
    private var activeVideoListener: Player.Listener? = null
    private val _videoPlayer: kotlinx.coroutines.flow.MutableStateFlow<ExoPlayer> = run {
        val (initialPlayer, initialListener) = buildVideoPlayer()
        activeVideoListener = initialListener
        kotlinx.coroutines.flow.MutableStateFlow(initialPlayer)
    }
    val videoPlayer: ExoPlayer get() = _videoPlayer.value
    val videoPlayerFlow: kotlinx.coroutines.flow.StateFlow<ExoPlayer> get() = _videoPlayer

    private fun buildVideoPlayer(): Pair<ExoPlayer, Player.Listener> {
        val built = ExoPlayer.Builder(
            appContext, buildLiveAudioRenderersFactory(appContext, videoProcessor),
        ).setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    memoryBudget.videoBufferMinMs,
                    memoryBudget.videoBufferMaxMs,
                    500,
                    1_000,
                )
                .build(),
        ).build()
        built.playWhenReady = false
        built.setAudioAttributes(mediaAttributes(), /* handleAudioFocus= */ false)
        val listener = videoPlayerListener(owner = built)
        built.addListener(listener)
        return built to listener
    }

    private fun videoPlayerListener(owner: ExoPlayer): Player.Listener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            if (released || owner !== _videoPlayer.value) return
            reportError("Video", error, fatal = false)
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (released || owner !== _videoPlayer.value) return
            if (videoSize.width > 0 && videoSize.height > 0) {
                val ratio = (videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio) /
                    videoSize.height.toFloat()
                if (ratio.isFinite() && ratio > 0f) {
                    _videoAspectRatio.value = ratio.coerceIn(0.4f, 2.5f)
                }
            }
        }


        override fun onIsPlayingChanged(playing: Boolean) {
            if (released || owner !== _videoPlayer.value) return
            val master = masterPlayer()
            if (master !== owner) return
            val bufferingWithIntent = transportPlaying &&
                master.playWhenReady &&
                master.playbackState == Player.STATE_BUFFERING
            val totalTimelineMs = timeline.totalDurationMs.coerceAtLeast(0L)
            val audioTailActive = transportPlaying &&
                master.playWhenReady &&
                master.playbackState == Player.STATE_ENDED &&
                clock.totalTimelineMs < totalTimelineMs &&
                lanes.values.any { it.isEnabled && it.hasClips && it.player.playbackState != Player.STATE_ENDED }
            _isPlaying.value = playing || bufferingWithIntent || audioTailActive
            scheduleTick()
        }


        override fun onPlaybackStateChanged(playbackState: Int) {
            if (released || owner !== _videoPlayer.value) return
            if (playbackState == Player.STATE_READY && pendingSeekTargetMs != null) {
                val master = masterPlayer()
                if (master === owner) {
                    val mapped = clock.playerToTimeline(
                        owner.currentMediaItemIndex,
                        owner.currentPosition.coerceAtLeast(0L),
                    )
                    if (abs(mapped - (pendingSeekTargetMs ?: mapped)) <= SEEK_SETTLE_TOLERANCE_MS) {
                        pendingSeekTargetMs = null
                    }
                }
            }
            scheduleTick()
        }


        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (released || owner !== _videoPlayer.value) return
            scheduleTick()
        }
    }


    private val lanes = LinkedHashMap<AudioLaneKind, AudioLanePlayer>()
    private var pipOverflowReportedRun = 0
    // Holder pattern: onPoolOverflow must read the pool's version, but referencing pipPool inside
    // its own initializer is both a K1 recursive-inference trap and a use-before-initialization
    // error. The AtomicReference is declared first (initialized before pipPool) and populated via
    // .also after construction, so the callback only ever observes a fully-built pool.
    private val pipPoolRef = java.util.concurrent.atomic.AtomicReference<PipPreviewPool?>()
    private val pipPool: PipPreviewPool = PipPreviewPool(
        context = appContext,
        maxPlayers = memoryBudget.maxPipPlayers,
        nowMs = nowMs,
        memoryBudget = memoryBudget,
        onError = { id, error -> reportError("PiP $id", error, fatal = false) },
        onPoolOverflow = {
            // Only one diagnostic per pool generation: repeated per-frame refusals must not spam.
            val stamp = pipPoolRef.get()?.version?.value ?: -1
            if (pipOverflowReportedRun != stamp) {
                pipOverflowReportedRun = stamp
                _diagnostic.value = PlaybackDiagnostic(
                    id = ++diagnosticCounter,
                    message = "Too many picture-in-picture videos for this device; some preview PiPs are paused while the export still includes them.",
                    fatal = false,
                )
            }
        },
        registerCacheTrimmer = null,
    ).also { pool ->
        pipPoolRef.set(pool)
    }
    val pipPoolVersion: kotlinx.coroutines.flow.StateFlow<Int> get() = pipPool.version
    private var unregisterCacheTrimmer: (() -> Unit)? = null
    private val auditionProcessor = LiveAudioEnhanceProcessor()
    private var auditionPlayer: ExoPlayer? = null


    private val _playheadMs = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val playheadMs: kotlinx.coroutines.flow.StateFlow<Long> = _playheadMs
    private val _isPlaying = kotlinx.coroutines.flow.MutableStateFlow(false)
    val isPlaying: kotlinx.coroutines.flow.StateFlow<Boolean> = _isPlaying
    private val _masterMuted = kotlinx.coroutines.flow.MutableStateFlow(false)
    val masterMuted: kotlinx.coroutines.flow.StateFlow<Boolean> = _masterMuted
    private val _diagnostic = kotlinx.coroutines.flow.MutableStateFlow<PlaybackDiagnostic?>(null)
    val diagnostic: kotlinx.coroutines.flow.StateFlow<PlaybackDiagnostic?> = _diagnostic
    private val _videoAspectRatio = kotlinx.coroutines.flow.MutableStateFlow<Float?>(null)
    val videoAspectRatio: kotlinx.coroutines.flow.StateFlow<Float?> = _videoAspectRatio
    private val _auditionClipId = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val auditionClipId: kotlinx.coroutines.flow.StateFlow<String?> = _auditionClipId
    private val _bypassedPreviewEffects = kotlinx.coroutines.flow.MutableStateFlow<List<String>>(emptyList())
    val bypassedPreviewEffects: kotlinx.coroutines.flow.StateFlow<List<String>> = _bypassedPreviewEffects


    private var timeline = PlaybackTimeline()
    private var clock = PlaybackClock(emptyList())
    private var lastVideoKey: List<Any?> = emptyList()
    private val lastLaneKeys = HashMap<AudioLaneKind, List<Any?>>()
    private var beatFxProvider: (Long) -> BeatFxSnapshot = { BeatFxSnapshot() }
    private var hasActiveBeatFx = false
    private var mountedMorphCut = false
    private var mountedGrade = false
    private var mountedLut = false
    private var mountedRain = false
    private var mountedGlow = false
    private var mountedCornerPin = false
    private var mountedDepthBlur = false
    private var mountedAutoCutout = false
    private var mountedMask = false
    private var morphCutSpans: List<MorphCutClipSpan> = emptyList()
    private var hasEverMountedEffects = false

    /**
     * Remembers individual effects and multi-effect stacks that failed with
     * ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED during this session so toggling unrelated effects
     * never forgets prior failures or re-triggers the same crash loop.
     */
    private val failedSingleEffects = HashSet<String>()
    private val failedEffectSignatures = HashSet<List<String>>()
    private var lastSegmentIndex = -1
    private var lastVideoDspConfig: AudioDspConfig? = null
    private var lastAppliedMorphCut: MorphCutLiveState? = null
    private var lastAppliedGrade: ColorGradeParams? = null
    private var lastAppliedLut: CubeLutParams? = null
    private var lastAppliedRain: RainGlassParams? = null
    private var lastAppliedGlow: GlowParams? = null
    private var lastAppliedCornerPin: CornerPinParams? = null
    private var lastAppliedDepthBlur: DepthBlurParams? = null
    private var lastAppliedAutoCutout: AutoCutoutParams? = null
    private var lastAppliedMask: ShapeMaskParams? = null
    private var lastAppliedBeatFx: BeatFxSnapshot? = null
    private val activePipIdsScratch = HashSet<String>(4)
    private var lastVideoSpeed = 1f
    private var lastSpeedChangeAtMs = 0L
    private var focusDuckGain = 1f
    private var resumeAfterTransientLoss = false
    private var diagnosticCounter = 0L
    private val retryCounts = HashMap<String, Int>()
    private var lastVideoRetryAtMs: Long = 0L
    @Volatile
    private var released = false
    val isReleased: Boolean get() = released
    private var tickScheduled = false
    private var transportPlaying = false
    private var pendingSeekTargetMs: Long? = null
    private var pendingSeekDeadlineMs: Long = 0L
    private var bufferingStallStartMs: Long = 0L
    private var bufferingRecoveryCount: Int = 0
    private var lifecycleObserver: LifecycleEventObserver? = null
    private var observedLifecycle: Lifecycle? = null


    private val tickRunnable = Runnable {
        tickScheduled = false
        tick()
    }


    init {
        // videoPlayer's listener is installed by buildVideoPlayer() — see videoPlayerListener().
        // auditionPlayer is allocated lazily on first audition() and released under memory pressure.
        unregisterCacheTrimmer = registerCacheTrimmer?.invoke { trimMemory() }
        focus.setCallback { change ->
            when (change) {
                PlaybackFocusController.FocusChange.LOSS -> {
                    pause()
                }
                PlaybackFocusController.FocusChange.LOSS_TRANSIENT -> {
                    resumeAfterTransientLoss = _isPlaying.value
                    pauseInternal(abandonFocus = false)
                }
                PlaybackFocusController.FocusChange.DUCK -> focusDuckGain = 0.35f
                PlaybackFocusController.FocusChange.UNDUCK -> focusDuckGain = 1f
                PlaybackFocusController.FocusChange.GAIN -> {
                    focusDuckGain = 1f
                    if (resumeAfterTransientLoss) {
                        resumeAfterTransientLoss = false
                        play()
                    }
                }
            }
            scheduleTick()
        }
    }


    fun attachLifecycle(lifecycle: Lifecycle) {
        observedLifecycle?.let { old -> lifecycleObserver?.let { old.removeObserver(it) } }
        val observer = LifecycleEventObserver { _: LifecycleOwner, event: Lifecycle.Event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> pause()
                Lifecycle.Event.ON_DESTROY -> release()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        lifecycleObserver = observer
        observedLifecycle = lifecycle
    }


    fun setBeatFxProvider(provider: (Long) -> BeatFxSnapshot) {
        beatFxProvider = provider
        lastAppliedBeatFx = null
    }


    fun setHasActiveBeatFx(active: Boolean) {
        if (released) return
        if (hasActiveBeatFx == active) return
        hasActiveBeatFx = active
        if (rebuildVideoEffects(force = false)) {
            val pos = _playheadMs.value
            for (lane in lanes.values) lane.seekToTimeline(pos)
            scheduleTick()
        }
    }



    fun stillImagePathFor(clipId: String): String? =
        timeline.videoSegments.firstOrNull { it.clipId == clipId && it.isStillImage }?.path



    fun submitTimeline(next: PlaybackTimeline) {
        checkReleased()
        val preserveMs = _playheadMs.value
        timeline = next
        clock = PlaybackClock(next.videoSegments)
        morphCutSpans = clock.entries.map { e ->
            MorphCutClipSpan(
                clipId = e.segment.clipId,
                startMs = e.timelineStartMs,
                durationMs = e.timelineDurationMs,
                visualEffects = e.segment.visualEffects,
            )
        }
        lastAppliedMorphCut = null
        val videoKey = next.videoStructuralKey()
        val videoChanged = videoKey != lastVideoKey
        // Media3 1.4.1 requires setVideoEffects() BEFORE prepare() to avoid VideoSink flush deadlocks.
        val effectsChanged = rebuildVideoEffects(force = false, deferPrepare = videoChanged)
        if (videoChanged) {
            lastVideoKey = videoKey
            retryCounts.remove("Video")
            lastVideoRetryAtMs = 0L
            rebuildVideoItems(preserveMs)
        }
        val kindsPresent = next.audioLanes.map { it.kind }.toSet()
        val staleKinds = lanes.keys.filter { it !in kindsPresent }
        for (kind in staleKinds) {
            lanes.remove(kind)?.release()
            lastLaneKeys.remove(kind)
        }
        var lanesChanged = false
        for (lane in next.audioLanes) {
            val key = lane.structuralKey(next.totalDurationMs)
            var player = lanes[lane.kind]
            if (player == null) {
                player = AudioLanePlayer(
                    context = appContext,
                    kind = lane.kind,
                    nowMs = nowMs,
                    memoryBudget = memoryBudget,
                    onStateChanged = {
                        val currentMaster = masterPlayer()
                        val lanePlayer = lanes[lane.kind]?.player
                        if (currentMaster != null && currentMaster === lanePlayer) {
                            val bufferingWithIntent = transportPlaying &&
                                currentMaster.playWhenReady &&
                                currentMaster.playbackState == Player.STATE_BUFFERING
                            _isPlaying.value = currentMaster.isPlaying || bufferingWithIntent
                            if (currentMaster.playbackState == Player.STATE_READY && pendingSeekTargetMs != null) {
                                val mapped = lanes[lane.kind]?.currentTimelineMs() ?: _playheadMs.value
                                if (abs(mapped - (pendingSeekTargetMs ?: mapped)) <= SEEK_SETTLE_TOLERANCE_MS) {
                                    pendingSeekTargetMs = null
                                }
                            }
                        }
                        scheduleTick()
                    },
                ) { kind, error ->
                    val wasFatal = reportError("Lane $kind", error, fatal = false)
                    if (wasFatal) lanes[kind]?.setEnabled(false)
                }
                lanes[lane.kind] = player
            }
            if (lastLaneKeys[lane.kind] != key) {
                lastLaneKeys[lane.kind] = key
                retryCounts.remove("Lane ${lane.kind}")
                player.setEnabled(true)
                player.submit(AudioLaneScheduler.build(lane.clips, next.totalDurationMs))
                lanesChanged = true
            } else {
                player.updateAudioConfigs(lane.clips)
            }
        }
        lastSegmentIndex = -1
        lastVideoDspConfig = null
        lastAppliedBeatFx = null
        val activeEntryAtPreserve = clock.activeAt(preserveMs)
        val activeAtPreserve = activeEntryAtPreserve?.segment
        // Transitions/animations preview via the Compose stage; the GL grade carries color only.
        val resolvedGradeAtPreserve = activeAtPreserve?.grade
        val visualParamsChanged = activeAtPreserve != null && (
            resolvedGradeAtPreserve != lastAppliedGrade ||
                activeAtPreserve.lut != lastAppliedLut ||
                activeAtPreserve.depthBlur != lastAppliedDepthBlur ||
                activeAtPreserve.rain != lastAppliedRain ||
                activeAtPreserve.glow != lastAppliedGlow ||
                activeAtPreserve.cornerPin != lastAppliedCornerPin ||
                activeAtPreserve.autoCutout != lastAppliedAutoCutout ||
                activeAtPreserve.mask != lastAppliedMask
            )
        if (activeAtPreserve != null && resolvedGradeAtPreserve != null) {
            gradeEffect.update(resolvedGradeAtPreserve)
            cubeLutEffect.update(activeAtPreserve.lut)
            depthBlurEffect.update(activeAtPreserve.depthBlur)
            rainEffect.update(activeAtPreserve.rain)
            glowEffect.update(activeAtPreserve.glow)
            cornerPinEffect.update(activeAtPreserve.cornerPin)
            autoCutoutEffect.update(activeAtPreserve.autoCutout)
            maskEffect.update(activeAtPreserve.mask)
            lastAppliedGrade = resolvedGradeAtPreserve
            lastAppliedLut = activeAtPreserve.lut
            lastAppliedDepthBlur = activeAtPreserve.depthBlur
            lastAppliedRain = activeAtPreserve.rain
            lastAppliedGlow = activeAtPreserve.glow
            lastAppliedCornerPin = activeAtPreserve.cornerPin
            lastAppliedAutoCutout = activeAtPreserve.autoCutout
            lastAppliedMask = activeAtPreserve.mask
        }
        val clampedPreserve = preserveMs.coerceIn(0L, timeline.totalDurationMs.coerceAtLeast(0L))
        if (videoChanged || (effectsChanged && clock.playableCount > 0)) {
            // Video player was already positioned via seek-before-prepare in rebuildVideoItems/rebuildVideoEffects.
            lastAppliedMorphCut = null
            for (lane in lanes.values) lane.seekToTimeline(clampedPreserve)
            _playheadMs.value = clampedPreserve
            tick()
        } else if (lanesChanged) {
            for (lane in lanes.values) lane.seekToTimeline(clampedPreserve)
            _playheadMs.value = clampedPreserve
            tick()
        } else if (visualParamsChanged && !_isPlaying.value && clock.playableCount > 0) {
            seekInternal(preserveMs, isScrubbing = false)
        }
        scheduleTick()
    }


    fun play() {
        checkReleased()
        if (!timeline.hasAnyPlayableContent) return
        stopAudition()
        if (!focus.request()) {
            // Audio focus was denied (e.g. another app holds exclusive focus): play() must never
            // be a silent no-op — surface a non-fatal diagnostic so the user sees why.
            _diagnostic.value = PlaybackDiagnostic(
                id = ++diagnosticCounter,
                message = "Playback blocked: another app is using audio right now.",
                fatal = false,
            )
            return
        }
        val master = masterPlayer()
        val totalEndMs = timeline.totalDurationMs.coerceAtLeast(0L)
        val masterEndMs = maxOf(masterEndTimelineMs(master), totalEndMs)
        val hasLongerAudioTail = master === videoPlayer &&
            clock.totalTimelineMs < totalEndMs &&
            _playheadMs.value < (totalEndMs - END_REWIND_THRESHOLD_MS).coerceAtLeast(0L)
        val atEnd = master != null && !hasLongerAudioTail && (
            master.playbackState == Player.STATE_ENDED ||
                (masterEndMs > 0L && _playheadMs.value >= (masterEndMs - END_REWIND_THRESHOLD_MS).coerceAtLeast(0L))
            )
        if (master === videoPlayer && videoPlayer.playbackState == Player.STATE_IDLE && videoPlayer.mediaItemCount > 0) {
            val targetMs = if (atEnd) 0L else _playheadMs.value
            seekVideoBeforePrepare(targetMs)
            videoPlayer.prepare()
            for (lane in lanes.values) lane.seekToTimeline(targetMs)
            _playheadMs.value = targetMs.coerceIn(0L, timeline.totalDurationMs.coerceAtLeast(0L))
        } else if (atEnd) {
            seekInternal(0L, isScrubbing = false)
        }
        videoPlayer.setSeekParameters(SeekParameters.EXACT)
        bufferingStallStartMs = 0L
        bufferingRecoveryCount = 0
        setTransport(true)
        scheduleTick()
    }


    fun pause() {
        if (released) return
        resumeAfterTransientLoss = false
        pauseInternal(abandonFocus = true)
    }

    private fun pauseInternal(abandonFocus: Boolean) {
        stopAudition()
        setTransport(false)
        if (abandonFocus) focus.abandon()
        scheduleTick()
    }


    fun togglePlayPause() {
        if (_isPlaying.value) pause() else play()
    }


    fun seekTo(timelineMs: Long, isScrubbing: Boolean = false) {
        checkReleased()
        seekInternal(timelineMs, isScrubbing)
        scheduleTick()
    }


    fun stepFrames(frames: Int) {
        if (released) return
        pause()
        val delta = PlaybackClock.frameStepMs(timeline.frameRate, frames)
        seekInternal(_playheadMs.value + delta, isScrubbing = false)
        scheduleTick()
    }


    fun jumpToStart() = seekTo(0L)


    fun jumpToEnd() = seekTo(timeline.totalDurationMs)


    fun setMasterMuted(muted: Boolean) {
        _masterMuted.value = muted
        scheduleTick()
    }


    fun pipPlayer(clipId: String): ExoPlayer? = pipPool.playerFor(clipId)


    fun audition(clip: PlaybackAudioClip): Boolean {
        checkReleased()
        if (!clip.isPlayable) return false
        pause()
        if (!focus.request()) {
            _diagnostic.value = PlaybackDiagnostic(
                id = ++diagnosticCounter,
                message = "Audition blocked: another app is using audio right now.",
                fatal = false,
            )
            return false
        }
        retryCounts.remove("Audition")
        val auditionSpeed = PlaybackSanitize.speed(clip.playbackSpeed)
        auditionProcessor.update(clip.audio.copy(clipDurationMs = clip.timelineDurationMs))
        auditionProcessor.updateSpeed(auditionSpeed)
        auditionProcessor.updatePositionMs(0L)
        val player = ensureAuditionPlayer()
        player.volume = if (_masterMuted.value) 0f else focusDuckGain
        val safeStart = clip.trimStartMs.coerceAtLeast(0L)
        val hasStartTrim = safeStart > 0L
        val hasEndTrim = clip.trimEndMs > safeStart &&
            (clip.sourceDurationMs <= 0L || clip.trimEndMs < clip.sourceDurationMs)
        val itemBuilder = MediaItem.Builder().setUri(Uri.fromFile(File(clip.path)))
        if (hasStartTrim || hasEndTrim) {
            val clipBuilder = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(safeStart)
            if (hasEndTrim) clipBuilder.setEndPositionMs(clip.trimEndMs)
            itemBuilder.setClippingConfiguration(clipBuilder.build())
        }
        val item = itemBuilder.build()
        player.setMediaItem(item)
        player.setPlaybackSpeed(PlaybackSanitize.speed(clip.playbackSpeed))
        player.prepare()
        player.playWhenReady = true
        _auditionClipId.value = clip.clipId
        return true
    }


    fun stopAudition() {
        if (released) return
        if (_auditionClipId.value == null) return
        auditionPlayer?.let { player ->
            player.playWhenReady = false
            player.stop()
            player.clearMediaItems()
        }
        _auditionClipId.value = null
        if (!transportPlaying && !resumeAfterTransientLoss) focus.abandon()
    }


    private fun ensureAuditionPlayer(): ExoPlayer {
        auditionPlayer?.let { return it }
        return ExoPlayer.Builder(
            appContext, buildLiveAudioRenderersFactory(appContext, auditionProcessor),
        ).setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    memoryBudget.videoBufferMinMs,
                    memoryBudget.videoBufferMaxMs,
                    500,
                    1_000,
                )
                .build(),
        ).build().apply {
            playWhenReady = false
            setAudioAttributes(mediaAttributes(), /* handleAudioFocus= */ false)
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) stopAudition()
                }

                override fun onPlayerError(error: PlaybackException) {
                    reportError("Audition", error, fatal = true)
                    stopAudition()
                }
            })
        }.also { auditionPlayer = it }
    }


    /**
     * Releases idle decoders and empty audio lane players under Android memory pressure.
     * Safe to invoke from any thread; dispatches ExoPlayer calls to the main looper.
     */
    fun trimMemory() {
        if (released) return
        val action = Runnable {
            if (released) return@Runnable
            pipPool.releaseIdle()
            if (_auditionClipId.value == null) {
                auditionPlayer?.release()
                auditionPlayer = null
            }
            val emptyKinds = lanes.entries
                .filter { (_, lane) -> !lane.hasClips }
                .map { it.key }
            for (kind in emptyKinds) {
                lanes.remove(kind)?.release()
                lastLaneKeys.remove(kind)
            }
        }
        if (Looper.myLooper() == handler.looper) {
            action.run()
        } else {
            handler.post(action)
        }
    }


    fun clearDiagnostic() {
        _diagnostic.value = null
    }


    fun currentPositionMs(): Long = _playheadMs.value


    fun release() {
        if (released) return
        released = true
        transportPlaying = false
        tickScheduled = false
        _isPlaying.value = false
        _auditionClipId.value = null
        resumeAfterTransientLoss = false
        handler.removeCallbacks(tickRunnable)
        observedLifecycle?.let { life -> lifecycleObserver?.let { life.removeObserver(it) } }
        observedLifecycle = null
        lifecycleObserver = null
        focus.setCallback(null)
        focus.abandon()
        for (lane in lanes.values) lane.release()
        lanes.clear()
        unregisterCacheTrimmer?.invoke()
        unregisterCacheTrimmer = null
        pipPool.release()
        auditionPlayer?.release()
        auditionPlayer = null
        failedSingleEffects.clear()
        failedEffectSignatures.clear()
        _bypassedPreviewEffects.value = emptyList()
        activeVideoListener?.let { listener -> runCatching { videoPlayer.removeListener(listener) } }
        activeVideoListener = null
        runCatching { videoPlayer.clearVideoSurface() }
        videoPlayer.release()
    }


    private fun checkReleased() {
        check(!released) { "StudioPlaybackEngine used after release()" }
    }


    private fun masterPlayer(): ExoPlayer? {
        if (clock.playableCount > 0) return videoPlayer
        for (kind in AudioLaneKind.entries) {
            val lane = lanes[kind] ?: continue
            if (lane.hasClips) return lane.player
        }
        return null
    }


    private fun masterEndTimelineMs(master: ExoPlayer?): Long {
        if (master == null) return timeline.totalDurationMs.coerceAtLeast(0L)
        return if (master === videoPlayer) {
            clock.totalTimelineMs.coerceAtLeast(0L)
        } else {
            timeline.totalDurationMs.coerceAtLeast(0L)
        }
    }


    private fun masterTimelineMs(): Long {
        val master = masterPlayer() ?: return _playheadMs.value
        val state = master.playbackState
        if (state == Player.STATE_IDLE || state == Player.STATE_BUFFERING) {
            return pendingSeekTargetMs ?: _playheadMs.value
        }
        val mapped = if (master === videoPlayer) {
            val rawPos = videoPlayer.currentPosition
            if (rawPos == C.TIME_UNSET || rawPos < 0L) {
                return pendingSeekTargetMs ?: _playheadMs.value
            }
            clock.playerToTimeline(videoPlayer.currentMediaItemIndex, rawPos)
        } else {
            val lane = lanes.values.firstOrNull { it.player === master }
            lane?.currentTimelineMs() ?: _playheadMs.value
        }
        val pending = pendingSeekTargetMs
        if (pending != null) {
            if (abs(mapped - pending) <= SEEK_SETTLE_TOLERANCE_MS || nowMs() >= pendingSeekDeadlineMs) {
                pendingSeekTargetMs = null
            } else {
                return pending
            }
        }
        return mapped
    }


    private fun setTransport(playing: Boolean) {
        transportPlaying = playing
        if (!playing) {
            bufferingStallStartMs = 0L
            bufferingRecoveryCount = 0
            pipPool.pauseAll()
        }
        var master = masterPlayer() ?: return
        if (playing && master === videoPlayer && master.playerError != null) {
            if (!swapVideoPlayer(desiredVideoEffects(), deferPrepare = false, resetRetries = true)) {
                return
            }
            master = masterPlayer() ?: return
        }
        master.playWhenReady = playing
        if (playing && master.playbackState == Player.STATE_IDLE) {
            if (master === videoPlayer) seekVideoBeforePrepare(_playheadMs.value)
            master.prepare()
        }
        val masterReady = master.playbackState == Player.STATE_READY
        val slavesPlaying = playing && masterReady
        for (lane in lanes.values) {
            if (lane.isEnabled && lane.player !== master) {
                lane.player.playWhenReady = slavesPlaying
            }
        }
        _isPlaying.value = playing && master.playWhenReady
    }


    private fun seekInternal(timelineMs: Long, isScrubbing: Boolean) {
        val clamped = timelineMs.coerceIn(0L, timeline.totalDurationMs.coerceAtLeast(0L))
        if (isScrubbing) {
            resumeAfterTransientLoss = false
            setTransport(false)
            focus.abandon()
        }
        pendingSeekTargetMs = clamped
        pendingSeekDeadlineMs = nowMs() + SEEK_SETTLE_TIMEOUT_MS
        videoPlayer.setSeekParameters(
            if (isScrubbing) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT,
        )
        val target = clock.timelineToSource(clamped)
        if (target != null && target.playerIndex < videoPlayer.mediaItemCount) {
            videoPlayer.seekTo(target.playerIndex, target.sourcePositionMs)
        }
        lastAppliedMorphCut = null
        for (lane in lanes.values) lane.seekToTimeline(clamped)
        _playheadMs.value = clamped
        tick()
    }


    private fun seekVideoBeforePrepare(timelineMs: Long) {
        val clamped = timelineMs.coerceIn(0L, timeline.totalDurationMs.coerceAtLeast(0L))
        pendingSeekTargetMs = clamped
        pendingSeekDeadlineMs = nowMs() + SEEK_SETTLE_TIMEOUT_MS
        videoPlayer.setSeekParameters(SeekParameters.EXACT)
        val target = clock.timelineToSource(clamped)
        if (target != null && target.playerIndex < videoPlayer.mediaItemCount) {
            videoPlayer.seekTo(target.playerIndex, target.sourcePositionMs)
        }
    }


    private fun rebuildVideoItems(initialTimelineMs: Long = _playheadMs.value) {
        val items = ArrayList<MediaItem>(clock.playableCount)
        for (entry in clock.entries) {
            if (entry.playerIndex == null) continue
            val segment = entry.segment
            val uri = Uri.fromFile(File(segment.path))
            val item = if (segment.isStillImage) {
                MediaItem.Builder().setUri(uri)
                    .setImageDurationMs(segment.stillDurationMs.coerceAtLeast(1L))
                    .build()
            } else {
                val safeStart = segment.trimStartMs.coerceAtLeast(0L)
                val hasStartTrim = safeStart > 0L
                val hasEndTrim = segment.trimEndMs > safeStart &&
                    (segment.sourceDurationMs <= 0L || segment.trimEndMs < segment.sourceDurationMs)
                val builder = MediaItem.Builder().setUri(uri)
                if (hasStartTrim || hasEndTrim) {
                    val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(safeStart)
                    if (hasEndTrim) {
                        clipBuilder.setEndPositionMs(segment.trimEndMs)
                    }
                    builder.setClippingConfiguration(clipBuilder.build())
                }
                builder.build()
            }
            items.add(item)
        }
        if (items.isEmpty()) {
            videoPlayer.clearMediaItems()
            _videoAspectRatio.value = null
        } else {
            val clamped = initialTimelineMs.coerceIn(0L, timeline.totalDurationMs.coerceAtLeast(0L))
            pendingSeekTargetMs = clamped
            pendingSeekDeadlineMs = nowMs() + SEEK_SETTLE_TIMEOUT_MS
            videoPlayer.setSeekParameters(SeekParameters.EXACT)
            val target = clock.timelineToSource(clamped)
            if (target != null && target.playerIndex in items.indices) {
                videoPlayer.setMediaItems(items, target.playerIndex, target.sourcePositionMs)
            } else {
                videoPlayer.setMediaItems(items, 0, 0L)
            }
            videoPlayer.prepare()
        }
        lastSegmentIndex = -1
    }


    private fun rebuildVideoEffects(
        force: Boolean,
        deferPrepare: Boolean = false,
        resetRetries: Boolean = true,
    ): Boolean {
        val anyMorphCut = MorphCutMath.buildExportWindows(morphCutSpans).isNotEmpty()
        // Transitions and clip animations preview in Compose (MainVideoTransformLayer /
        // MainStillImageLayer) rather than mounting LiveColorGradeGlEffect just for a transform or scrim.
        val anyGrade = hasActiveBeatFx || timeline.videoSegments.any { !it.grade.isIdentity }
        val anyLut = timeline.videoSegments.any { it.lut.isActive }
        val anyDepthBlur = timeline.videoSegments.any { it.depthBlur.isActive }
        val anyRain = timeline.videoSegments.any { it.rain.enabled }
        val anyGlow = timeline.videoSegments.any { it.glow.isActive }
        val anyCornerPin = timeline.videoSegments.any { it.cornerPin.isActive }
        val anyAutoCutout = timeline.videoSegments.any { it.autoCutout.isActive }
        // Parity with Media3VideoExporter's `hasAnyMask` gate (still-image clips included): a mask
        // applied to any video or still clip must mount ShapeMaskGlEffect in preview exactly as in export.
        val anyMask = timeline.videoSegments.any { it.mask.enabled }
        val requestedNames = buildList {
            if (anyMorphCut) add("MorphCut")
            if (anyGrade) add("Grade")
            if (anyLut) add("Lut")
            if (anyDepthBlur) add("DepthBlur")
            if (anyRain) add("Rain")
            if (anyGlow) add("Glow")
            if (anyCornerPin) add("CornerPin")
            if (anyAutoCutout) add("AutoCutout")
            if (anyMask) add("Mask")
        }
        val candidateNames = requestedNames.filter { it !in failedSingleEffects }
        // shortcut: bypass the full stack when a previously failed multi-effect signature is a
        // subset of candidateNames; upgrade to per-effect bisection if multi-effect stacks grow.
        val effectiveNames = if (candidateNames.isNotEmpty() &&
            failedEffectSignatures.any { sig -> candidateNames.containsAll(sig) }
        ) {
            emptyList()
        } else {
            candidateNames
        }
        val bypassed = requestedNames.filter { it !in effectiveNames }
        val wantMorphCut = "MorphCut" in effectiveNames
        val wantGrade = "Grade" in effectiveNames
        val wantLut = "Lut" in effectiveNames
        val wantDepthBlur = "DepthBlur" in effectiveNames
        val wantRain = "Rain" in effectiveNames
        val wantGlow = "Glow" in effectiveNames
        val wantCornerPin = "CornerPin" in effectiveNames
        val wantAutoCutout = "AutoCutout" in effectiveNames
        val wantMask = "Mask" in effectiveNames
        if (!force &&
            wantMorphCut == mountedMorphCut &&
            wantGrade == mountedGrade &&
            wantLut == mountedLut &&
            wantDepthBlur == mountedDepthBlur &&
            wantRain == mountedRain &&
            wantGlow == mountedGlow &&
            wantCornerPin == mountedCornerPin &&
            wantAutoCutout == mountedAutoCutout &&
            wantMask == mountedMask
        ) {
            if (_bypassedPreviewEffects.value != bypassed) {
                _bypassedPreviewEffects.value = bypassed
            }
            return false
        }
        val effects = buildList {
            if (wantMorphCut) add(morphCutEffect)
            if (wantGrade) add(gradeEffect)
            if (wantLut) add(cubeLutEffect)
            if (wantDepthBlur) add(depthBlurEffect)
            if (wantRain) add(rainEffect)
            if (wantGlow) add(glowEffect)
            if (wantCornerPin) add(cornerPinEffect)
            if (wantAutoCutout) add(autoCutoutEffect)
            if (wantMask) add(maskEffect)
        }
        if (effects.isNotEmpty() || hasEverMountedEffects) {
            val canApplyInPlace = !hasEverMountedEffects &&
                videoPlayer.playbackState == Player.STATE_IDLE &&
                videoPlayer.mediaItemCount == 0
            val applied = if (canApplyInPlace) {
                if (effects.isEmpty() || runCatchingEffectSetup { videoPlayer.setVideoEffects(effects) }) {
                    true
                } else {
                    // Replace a potentially half-configured idle player with a clean passthrough
                    // instance so subsequent submitTimeline()/prepare() never runs on dirty state.
                    swapVideoPlayer(emptyList(), deferPrepare = true, resetRetries = false)
                    false
                }
            } else {
                // Media3 1.4.1 cannot apply a CHANGED effects list to an already-prepared player —
                // rebuild the player so effects land on a fresh pipeline BEFORE setMediaItems/prepare.
                swapVideoPlayer(effects, deferPrepare, resetRetries = resetRetries)
            }
            if (!applied) return false
            hasEverMountedEffects = true
        }
        if (_bypassedPreviewEffects.value != bypassed) {
            _bypassedPreviewEffects.value = bypassed
        }
        mountedMorphCut = wantMorphCut
        if (!wantMorphCut) {
            morphCutEffect.updateLiveState(MorphCutLiveState())
            lastAppliedMorphCut = null
        }
        mountedGrade = wantGrade
        if (!wantGrade) {
            gradeEffect.update(ColorGradeParams())
            gradeEffect.updateBeat(BeatFxSnapshot())
            lastAppliedGrade = null
            lastAppliedBeatFx = null
        }
        mountedLut = wantLut
        if (!wantLut) {
            cubeLutEffect.update(CubeLutParams.DISABLED)
            lastAppliedLut = null
        }
        mountedRain = wantRain
        if (!wantRain) {
            rainEffect.update(RainGlassParams(enabled = false))
            lastAppliedRain = null
        }
        mountedGlow = wantGlow
        if (!wantGlow) {
            glowEffect.update(GlowParams.DISABLED)
            lastAppliedGlow = null
        }
        mountedCornerPin = wantCornerPin
        if (!wantCornerPin) {
            cornerPinEffect.update(CornerPinParams.DISABLED)
            lastAppliedCornerPin = null
        }
        mountedDepthBlur = wantDepthBlur
        if (!wantDepthBlur) {
            depthBlurEffect.update(DepthBlurParams.DISABLED)
            lastAppliedDepthBlur = null
        }
        mountedAutoCutout = wantAutoCutout
        if (!wantAutoCutout) {
            autoCutoutEffect.update(AutoCutoutParams.DISABLED)
            lastAppliedAutoCutout = null
        }
        mountedMask = wantMask
        if (!wantMask) {
            maskEffect.update(ShapeMaskParams.DISABLED)
            lastAppliedMask = null
        }
        return true
    }

    /**
     * Replaces the master video player so [effects] land on a FRESH effects pipeline: the old
     * player is released (freeing its CompositingVideoSink + GL frame processor), and the new
     * player receives setVideoEffects() BEFORE setMediaItems()/prepare() — the only safe
     * ordering on Media3 1.4.1 (identical to PipPreviewPool). Playhead, playWhenReady, and
     * master mute/focus volume are preserved; [resetRetries] is false during error recovery so
     * a persistent playback/GL failure cannot loop infinitely.
     */
    private fun swapVideoPlayer(
        effects: List<GlEffect>,
        deferPrepare: Boolean,
        resetRetries: Boolean = true,
    ): Boolean {
        if (released) return false
        val previous = _videoPlayer.value
        val previousListener = activeVideoListener
        val resumeAt = _playheadMs.value
        val resumePlaying = transportPlaying || previous.playWhenReady
        var candidate: Pair<ExoPlayer, Player.Listener>? = null
        val configured = runCatchingEffectSetup {
            val pair = buildVideoPlayer()
            candidate = pair
            pair.first.volume = if (_masterMuted.value) 0f else focusDuckGain
            if (effects.isNotEmpty()) pair.first.setVideoEffects(effects)
            if (resumePlaying && clock.playableCount > 0) pair.first.playWhenReady = true
        }
        val freshPair = candidate
        if (!configured || freshPair == null) {
            runCatching { freshPair?.first?.release() }
            resumeAfterTransientLoss = false
            setTransport(false)
            focus.abandon()
            return false
        }
        val (fresh, freshListener) = freshPair
        previousListener?.let { listener -> runCatching { previous.removeListener(listener) } }
        activeVideoListener = freshListener
        _videoPlayer.value = fresh
        runCatching { previous.clearVideoSurface() }
        previous.release()
        if (resetRetries) {
            retryCounts.remove("Video")
            lastVideoRetryAtMs = 0L
        }
        lastSegmentIndex = -1
        lastVideoDspConfig = null
        lastVideoSpeed = Float.NaN
        lastAppliedMorphCut = null
        lastAppliedGrade = null
        lastAppliedBeatFx = null
        lastAppliedLut = null
        lastAppliedDepthBlur = null
        lastAppliedRain = null
        lastAppliedGlow = null
        lastAppliedCornerPin = null
        lastAppliedAutoCutout = null
        lastAppliedMask = null
        if (!deferPrepare && clock.playableCount > 0) {
            rebuildVideoItems(resumeAt)
            if (resumePlaying) {
                _isPlaying.value = true
                scheduleTick()
            }
        }
        return true
    }

    /**
     * Runs synchronous player/effect setup, turning recoverable failures (including a missing
     * Media3 effect class) into a fatal diagnostic while letting CancellationException and fatal
     * JVM errors such as OutOfMemoryError propagate.
     */
    private inline fun runCatchingEffectSetup(setup: () -> Unit): Boolean =
        try {
            setup()
            true
        } catch (failure: Throwable) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            if (failure !is Exception && failure !is LinkageError) throw failure
            val msg = failure.message?.trim()?.takeIf { it.isNotEmpty() } ?: failure.javaClass.simpleName
            _diagnostic.value = PlaybackDiagnostic(
                id = ++diagnosticCounter,
                message = "Video player effect setup failed ($msg)",
                fatal = true,
            )
            false
        }

    /** The effects list matching the currently mounted flags (rebuild order = mount order). */
    private fun desiredVideoEffects(): List<GlEffect> = buildList {
        if (mountedMorphCut) add(morphCutEffect)
        if (mountedGrade) add(gradeEffect)
        if (mountedLut) add(cubeLutEffect)
        if (mountedDepthBlur) add(depthBlurEffect)
        if (mountedRain) add(rainEffect)
        if (mountedGlow) add(glowEffect)
        if (mountedCornerPin) add(cornerPinEffect)
        if (mountedAutoCutout) add(autoCutoutEffect)
        if (mountedMask) add(maskEffect)
    }

    private fun mountedEffectNames(): List<String> = buildList {
        if (mountedMorphCut) add("MorphCut")
        if (mountedGrade) add("Grade")
        if (mountedLut) add("Lut")
        if (mountedDepthBlur) add("DepthBlur")
        if (mountedRain) add("Rain")
        if (mountedGlow) add("Glow")
        if (mountedCornerPin) add("CornerPin")
        if (mountedAutoCutout) add("AutoCutout")
        if (mountedMask) add("Mask")
    }


    private fun scheduleTick() {
        if (released || tickScheduled) return
        tickScheduled = true
        handler.postDelayed(tickRunnable, TICK_INTERVAL_MS)
    }


    private fun tick() {
        if (released) return
        val playing = _isPlaying.value
        val master = masterPlayer()
        if (pendingSeekTargetMs != null && nowMs() >= pendingSeekDeadlineMs) {
            pendingSeekTargetMs = null
        }
        val totalTimelineMs = timeline.totalDurationMs.coerceAtLeast(0L)
        val audioTailLane = if (master === videoPlayer &&
            master.playbackState == Player.STATE_ENDED &&
            clock.totalTimelineMs < totalTimelineMs
        ) {
            lanes.values.firstOrNull { it.isEnabled && it.hasClips && it.player.playbackState != Player.STATE_ENDED }
        } else {
            null
        }
        if (pendingSeekTargetMs == null &&
            master != null &&
            master.playbackState == Player.STATE_ENDED &&
            master.playWhenReady &&
            audioTailLane == null
        ) {
            resumeAfterTransientLoss = false
            setTransport(false)
            focus.abandon()
            val endMs = masterEndTimelineMs(master).coerceAtMost(totalTimelineMs)
            _playheadMs.value = endMs
            return
        }
        // Stuck-buffering recovery watchdog (prevents Media3 1.4.1 VideoSink stall after scrubs).
        if (transportPlaying && master === videoPlayer && master.playbackState == Player.STATE_BUFFERING) {
            val now = nowMs()
            if (bufferingStallStartMs == 0L) {
                bufferingStallStartMs = now
            } else if (now - bufferingStallStartMs >= BUFFERING_STALL_TIMEOUT_MS) {
                if (bufferingRecoveryCount < MAX_BUFFERING_RECOVERIES) {
                    bufferingRecoveryCount += 1
                    bufferingStallStartMs = now
                    val resumeAt = _playheadMs.value
                    videoPlayer.stop()
                    seekVideoBeforePrepare(resumeAt)
                    videoPlayer.prepare()
                    for (lane in lanes.values) lane.seekToTimeline(resumeAt)
                    videoPlayer.playWhenReady = true
                    _isPlaying.value = transportPlaying
                    scheduleTick()
                } else {
                    resumeAfterTransientLoss = false
                    setTransport(false)
                    focus.abandon()
                    _diagnostic.value = PlaybackDiagnostic(
                        id = ++diagnosticCounter,
                        message = "Video decoder stalled while buffering; try pausing or reducing active effects.",
                        fatal = true,
                    )
                }
            }
        } else if (master == null || master.playbackState != Player.STATE_BUFFERING) {
            bufferingStallStartMs = 0L
            bufferingRecoveryCount = 0
        }
        val masterReady = master != null && master.playbackState == Player.STATE_READY
        val t = when {
            !playing -> _playheadMs.value
            audioTailLane != null -> audioTailLane.currentTimelineMs().coerceIn(0L, totalTimelineMs)
            else -> masterTimelineMs()
        }
        if (audioTailLane != null && t >= totalTimelineMs) {
            resumeAfterTransientLoss = false
            setTransport(false)
            focus.abandon()
            _playheadMs.value = totalTimelineMs
            return
        }
        _playheadMs.value = t
        val monitor = if (_masterMuted.value) 0f else focusDuckGain
        if (videoPlayer.volume != monitor) videoPlayer.volume = monitor
        auditionPlayer?.let { player ->
            if (player.volume != monitor) player.volume = monitor
        }
        applyVideoAt(t)
        val slavesPlaying = playing && (masterReady || audioTailLane != null)
        for (lane in lanes.values) {
            val lanePlaying = if (lane.player === master) playing else slavesPlaying
            lane.sync(t, lanePlaying, duckGainFor(lane, t), monitor)
        }
        syncPips(t, slavesPlaying, monitor)
        if (_isPlaying.value) scheduleTick()
    }


    private fun applyVideoAt(timelineMs: Long) {
        val entry = clock.activeAt(timelineMs) ?: return
        val segment = entry.segment
        val segmentChanged = entry.index != lastSegmentIndex
        if (segmentChanged) {
            lastSegmentIndex = entry.index
            lastVideoSpeed = Float.NaN
        }
        val posInClip = (timelineMs - entry.timelineStartMs).coerceIn(0L, entry.timelineDurationMs)
        videoProcessor.updatePositionMs(posInClip)
        val videoDuck = if (!segment.isStillImage && segment.audio.autoDuckEnabled && timeline.speechWindows.isNotEmpty()) {
            AudioDuckingEnvelope.gainAt(timelineMs, timeline.speechWindows).toFloat().coerceIn(0f, 1f)
        } else {
            1f
        }
        val desiredDsp = if (segment.isStillImage) {
            AudioDspConfig()
        } else {
            segment.audio.copy(
                clipDurationMs = entry.timelineDurationMs,
                duckTargetGain = videoDuck,
            )
        }
        if (segmentChanged || desiredDsp != lastVideoDspConfig) {
            lastVideoDspConfig = desiredDsp
            videoProcessor.update(desiredDsp)
        }
        val sourcePos = clock.toSourcePosition(entry, posInClip)
        val targetSpeed = when {
            segment.isStillImage -> 1f
            segment.speedRamp != SpeedRampPreset.NONE -> PlaybackSanitize.speed(
                SpeedRampEvaluator.speedAt(
                    preset = segment.speedRamp,
                    sourceTimeUs = sourcePos * 1_000L,
                    sourceDurationUs = segment.sourceSpanMs.coerceAtLeast(1L) * 1_000L,
                ),
            )
            else -> PlaybackSanitize.speed(segment.playbackSpeed)
        }
        videoProcessor.updateSpeed(targetSpeed)
        val now = nowMs()
        if (videoPlayer.playbackParameters.speed != targetSpeed &&
            (segmentChanged ||
                ((lastVideoSpeed.isNaN() || abs(targetSpeed - lastVideoSpeed) > 0.02f) &&
                    now - lastSpeedChangeAtMs >= AudioLanePlayer.SPEED_CHANGE_MIN_INTERVAL_MS))
        ) {
            videoPlayer.setPlaybackSpeed(targetSpeed)
            lastVideoSpeed = targetSpeed
            lastSpeedChangeAtMs = now
        }
        // Transitions/animations preview in Compose; the GL grade carries base color grading only.
        val effectiveGrade = segment.grade
        if (effectiveGrade != lastAppliedGrade) {
            gradeEffect.update(effectiveGrade)
            lastAppliedGrade = effectiveGrade
        }
        val beatFx = beatFxProvider(timelineMs)
        if (beatFx != lastAppliedBeatFx) {
            gradeEffect.updateBeat(beatFx)
            lastAppliedBeatFx = beatFx
        }
        if (mountedMorphCut) {
            val morphState = MorphCutMath.evaluateLiveAt(entry.index, posInClip, morphCutSpans)
            if (morphState != lastAppliedMorphCut) {
                morphCutEffect.updateLiveState(morphState)
                lastAppliedMorphCut = morphState
            }
        }
        if (segment.lut != lastAppliedLut) {
            cubeLutEffect.update(segment.lut)
            lastAppliedLut = segment.lut
        }
        if (segment.depthBlur != lastAppliedDepthBlur) {
            depthBlurEffect.update(segment.depthBlur)
            lastAppliedDepthBlur = segment.depthBlur
        }
        if (segment.rain != lastAppliedRain) {
            rainEffect.update(segment.rain)
            lastAppliedRain = segment.rain
        }
        if (segment.glow != lastAppliedGlow) {
            glowEffect.update(segment.glow)
            lastAppliedGlow = segment.glow
        }
        if (segment.cornerPin != lastAppliedCornerPin) {
            cornerPinEffect.update(segment.cornerPin)
            lastAppliedCornerPin = segment.cornerPin
        }
        if (segment.autoCutout != lastAppliedAutoCutout) {
            autoCutoutEffect.update(segment.autoCutout)
            lastAppliedAutoCutout = segment.autoCutout
        }
        if (segment.mask != lastAppliedMask) {
            maskEffect.update(segment.mask)
            lastAppliedMask = segment.mask
        }
    }


    private fun formatPlaybackErrorDetail(error: PlaybackException): String {
        val parts = ArrayList<String>(4)
        val seen = ArrayList<Throwable>(4)
        var current: Throwable? = error.cause
        while (seen.size < 4) {
            val item = current ?: break
            if (seen.any { it === item }) break
            seen.add(item)
            val cls = item.javaClass.simpleName.ifBlank { item.javaClass.name }
            val msg = item.message?.trim()?.takeIf { it.isNotEmpty() }
            parts.add(if (msg != null) "$cls: $msg" else cls)
            current = item.cause
        }
        val tail = if (parts.isNotEmpty()) {
            parts.joinToString(" -> ")
        } else {
            error.message?.trim()?.takeIf { it.isNotEmpty() } ?: "unknown"
        }
        return "${error.errorCodeName}: $tail".take(220)
    }


    private fun duckGainFor(lane: AudioLanePlayer, timelineMs: Long): Float {
        val entry = lane.clock.slotAtTimeline(timelineMs) ?: return 1f
        val slot = entry.slot as? LaneSlot.ClipSlot ?: return 1f
        if (!slot.clip.audio.autoDuckEnabled || timeline.speechWindows.isEmpty()) return 1f
        return AudioDuckingEnvelope.gainAt(timelineMs, timeline.speechWindows).toFloat().coerceIn(0f, 1f)
    }


    private fun syncPips(timelineMs: Long, playing: Boolean, monitor: Float) {
        if (timeline.pips.isEmpty()) {
            pipPool.markActive(emptySet())
            pipPool.releaseIdle()
            return
        }
        activePipIdsScratch.clear()
        for (pip in timeline.pips) {
            if (pip.isVisibleAt(timelineMs)) activePipIdsScratch.add(pip.clipId)
        }
        pipPool.markActive(activePipIdsScratch)
        for (pip in timeline.pips) {
            if (pip.clipId in activePipIdsScratch) pipPool.sync(pip, timelineMs, playing, monitor)
        }
    }



    private fun reportError(label: String, error: PlaybackException, fatal: Boolean): Boolean {
        val retries = retryCounts[label] ?: 0
        val now = nowMs()
        val videoCooldownReady = label != "Video" || lastVideoRetryAtMs == 0L || (now - lastVideoRetryAtMs) >= VIDEO_RETRY_COOLDOWN_MS
        val detail = formatPlaybackErrorDetail(error)
        if (label == "Video" && error.errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED) {
            val failedEffects = mountedEffectNames()
            if (failedEffects.isNotEmpty()) {
                if (failedEffects.size == 1) {
                    failedSingleEffects.add(failedEffects[0])
                } else {
                    failedEffectSignatures.add(failedEffects)
                }
                val resumeAt = _playheadMs.value
                val recovered = rebuildVideoEffects(force = true, deferPrepare = false, resetRetries = false)
                if (!recovered) return true
                for (lane in lanes.values) lane.seekToTimeline(resumeAt)
                _diagnostic.value = PlaybackDiagnostic(
                    id = ++diagnosticCounter,
                    message = "Preview GPU FX (${failedEffects.joinToString("+")}) bypassed — playback continues; export still applies them ($detail)",
                    fatal = false,
                )
                scheduleTick()
                return false
            }
        }
        if (!fatal && retries < 1 && videoCooldownReady) {
            retryCounts[label] = retries + 1
            if (label == "Video") lastVideoRetryAtMs = now
            _diagnostic.value = PlaybackDiagnostic(
                id = ++diagnosticCounter,
                message = "$label playback error ($detail) — recovering",
                fatal = false,
            )
            when {
                label == "Video" -> {
                    // A plain stop/seek/prepare on the SAME player keeps the failed effects
                    // pipeline alive and the error simply re-fires. Rebuild the player from
                    // scratch so the desired effects are applied BEFORE prepare().
                    if (swapVideoPlayer(desiredVideoEffects(), deferPrepare = false, resetRetries = false)) {
                        for (lane in lanes.values) lane.seekToTimeline(_playheadMs.value)
                    } else {
                        return true
                    }
                }
                label.startsWith("Lane ") -> {
                    val kind = AudioLaneKind.entries.firstOrNull { label == "Lane $it" }
                    lanes[kind]?.let { lane ->
                        lane.player.stop()
                        lane.seekToTimeline(_playheadMs.value)
                        lane.player.prepare()
                    }
                }
                label.startsWith("PiP ") -> {
                    pipPool.playerFor(label.removePrefix("PiP "))?.let { pip ->
                        pip.stop()
                        pip.prepare()
                    }
                }
                else -> masterPlayer()?.prepare()
            }
            scheduleTick()
            return false
        }
        _diagnostic.value = PlaybackDiagnostic(
            id = ++diagnosticCounter,
            message = "$label playback failed ($detail)",
            fatal = true,
        )
        val isMasterLane = label.startsWith("Lane ") &&
            AudioLaneKind.entries.firstOrNull { label == "Lane $it" }?.let { lanes[it]?.player === masterPlayer() } == true
        if (label == "Video" || isMasterLane) {
            resumeAfterTransientLoss = false
            setTransport(false)
            focus.abandon()
        }
        return true
    }


    private fun mediaAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()


    private companion object {
        const val TICK_INTERVAL_MS: Long = 16L
        const val SEEK_SETTLE_TIMEOUT_MS: Long = 400L
        const val SEEK_SETTLE_TOLERANCE_MS: Long = 250L
        const val END_REWIND_THRESHOLD_MS: Long = 50L
        const val BUFFERING_STALL_TIMEOUT_MS: Long = 1_800L
        const val MAX_BUFFERING_RECOVERIES: Int = 2
        const val VIDEO_RETRY_COOLDOWN_MS: Long = 5_000L
    }
}
