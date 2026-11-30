package com.projectmediapro.app.editor

import android.net.Uri
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.projectmediapro.app.R
import com.projectmediapro.core.model.AudioDuckingEnvelope
import com.projectmediapro.core.model.AudioEnhanceConfig
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipCrop
import com.projectmediapro.core.model.ProjectTimeline
import com.projectmediapro.core.model.SpeechWindowMs
import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.SpeedRampPreset
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val POSITION_POLL_INTERVAL_MS = 25L
private const val AUDIO_DRIFT_RESYNC_THRESHOLD_MS = 250L
private const val AUDIO_DRIFT_RESYNC_COOLDOWN_MS = 1_500L

/**
 * One resolved clip for preview playback. A [trimEndMs] of 0 means play the whole file.
 * A blank [path] represents a missing or unhealthy media slot whose [durationMs] is still
 * preserved for 1:1 timeline index and playhead alignment.
 */
data class PreviewClip(
    val path: String,
    val durationMs: Long = 0L,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val volume: Float = 1.0f,
    val audioBoost: Float = Clip.DEFAULT_AUDIO_BOOST,
    val audioEnhance: AudioEnhanceConfig? = null,
    val playbackSpeed: Float = Clip.DEFAULT_PLAYBACK_SPEED,
    val speedRamp: SpeedRampPreset = SpeedRampPreset.NONE,
    val sourceSpanMs: Long = 0L,
    val rotationDegrees: Int = 0,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val crop: ClipCrop? = null,
    val isStillImage: Boolean = false,
    val muted: Boolean = false,
)

data class PreviewSeekRequest(
    val timelinePositionMs: Long,
    val requestId: Long,
    val isScrubbing: Boolean = false,
)

