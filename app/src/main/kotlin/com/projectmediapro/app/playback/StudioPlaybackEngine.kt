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
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.google.common.collect.ImmutableList
import com.projectmediapro.app.playback.dsp.AudioDspConfig
import com.projectmediapro.app.playback.effects.BeatFxSnapshot
import com.projectmediapro.app.playback.effects.ColorGradeParams
import com.projectmediapro.app.playback.effects.LiveColorGradeGlEffect
import com.projectmediapro.app.playback.effects.RainGlassGlEffect
import com.projectmediapro.app.playback.effects.RainGlassParams
import com.projectmediapro.app.playback.effects.RainLayerOrder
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


    private val videoProcessor = LiveAudioEnhanceProcessor()
    private val gradeEffect = LiveColorGradeGlEffect()
    private val rainEffect = RainGlassGlEffect()
    private val captionOverlay = MutableBitmapOverlay()
    private val captionPump = CaptionOverlayPump(captionOverlay)


    val videoPlayer: ExoPlayer = ExoPlayer.Builder(
        appContext, buildLiveAudioRenderersFactory(appContext, videoProcessor),
    ).setLoadControl(
        DefaultLoadControl.Builder()
            .setBufferDurationsMs(2_500, 15_000, 500, 1_000)
            .build(),
    ).build().apply {
        playWhenReady = false
        setAudioAttributes(mediaAttributes(), /* handleAudioFocus= */ false)
    }


    private val lanes = LinkedHashMap<AudioLaneKind, AudioLanePlayer>()
    private val pipPool = PipPreviewPool(
        context = appContext,
        nowMs = nowMs,
        onError = { id, error -> reportError("PiP $id", error, fatal = false) },
        registerCacheTrimmer = registerCacheTrimmer,
    )
    private val auditionProcessor = LiveAudioEnhanceProcessor()
    private val auditionPlayer: ExoPlayer = ExoPlayer.Builder(
        appContext, buildLiveAudioRenderersFactory(appContext, auditionProcessor),
    ).build().apply {
        playWhenReady = false
        setAudioAttributes(mediaAttributes(), /* handleAudioFocus= */ false)
    }


    private val _playheadMs = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val playheadMs: kotlinx.coroutines.flow.StateFlow<Long> = _playheadMs
    private val _isPlaying = kotlinx.coroutines.flow.MutableStateFlow(false)
    val isPlaying: kotlinx.coroutines.flow.StateFlow<Boolean> = _isPlaying
    private val _masterMuted = kotlinx.coroutines.flow.MutableStateFlow(false)
    val masterMuted: kotlinx.coroutines.flow.StateFlow<Boolean> = _masterMuted
    private val _diagnostic = kotlinx.coroutines.flow.MutableStateFlow<PlaybackDiagnostic?>(null)
    val diagnostic: kotlinx.coroutines.flow.StateFlow<PlaybackDiagnostic?> = _diagnostic
    private val _auditionClipId = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val auditionClipId: kotlinx.coroutines.flow.StateFlow<String?> = _auditionClipId
    private val _isCaptionMountedInGl = kotlinx.coroutines.flow.MutableStateFlow(false)
    val isCaptionMountedInGl: kotlinx.coroutines.flow.StateFlow<Boolean> = _isCaptionMountedInGl


    private var timeline = PlaybackTimeline()
    private var clock = PlaybackClock(emptyList())
    private var lastVideoKey: List<Any?> = emptyList()
    private val lastLaneKeys = HashMap<AudioLaneKind, List<Any?>>()
    private var beatFxProvider: (Long) -> BeatFxSnapshot = { BeatFxSnapshot() }
    private var captionSource: CaptionFrameSource? = null
    private var hasActiveBeatFx = false
    private var currentRainOrder = RainLayerOrder.BEHIND_LYRICS
    private var mountedGrade = false
    private var mountedRain = false
    private var mountedOverLyrics = false
    private var hasEverMountedEffects = false
    private var lastSegmentIndex = -1
    private var lastVideoDspConfig: AudioDspConfig? = null
    private var lastAppliedGrade: ColorGradeParams? = null
    private var lastAppliedRain: RainGlassParams? = null
    private val activePipIdsScratch = HashSet<String>(4)
    private var lastVideoSpeed = 1f
    private var lastSpeedChangeAtMs = 0L
    private var focusDuckGain = 1f
    private var resumeAfterTransientLoss = false
    private var diagnosticCounter = 0L
    private val retryCounts = HashMap<String, Int>()
    @Volatile
    private var released = false
    val isReleased: Boolean get() = released
    private var tickScheduled = false
    private var transportPlaying = false
    private var pendingSeekTargetMs: Long? = null
    private var pendingSeekDeadlineMs: Long = 0L
    private var lifecycleObserver: LifecycleEventObserver? = null
    private var observedLifecycle: Lifecycle? = null
    private var unregisterCacheTrimmer: (() -> Unit)? = null


    private val tickRunnable = Runnable {
        tickScheduled = false
        tick()
    }


    init {
        videoPlayer.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                reportError("Video", error, fatal = false)
            }


            override fun onIsPlayingChanged(playing: Boolean) {
                val master = masterPlayer()
                val bufferingWithIntent = transportPlaying &&
                    master != null &&
                    master.playWhenReady &&
                    master.playbackState == Player.STATE_BUFFERING
                _isPlaying.value = playing || bufferingWithIntent
                scheduleTick()
            }


            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && pendingSeekTargetMs != null) {
                    val master = masterPlayer()
                    if (master === videoPlayer) {
                        val mapped = clock.playerToTimeline(
                            videoPlayer.currentMediaItemIndex,
                            videoPlayer.currentPosition.coerceAtLeast(0L),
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
                scheduleTick()
            }


            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0 && mountedOverLyrics) {
                    pumpCaptions(_playheadMs.value)
                    if (!_isPlaying.value) {
                        seekInternal(_playheadMs.value, isScrubbing = false)
                    }
                }
            }
        })
        auditionPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) stopAudition()
            }


            override fun onPlayerError(error: PlaybackException) {
                reportError("Audition", error, fatal = false)
                stopAudition()
            }
        })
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
                PlaybackFocusController.FocusChange.GAIN,
                PlaybackFocusController.FocusChange.UNDUCK,
                -> {
                    focusDuckGain = 1f
                    if (resumeAfterTransientLoss) {
                        resumeAfterTransientLoss = false
                        play()
                    }
                }
            }
            scheduleTick()
        }
        rebuildVideoEffects(force = false)
        unregisterCacheTrimmer = registerCacheTrimmer?.invoke {
            captionPump.let { if (!it.isAttached) it.detach() }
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
    }


    fun setHasActiveBeatFx(active: Boolean) {
        if (hasActiveBeatFx == active) return
        hasActiveBeatFx = active
        rebuildVideoEffects(force = false)
    }


    fun setCaptionFrameSource(source: CaptionFrameSource?) {
        captionSource = source
        rebuildVideoEffects(force = false)
        if (source == null) {
            captionPump.detach()
        } else {
            pumpCaptions(_playheadMs.value)
        }
    }


    fun stillImagePathFor(clipId: String): String? =
        timeline.videoSegments.firstOrNull { it.clipId == clipId && it.isStillImage }?.path


    fun invalidateCaptionOverlay() {
        if (released) return
        if (mountedOverLyrics) {
            pumpCaptions(_playheadMs.value)
            if (!_isPlaying.value && clock.playableCount > 0) {
                seekInternal(_playheadMs.value, isScrubbing = false)
            }
        }
    }


    fun submitTimeline(next: PlaybackTimeline) {
        checkReleased()
        val preserveMs = _playheadMs.value
        timeline = next
        clock = PlaybackClock(next.videoSegments)
        val videoKey = next.videoStructuralKey()
        val videoChanged = videoKey != lastVideoKey
        if (videoChanged) {
            lastVideoKey = videoKey
            retryCounts.remove("Video")
            rebuildVideoItems()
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
                player = AudioLanePlayer(appContext, lane.kind, nowMs) { kind, error ->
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
        val activeEntryAtPreserve = clock.activeAt(preserveMs)
        val activeAtPreserve = activeEntryAtPreserve?.segment
        if (activeAtPreserve != null) {
            currentRainOrder = activeAtPreserve.rain.layerOrder
        }
        val resolvedGradeAtPreserve = if (activeEntryAtPreserve != null && activeAtPreserve != null) {
            val posInClip = (preserveMs - activeEntryAtPreserve.timelineStartMs).coerceIn(0L, activeEntryAtPreserve.timelineDurationMs)
            resolveGradeWithTransition(activeAtPreserve, posInClip, activeEntryAtPreserve.timelineDurationMs)
        } else {
            null
        }
        val visualParamsChanged = activeAtPreserve != null && (
            resolvedGradeAtPreserve != lastAppliedGrade ||
                activeAtPreserve.rain != lastAppliedRain
            )
        val effectsChanged = rebuildVideoEffects(force = false)
        if (activeAtPreserve != null && resolvedGradeAtPreserve != null) {
            gradeEffect.update(resolvedGradeAtPreserve)
            rainEffect.update(activeAtPreserve.rain)
            lastAppliedGrade = resolvedGradeAtPreserve
            lastAppliedRain = activeAtPreserve.rain
        }
        if (videoChanged || lanesChanged ||
            (effectsChanged && clock.playableCount > 0) ||
            (visualParamsChanged && !_isPlaying.value && clock.playableCount > 0)
        ) {
            seekInternal(preserveMs, isScrubbing = false)
        }
        scheduleTick()
    }


    fun play() {
        checkReleased()
        if (!timeline.hasAnyPlayableContent) return
        stopAudition()
        if (!focus.request()) return
        val master = masterPlayer()
        val masterEndMs = masterEndTimelineMs(master)
        val atEnd = master != null && (
            master.playbackState == Player.STATE_ENDED ||
                (masterEndMs > 0L && _playheadMs.value >= (masterEndMs - END_REWIND_THRESHOLD_MS).coerceAtLeast(0L))
            )
        if (atEnd) {
            seekInternal(0L, isScrubbing = false)
        }
        setTransport(true)
        scheduleTick()
    }


    fun pause() {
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
        if (!focus.request()) return false
        val auditionSpeed = PlaybackSanitize.speed(clip.playbackSpeed)
        auditionProcessor.update(clip.audio.copy(clipDurationMs = clip.timelineDurationMs))
        auditionProcessor.updateSpeed(auditionSpeed)
        auditionProcessor.updatePositionMs(0L)
        auditionPlayer.volume = if (_masterMuted.value) 0f else focusDuckGain
        val safeStart = clip.trimStartMs.coerceAtLeast(0L)
        val hasStartTrim = safeStart > 0L
        val hasEndTrim = clip.sourceDurationMs > 0L &&
            clip.trimEndMs > safeStart &&
            clip.trimEndMs < clip.sourceDurationMs
        val itemBuilder = MediaItem.Builder().setUri(Uri.fromFile(File(clip.path)))
        if (hasStartTrim || hasEndTrim) {
            val clipBuilder = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(safeStart)
            if (hasEndTrim) clipBuilder.setEndPositionMs(clip.trimEndMs)
            itemBuilder.setClippingConfiguration(clipBuilder.build())
        }
        val item = itemBuilder.build()
        auditionPlayer.setMediaItem(item)
        auditionPlayer.setPlaybackSpeed(PlaybackSanitize.speed(clip.playbackSpeed))
        auditionPlayer.prepare()
        auditionPlayer.playWhenReady = true
        _auditionClipId.value = clip.clipId
        return true
    }


    fun stopAudition() {
        if (_auditionClipId.value == null) return
        auditionPlayer.playWhenReady = false
        auditionPlayer.stop()
        auditionPlayer.clearMediaItems()
        _auditionClipId.value = null
    }


    fun clearDiagnostic() {
        _diagnostic.value = null
    }


    fun currentPositionMs(): Long = _playheadMs.value


    fun release() {
        if (released) return
        released = true
        resumeAfterTransientLoss = false
        unregisterCacheTrimmer?.invoke()
        unregisterCacheTrimmer = null
        handler.removeCallbacks(tickRunnable)
        observedLifecycle?.let { life -> lifecycleObserver?.let { life.removeObserver(it) } }
        observedLifecycle = null
        lifecycleObserver = null
        focus.setCallback(null)
        focus.abandon()
        captionSource = null
        for (lane in lanes.values) lane.release()
        lanes.clear()
        pipPool.release()
        auditionPlayer.release()
        videoPlayer.release()
        captionPump.release()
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
        if (!playing) pipPool.pauseAll()
        val master = masterPlayer() ?: return
        master.playWhenReady = playing
        if (playing && master.playbackState == Player.STATE_IDLE) master.prepare()
        for (lane in lanes.values) {
            if (lane.isEnabled && lane.player !== master) lane.player.playWhenReady = playing
        }
        _isPlaying.value = playing && master.playWhenReady
    }


    private fun seekInternal(timelineMs: Long, isScrubbing: Boolean) {
        val clamped = timelineMs.coerceIn(0L, timeline.totalDurationMs.coerceAtLeast(0L))
        if (isScrubbing) setTransport(false)
        pendingSeekTargetMs = clamped
        pendingSeekDeadlineMs = nowMs() + SEEK_SETTLE_TIMEOUT_MS
        videoPlayer.setSeekParameters(
            if (isScrubbing) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT,
        )
        val target = clock.timelineToSource(clamped)
        if (target != null && target.playerIndex < videoPlayer.mediaItemCount) {
            videoPlayer.seekTo(target.playerIndex, target.sourcePositionMs)
        }
        for (lane in lanes.values) lane.seekToTimeline(clamped)
        _playheadMs.value = clamped
        tick()
    }


    private fun rebuildVideoItems() {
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
                val hasEndTrim = segment.sourceDurationMs > 0L &&
                    segment.trimEndMs > safeStart &&
                    segment.trimEndMs < segment.sourceDurationMs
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
        } else {
            videoPlayer.setMediaItems(items)
            videoPlayer.prepare()
        }
        lastSegmentIndex = -1
    }


    private fun rebuildVideoEffects(force: Boolean): Boolean {
        val anyGrade = hasActiveBeatFx || timeline.videoSegments.any { !it.grade.isIdentity || it.hasTransitions }
        val anyRain = timeline.videoSegments.any { it.rain.enabled }
        // GPU RainGlassGlEffect renders optical refraction + 5-tap fog directly on video (60 FPS).
        val wantOver = false
        val wantGrade = anyGrade
        val wantRain = anyRain
        if (!force &&
            wantGrade == mountedGrade &&
            wantRain == mountedRain &&
            wantOver == mountedOverLyrics
        ) {
            return false
        }
        mountedGrade = wantGrade
        mountedRain = wantRain
        mountedOverLyrics = wantOver
        _isCaptionMountedInGl.value = wantOver
        val effects = buildList {
            if (wantGrade) add(gradeEffect)
            if (wantOver) add(OverlayEffect(ImmutableList.of(captionOverlay)))
            if (wantRain) add(rainEffect)
        }
        if (effects.isNotEmpty() || hasEverMountedEffects) {
            hasEverMountedEffects = true
            videoPlayer.setVideoEffects(effects)
        }
        return true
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
        if (pendingSeekTargetMs == null &&
            master != null &&
            master.playbackState == Player.STATE_ENDED &&
            master.playWhenReady
        ) {
            setTransport(false)
            val endMs = masterEndTimelineMs(master).coerceAtMost(timeline.totalDurationMs.coerceAtLeast(0L))
            _playheadMs.value = endMs
            return
        }
        val t = if (playing) masterTimelineMs() else _playheadMs.value
        _playheadMs.value = t
        val monitor = if (_masterMuted.value) 0f else focusDuckGain
        if (videoPlayer.volume != monitor) videoPlayer.volume = monitor
        if (auditionPlayer.volume != monitor) auditionPlayer.volume = monitor
        applyVideoAt(t)
        for (lane in lanes.values) {
            lane.sync(t, playing, duckGainFor(lane, t), monitor)
        }
        syncPips(t, playing, monitor)
        pumpCaptions(t)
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
        val desiredDsp = if (segment.isStillImage) {
            AudioDspConfig()
        } else {
            segment.audio.copy(clipDurationMs = entry.timelineDurationMs)
        }
        if (desiredDsp != lastVideoDspConfig) {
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
        val effectiveGrade = resolveGradeWithTransition(segment, posInClip, entry.timelineDurationMs)
        gradeEffect.update(effectiveGrade)
        gradeEffect.updateBeat(beatFxProvider(timelineMs))
        rainEffect.update(segment.rain)
        lastAppliedGrade = effectiveGrade
        lastAppliedRain = segment.rain
        if (segment.rain.layerOrder != currentRainOrder) {
            currentRainOrder = segment.rain.layerOrder
            rebuildVideoEffects(force = false)
        }
    }


    private fun resolveGradeWithTransition(
        segment: PlaybackVideoSegment,
        posInClipMs: Long,
        clipDurationMs: Long,
    ): ColorGradeParams {
        val effects = segment.visualEffects
        if (effects == null || !effects.hasFades) return segment.grade
        val trans = effects.transitionTransformAt(posInClipMs, clipDurationMs)
        if (trans.isIdentity) return segment.grade
        return segment.grade.copy(
            fadeScrimAlpha = trans.scrimAlpha,
            fadeScrimWhite = trans.scrimIsWhite,
            transitionScale = trans.scale,
            transitionOffsetX = trans.translationXFraction,
            transitionOffsetY = trans.translationYFraction,
        ).sanitized()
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


    private fun pumpCaptions(timelineMs: Long) {
        val source = captionSource ?: return
        if (!mountedOverLyrics) return
        val size = videoPlayer.videoSize
        if (size.width <= 0 || size.height <= 0) return
        captionPump.attach(source, size.width, size.height)
        captionPump.pump(timelineMs)
    }


    private fun reportError(label: String, error: PlaybackException, fatal: Boolean): Boolean {
        val retries = retryCounts[label] ?: 0
        val detail = "${error.errorCodeName}: ${error.cause?.javaClass?.simpleName ?: error.message ?: "unknown"}"
        if (!fatal && retries < 1) {
            retryCounts[label] = retries + 1
            _diagnostic.value = PlaybackDiagnostic(
                id = ++diagnosticCounter,
                message = "$label playback error ($detail) — recovering",
                fatal = false,
            )
            when {
                label == "Video" -> videoPlayer.prepare()
                label.startsWith("Lane ") -> {
                    val kind = AudioLaneKind.entries.firstOrNull { label == "Lane $it" }
                    if (kind != null) lanes[kind]?.player?.prepare()
                }
                label.startsWith("PiP ") -> {
                    pipPool.playerFor(label.removePrefix("PiP "))?.prepare()
                }
                label == "Audition" -> Unit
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
            setTransport(false)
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
    }
}