/**
 * Plays the project's resolved video clips in sequence using [ExoPlayer], applying per-clip
 * playback speed, volume/mute, and live TextureView rotation/flip while synchronizing an optional
 * companion audio-track [ExoPlayer] for play/pause, seek, speed, drift correction, and volume.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun PreviewPlayer(
    previewClips: List<PreviewClip>,
    modifier: Modifier = Modifier,
    audioClips: List<PreviewClip> = emptyList(),
    speechWindowsMs: List<SpeechWindowMs> = emptyList(),
    backgroundColor: Color = Color.Black,
    seekRequest: PreviewSeekRequest? = null,
    playPauseToggleRequestId: Long = 0L,
    onTimelinePositionChanged: (Long) -> Unit = {},
    onIsPlayingChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val backgroundArgb = backgroundColor.toArgb()
    val latestOnPosition by rememberUpdatedState(onTimelinePositionChanged)
    val latestOnIsPlayingChanged by rememberUpdatedState(onIsPlayingChanged)

    val videoAudioProcessor = remember(context) { LiveAudioEnhanceProcessor() }
    val trackAudioProcessor = remember(context) { LiveAudioEnhanceProcessor() }
    val player = remember(context, videoAudioProcessor) {
        ExoPlayer.Builder(context, buildLiveAudioRenderersFactory(context, videoAudioProcessor))
            .build()
            .apply {
                playWhenReady = false
            }
    }
    val audioPlayer = remember(context, trackAudioProcessor) {
        ExoPlayer.Builder(context, buildLiveAudioRenderersFactory(context, trackAudioProcessor))
            .build()
            .apply {
                playWhenReady = false
            }
    }

    var pathAvailability by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    LaunchedEffect(previewClips, audioClips) {
        val uniquePaths = buildSet {
            for (clip in previewClips) {
                if (clip.path.isNotBlank()) add(clip.path)
            }
            for (clip in audioClips) {
                if (clip.path.isNotBlank()) add(clip.path)
            }
        }
        val resolved = withContext(Dispatchers.IO) {
            uniquePaths.associateWith { path -> File(path).isFile }
        }
        pathAvailability = resolved
    }

    val videoTimelineDurations = remember(previewClips) {
        previewClips.map { it.durationMs.coerceAtLeast(0L) }
    }
    val playableVideoIndices = remember(previewClips, pathAvailability) {
        previewClips.indices.filter { idx ->
            val path = previewClips[idx].path
            path.isNotBlank() && pathAvailability[path] == true
        }
    }
    val videoPlayerIndexByProjectIndex = remember(playableVideoIndices) {
        buildMap(playableVideoIndices.size) {
            playableVideoIndices.forEachIndexed { playerIdx, projectIdx ->
                put(projectIdx, playerIdx)
            }
        }
    }

    val audioTimelineDurations = remember(audioClips) {
        audioClips.map { it.durationMs.coerceAtLeast(0L) }
    }
    val playableAudioIndices = remember(audioClips, pathAvailability) {
        audioClips.indices.filter { idx ->
            val path = audioClips[idx].path
            path.isNotBlank() && pathAvailability[path] == true
        }
    }
    val audioPlayerIndexByProjectIndex = remember(playableAudioIndices) {
        buildMap(playableAudioIndices.size) {
            playableAudioIndices.forEachIndexed { playerIdx, projectIdx ->
                put(projectIdx, playerIdx)
            }
        }
    }

    var isPlaying by remember { mutableStateOf(false) }
    LaunchedEffect(isPlaying) { latestOnIsPlayingChanged(isPlaying) }
    var currentVideoProjectIndex by remember { mutableIntStateOf(0) }
    var lastAudioResyncAtMs by remember { mutableLongStateOf(0L) }

    fun applyActiveVideoParams(playerIndex: Int) {
        val projectIndex = playableVideoIndices.getOrNull(playerIndex) ?: return
        val clip = previewClips.getOrNull(projectIndex) ?: return
        val targetVolume = if (clip.isStillImage || clip.muted) 0f else ProjectTimeline.sanitizeVolume(clip.volume)
        if (player.volume != targetVolume) {
            player.volume = targetVolume
        }
        val videoClipPosMs = if (clip.sourceSpanMs > 0L && clip.speedRamp != SpeedRampPreset.NONE) {
            SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(
                sourceOffsetMs = player.currentPosition.coerceAtLeast(0L),
                sourceSpanMs = clip.sourceSpanMs,
                baseSpeed = clip.playbackSpeed,
                preset = clip.speedRamp,
            )
        } else {
            (player.currentPosition.coerceAtLeast(0L) / ProjectTimeline.sanitizeSpeed(clip.playbackSpeed)).roundToLong()
        }
        videoAudioProcessor.updatePositionMs(videoClipPosMs)
        if (clip.isStillImage || targetVolume <= 0f) {
            videoAudioProcessor.update(Clip.DEFAULT_AUDIO_BOOST, null)
        } else {
            videoAudioProcessor.update(clip.audioBoost, clip.audioEnhance)
        }
        val targetSpeed = if (clip.isStillImage) {
            Clip.DEFAULT_PLAYBACK_SPEED
        } else if (clip.speedRamp != SpeedRampPreset.NONE && clip.sourceSpanMs > 0L) {
            SpeedRampEvaluator.speedAt(
                preset = clip.speedRamp,
                sourceTimeUs = player.currentPosition.coerceAtLeast(0L) * 1_000L,
                sourceDurationUs = clip.sourceSpanMs * 1_000L,
            )
        } else {
            ProjectTimeline.sanitizeSpeed(clip.playbackSpeed)
        }
        if (player.playbackParameters.speed != targetSpeed) {
            player.setPlaybackSpeed(targetSpeed)
        }
    }

    fun currentTimelinePositionMs(): Long {
        val playerIndex = player.currentMediaItemIndex
        val projectIndex = playableVideoIndices.getOrNull(playerIndex) ?: return 0L
        val activeClip = previewClips.getOrNull(projectIndex)
        val mediaPosMs = player.currentPosition.coerceAtLeast(0L)
        val positionInTimelineMs = if (activeClip != null && activeClip.sourceSpanMs > 0L && activeClip.speedRamp != SpeedRampPreset.NONE) {
            SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(
                sourceOffsetMs = mediaPosMs,
                sourceSpanMs = activeClip.sourceSpanMs,
                baseSpeed = activeClip.playbackSpeed,
                preset = activeClip.speedRamp,
            )
        } else {
            val activeSpeed = activeClip?.let { ProjectTimeline.sanitizeSpeed(it.playbackSpeed) }
                ?: Clip.DEFAULT_PLAYBACK_SPEED
            (mediaPosMs / activeSpeed).roundToLong()
        }
        return TimelineClock.playerToTimelineMs(
            clipDurationsMs = videoTimelineDurations,
            mediaItemIndex = projectIndex,
            positionInItemMs = positionInTimelineMs,
        )
    }

    fun currentAudioTimelinePositionMs(): Long? {
        val audioPlayerIndex = audioPlayer.currentMediaItemIndex
        val audioProjectIndex = playableAudioIndices.getOrNull(audioPlayerIndex) ?: return null
        val activeClip = audioClips.getOrNull(audioProjectIndex)
        val mediaPosMs = audioPlayer.currentPosition.coerceAtLeast(0L)
        val positionInTimelineMs = if (activeClip != null && activeClip.sourceSpanMs > 0L && activeClip.speedRamp != SpeedRampPreset.NONE) {
            SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(
                sourceOffsetMs = mediaPosMs,
                sourceSpanMs = activeClip.sourceSpanMs,
                baseSpeed = activeClip.playbackSpeed,
                preset = activeClip.speedRamp,
            )
        } else {
            val activeSpeed = activeClip?.let { ProjectTimeline.sanitizeSpeed(it.playbackSpeed) }
                ?: Clip.DEFAULT_PLAYBACK_SPEED
            (mediaPosMs / activeSpeed).roundToLong()
        }
        return TimelineClock.playerToTimelineMs(
            clipDurationsMs = audioTimelineDurations,
            mediaItemIndex = audioProjectIndex,
            positionInItemMs = positionInTimelineMs,
        )
    }

    fun applyActiveAudioParams(audioProjectIndex: Int, timelineMs: Long): Float {
        val clip = audioClips.getOrNull(audioProjectIndex)
        val baseVol = clip?.let { if (it.muted) 0f else ProjectTimeline.sanitizeVolume(it.volume) } ?: 1f
        val duckMult = if (clip?.audioEnhance?.autoDuckMusicEnabled == true && speechWindowsMs.isNotEmpty()) {
            AudioDuckingEnvelope.gainAt(timelineMs, speechWindowsMs).toFloat()
        } else {
            1f
        }
        val effectiveVol = (baseVol * duckMult).coerceIn(0f, 1f)
        val clipSpeed = if (clip != null && clip.speedRamp != SpeedRampPreset.NONE && clip.sourceSpanMs > 0L) {
            SpeedRampEvaluator.speedAt(
                preset = clip.speedRamp,
                sourceTimeUs = audioPlayer.currentPosition.coerceAtLeast(0L) * 1_000L,
                sourceDurationUs = clip.sourceSpanMs * 1_000L,
            )
        } else {
            clip?.let { ProjectTimeline.sanitizeSpeed(it.playbackSpeed) } ?: Clip.DEFAULT_PLAYBACK_SPEED
        }
        val audioClipPosMs = TimelineClock.timelineToPlayerPosition(audioTimelineDurations, timelineMs)?.second
            ?: audioPlayer.currentPosition.coerceAtLeast(0L)
        trackAudioProcessor.updatePositionMs(audioClipPosMs)
        if (effectiveVol <= 0f) {
            trackAudioProcessor.update(Clip.DEFAULT_AUDIO_BOOST, null)
        } else {
            trackAudioProcessor.update(
                audioBoost = clip?.audioBoost ?: Clip.DEFAULT_AUDIO_BOOST,
                enhance = clip?.audioEnhance,
            )
        }
        if (audioPlayer.volume != effectiveVol) {
            audioPlayer.volume = effectiveVol
        }
        if (audioPlayer.playbackParameters.speed != clipSpeed) {
            audioPlayer.setPlaybackSpeed(clipSpeed)
        }
        return clipSpeed
    }

    fun syncAudioToTimeline(timelineMs: Long, shouldPlay: Boolean) {
        if (audioTimelineDurations.isEmpty() || audioPlayer.mediaItemCount == 0) {
            audioPlayer.playWhenReady = false
            return
        }
        val totalAudioMs = audioTimelineDurations.sum()
        if (timelineMs >= totalAudioMs) {
            audioPlayer.playWhenReady = false
            return
        }
        val mapped = TimelineClock.timelineToPlayerPosition(audioTimelineDurations, timelineMs)
        val audioProjectIndex = mapped?.first
        val audioPlayerIndex = audioProjectIndex?.let { audioPlayerIndexByProjectIndex[it] }
        if (mapped != null && audioPlayerIndex != null && audioPlayerIndex in 0 until audioPlayer.mediaItemCount) {
            val audioClip = audioClips.getOrNull(audioProjectIndex)
            val sourceSeekMs = if (audioClip != null && audioClip.sourceSpanMs > 0L && audioClip.speedRamp != SpeedRampPreset.NONE) {
                SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
                    timelineOffsetMs = mapped.second,
                    sourceSpanMs = audioClip.sourceSpanMs,
                    baseSpeed = audioClip.playbackSpeed,
                    preset = audioClip.speedRamp,
                ).coerceAtLeast(0L)
            } else {
                val clipSpeed = audioClip?.let { ProjectTimeline.sanitizeSpeed(it.playbackSpeed) }
                    ?: Clip.DEFAULT_PLAYBACK_SPEED
                (mapped.second * clipSpeed).roundToLong().coerceAtLeast(0L)
            }
            if (audioPlayer.playbackState == Player.STATE_IDLE) {
                audioPlayer.prepare()
            }
            lastAudioResyncAtMs = SystemClock.elapsedRealtime()
            audioPlayer.seekTo(audioPlayerIndex, sourceSeekMs)
            applyActiveAudioParams(audioProjectIndex, timelineMs)
            audioPlayer.playWhenReady = shouldPlay
        } else {
            audioPlayer.playWhenReady = false
        }
    }

    fun correctAudioDrift(timelineMs: Long) {
        if (audioTimelineDurations.isEmpty() || audioPlayer.mediaItemCount == 0) {
            return
        }
        val totalAudioMs = audioTimelineDurations.sum()
        if (timelineMs >= totalAudioMs) {
            if (audioPlayer.playWhenReady) {
                audioPlayer.playWhenReady = false
            }
            return
        }
        val expectedProjectIndex = TimelineClock.timelineToPlayerPosition(audioTimelineDurations, timelineMs)?.first
        val expectedPlayerIndex = expectedProjectIndex?.let { audioPlayerIndexByProjectIndex[it] }
        if (expectedProjectIndex == null || expectedPlayerIndex == null || expectedPlayerIndex !in 0 until audioPlayer.mediaItemCount) {
            if (audioPlayer.playWhenReady) {
                audioPlayer.playWhenReady = false
            }
            return
        }
        if (player.isPlaying) {
            if (audioPlayer.playbackState == Player.STATE_BUFFERING) {
                // Let ExoPlayer finish buffering after a seek instead of re-seeking in a loop.
                return
            }
            if (!audioPlayer.playWhenReady || audioPlayer.playbackState == Player.STATE_ENDED) {
                syncAudioToTimeline(timelineMs, shouldPlay = true)
                return
            }
            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs - lastAudioResyncAtMs >= AUDIO_DRIFT_RESYNC_COOLDOWN_MS) {
                val actualAudioTimelineMs = currentAudioTimelinePositionMs()
                if (actualAudioTimelineMs != null && abs(actualAudioTimelineMs - timelineMs) > AUDIO_DRIFT_RESYNC_THRESHOLD_MS) {
                    syncAudioToTimeline(timelineMs, shouldPlay = true)
                    return
                }
            }
        }
        val currentAudioProjectIndex = playableAudioIndices.getOrNull(audioPlayer.currentMediaItemIndex)
            ?: expectedProjectIndex
        applyActiveAudioParams(currentAudioProjectIndex, timelineMs)
    }

    fun reportPosition(syncAudioSeek: Boolean = false) {
        val playerIndex = player.currentMediaItemIndex
        val projectIndex = playableVideoIndices.getOrNull(playerIndex)
        if (projectIndex != null && currentVideoProjectIndex != projectIndex) {
            currentVideoProjectIndex = projectIndex
        }
        applyActiveVideoParams(playerIndex)
        val timelineMs = currentTimelinePositionMs()
        latestOnPosition(timelineMs)
        if (syncAudioSeek) {
            syncAudioToTimeline(timelineMs, player.isPlaying)
        } else {
            correctAudioDrift(timelineMs)
        }
    }

    val videoStructureKey = remember(previewClips, playableVideoIndices) {
        playableVideoIndices.map { idx ->
            val clip = previewClips[idx]
            listOf(idx, clip.path, clip.isStillImage, clip.durationMs, clip.trimStartMs, clip.trimEndMs)
        }
    }
    val audioStructureKey = remember(audioClips, playableAudioIndices) {
        playableAudioIndices.map { idx ->
            val clip = audioClips[idx]
            listOf(idx, clip.path, clip.durationMs, clip.trimStartMs, clip.trimEndMs)
        }
    }

    LaunchedEffect(videoStructureKey) {
        val mediaItems = buildPreviewMediaItems(previewClips, playableVideoIndices)
        player.playWhenReady = false
        audioPlayer.playWhenReady = false
        currentVideoProjectIndex = playableVideoIndices.firstOrNull() ?: 0
        if (mediaItems.isEmpty()) {
            videoAudioProcessor.update(Clip.DEFAULT_AUDIO_BOOST, null)
            player.clearMediaItems()
            latestOnPosition(0L)
        } else {
            player.setMediaItems(mediaItems)
            applyActiveVideoParams(0)
            player.prepare()
            reportPosition(syncAudioSeek = true)
        }
    }

    LaunchedEffect(audioStructureKey) {
        val mediaItems = buildPreviewMediaItems(audioClips, playableAudioIndices)
        audioPlayer.playWhenReady = false
        if (mediaItems.isEmpty()) {
            trackAudioProcessor.update(Clip.DEFAULT_AUDIO_BOOST, null)
            audioPlayer.clearMediaItems()
        } else {
            audioPlayer.setMediaItems(mediaItems)
            audioPlayer.prepare()
            reportPosition(syncAudioSeek = true)
        }
    }

    // Apply live volume, boost, EQ, and speed changes in place without tearing down ExoPlayer or resetting to 0:00.
    LaunchedEffect(previewClips, audioClips, playableVideoIndices, playableAudioIndices) {
        if (playableVideoIndices.isNotEmpty()) {
            val idx = player.currentMediaItemIndex.coerceIn(0, playableVideoIndices.lastIndex)
            applyActiveVideoParams(idx)
        }
        if (playableAudioIndices.isNotEmpty()) {
            reportPosition(syncAudioSeek = false)
        }
    }

    LaunchedEffect(playPauseToggleRequestId) {
        if (playPauseToggleRequestId <= 0L) return@LaunchedEffect
        if (player.isPlaying) {
            player.pause()
            audioPlayer.pause()
        } else {
            if (player.playbackState == Player.STATE_ENDED) {
                player.seekTo(0, 0L)
            }
            player.play()
        }
    }

    LaunchedEffect(seekRequest?.requestId) {
        val request = seekRequest ?: return@LaunchedEffect
        val mapped = TimelineClock.timelineToPlayerPosition(
            clipDurationsMs = videoTimelineDurations,
            timelinePositionMs = request.timelinePositionMs,
        ) ?: return@LaunchedEffect
        val projectIndex = mapped.first
        val playerIndex = videoPlayerIndexByProjectIndex[projectIndex]
        val clampedMs = request.timelinePositionMs.coerceAtLeast(0L)
        currentVideoProjectIndex = projectIndex
        if (playerIndex != null && playerIndex in 0 until player.mediaItemCount) {
            applyActiveVideoParams(playerIndex)
            val videoClip = previewClips.getOrNull(projectIndex)
            val sourcePosMs = if (videoClip != null && videoClip.sourceSpanMs > 0L && videoClip.speedRamp != SpeedRampPreset.NONE) {
                SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
                    timelineOffsetMs = mapped.second,
                    sourceSpanMs = videoClip.sourceSpanMs,
                    baseSpeed = videoClip.playbackSpeed,
                    preset = videoClip.speedRamp,
                ).coerceAtLeast(0L)
            } else {
                val targetSpeed = videoClip?.let { ProjectTimeline.sanitizeSpeed(it.playbackSpeed) }
                    ?: Clip.DEFAULT_PLAYBACK_SPEED
                (mapped.second * targetSpeed).roundToLong().coerceAtLeast(0L)
            }
            if (request.isScrubbing) {
                if (player.isPlaying) {
                    player.pause()
                    audioPlayer.pause()
                }
                player.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            } else {
                player.setSeekParameters(SeekParameters.EXACT)
            }
            player.seekTo(playerIndex, sourcePosMs)
            latestOnPosition(clampedMs)
            syncAudioToTimeline(clampedMs, shouldPlay = !request.isScrubbing && player.isPlaying)
        } else {
            if (player.isPlaying) {
                player.pause()
            }
            latestOnPosition(clampedMs)
            syncAudioToTimeline(clampedMs, shouldPlay = false)
        }
    }

    DisposableEffect(player, audioPlayer, previewClips, audioClips, playableVideoIndices, playableAudioIndices) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                applyActiveVideoParams(player.currentMediaItemIndex)
                val timelineMs = currentTimelinePositionMs()
                latestOnPosition(timelineMs)
                if (playing) {
                    syncAudioToTimeline(timelineMs, shouldPlay = true)
                } else {
                    audioPlayer.pause()
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                val isExplicitSeek = reason == Player.DISCONTINUITY_REASON_SEEK ||
                    reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
                reportPosition(syncAudioSeek = isExplicitSeek)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val isExplicitSeek = reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
                reportPosition(syncAudioSeek = isExplicitSeek)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    audioPlayer.pause()
                }
                reportPosition()
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
        }
    }

    LaunchedEffect(player, isPlaying, previewClips, playableVideoIndices) {
        if (!isPlaying) return@LaunchedEffect
        while (true) {
            reportPosition()
            delay(POSITION_POLL_INTERVAL_MS)
        }
    }

    DisposableEffect(lifecycleOwner, player, audioPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                player.pause()
                audioPlayer.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(player, audioPlayer) {
        onDispose {
            audioPlayer.release()
            player.release()
        }
    }

    val activeClip = previewClips.getOrNull(currentVideoProjectIndex)
    val activeRotation = activeClip?.rotationDegrees ?: 0
    val activeFlipH = activeClip?.flipHorizontal == true
    val activeFlipV = activeClip?.flipVertical == true
    val activeCrop = activeClip?.crop?.sanitized()?.takeUnless { it.isIdentity }

    AndroidView(
        factory = { viewContext ->
            val inflated = LayoutInflater.from(viewContext)
                .inflate(R.layout.view_preview_player, null, false) as PlayerView
            inflated.apply {
                useController = true
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                this.player = player
            }
        },
        update = { playerView ->
            if (playerView.player !== player) {
                playerView.player = player
            }
            playerView.setBackgroundColor(backgroundArgb)
            playerView.setShutterBackgroundColor(backgroundArgb)
            // Apply crop zoom/pan and rotate/flip directly on the TextureView surface so playback controls stay upright.
            playerView.videoSurfaceView?.let { surface ->
                applySurfaceTransform(surface, activeRotation, activeFlipH, activeFlipV, activeCrop)
                if (activeCrop != null && (surface.width == 0 || surface.height == 0)) {
                    surface.post {
                        applySurfaceTransform(surface, activeRotation, activeFlipH, activeFlipV, activeCrop)
                    }
                }
            }
        },
        onRelease = { playerView ->
            playerView.player = null
        },
        modifier = modifier,
    )
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun buildPreviewMediaItems(
    clips: List<PreviewClip>,
    playableIndices: List<Int>,
): List<MediaItem> =
    playableIndices.mapNotNull { index ->
        val clip = clips.getOrNull(index) ?: return@mapNotNull null
        if (clip.path.isBlank()) return@mapNotNull null
        val uri = Uri.fromFile(File(clip.path))
        if (clip.isStillImage) {
            MediaItem.Builder()
                .setUri(uri)
                .setImageDurationMs(clip.durationMs.coerceAtLeast(1L))
                .build()
        } else if (clip.trimEndMs > 0L && clip.trimEndMs > clip.trimStartMs) {
            MediaItem.Builder()
                .setUri(uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(clip.trimStartMs.coerceAtLeast(0L))
                        .setEndPositionMs(clip.trimEndMs)
                        .build(),
                )
                .build()
        } else {
            MediaItem.fromUri(uri)
        }
    }

private fun applySurfaceTransform(
    surface: View,
    rotationDegrees: Int,
    flipHorizontal: Boolean,
    flipVertical: Boolean,
    crop: ClipCrop?,
) {
    val cropZoomX = if (crop != null && crop.widthFraction > 0f) 1f / crop.widthFraction else 1f
    val cropZoomY = if (crop != null && crop.heightFraction > 0f) 1f / crop.heightFraction else 1f
    val flipSignX = if (flipHorizontal) -1f else 1f
    val flipSignY = if (flipVertical) -1f else 1f
    val isQuarterTurn = ((rotationDegrees % 180) + 180) % 180 != 0
    val rotationFitScale = if (isQuarterTurn && surface.width > 0 && surface.height > 0) {
        val parentView = surface.parent as? View
        val stageW = (parentView?.width?.takeIf { it > 0 } ?: surface.width).toFloat()
        val stageH = (parentView?.height?.takeIf { it > 0 } ?: surface.height).toFloat()
        minOf(stageW / surface.height.toFloat(), stageH / surface.width.toFloat()).coerceIn(0.1f, 4f)
    } else {
        1f
    }
    surface.rotation = rotationDegrees.toFloat()
    surface.scaleX = flipSignX * cropZoomX * rotationFitScale
    surface.scaleY = flipSignY * cropZoomY * rotationFitScale
    surface.translationX = if (crop != null && surface.width > 0) {
        (0.5f - crop.centerX) * surface.width * cropZoomX * flipSignX
    } else {
        0f
    }
    surface.translationY = if (crop != null && surface.height > 0) {
        (0.5f - crop.centerY) * surface.height * cropZoomY * flipSignY
    } else {
        0f
    }
}
