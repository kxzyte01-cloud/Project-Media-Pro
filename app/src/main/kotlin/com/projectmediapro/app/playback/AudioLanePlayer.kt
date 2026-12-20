package com.projectmediapro.app.playback


import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.SilenceMediaSource
import com.projectmediapro.app.playback.dsp.AudioDspConfig
import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.SpeedRampPreset
import java.io.File
import kotlin.math.abs


/**
 * One positioned audio lane = ONE ExoPlayer playing a ConcatenatingMediaSource2 of
 * [SilenceMediaSource] gaps + clipped media items. Lane window position maps to absolute
 * timeline ms through [LaneClock]; drift against the master is corrected with a cooldown.
 * The error listener is attached exactly once at construction — never re-attached on edits.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class AudioLanePlayer(
    context: Context,
    val kind: AudioLaneKind,
    private val nowMs: () -> Long,
    private val memoryBudget: DeviceMemoryBudget? = null,
    private val onStateChanged: (() -> Unit)? = null,
    private val onError: (AudioLaneKind, PlaybackException) -> Unit,
) {
    val processor = LiveAudioEnhanceProcessor()
    val player: ExoPlayer = ExoPlayer.Builder(context, buildLiveAudioRenderersFactory(context, processor))
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    memoryBudget?.videoBufferMinMs ?: 2_500,
                    memoryBudget?.videoBufferMaxMs ?: 15_000,
                    500,
                    1_000,
                )
                .build(),
        )
        .build()
        .apply {
            playWhenReady = false
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus= */ false,
            )
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    onError(kind, error)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    onStateChanged?.invoke()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    onStateChanged?.invoke()
                }
            })
        }


    private val mediaSourceFactory = DefaultMediaSourceFactory(context)
    var clock: LaneClock = LaneClock(emptyList())
        private set
    private var enabled = true
    val isEnabled: Boolean get() = enabled
    private var lastAppliedSpeed = 1f
    private var lastSpeedChangeAtMs = 0L
    private var lastResyncAtMs = 0L
    private var lastSlotIndex = -1
    private var lastDspConfig: AudioDspConfig? = null


    val hasClips: Boolean
        get() = clock.slots.any { it is LaneSlot.ClipSlot }


    fun submit(slots: List<LaneSlot>) {
        clock = LaneClock(slots)
        lastSlotIndex = -1
        lastDspConfig = null
        lastAppliedSpeed = 1f
        player.setPlaybackSpeed(1f)
        processor.updateSpeed(1f)
        if (slots.isEmpty()) {
            player.clearMediaItems()
            return
        }
        val builder = ConcatenatingMediaSource2.Builder()
        var addedCount = 0
        for (slot in slots) {
            val placeholderMs = slot.playerDurationMs.coerceIn(1L, Long.MAX_VALUE / 1_000L)
            when (slot) {
                is LaneSlot.Silence -> {
                    builder.add(
                        SilenceMediaSource(placeholderMs * 1_000L),
                        placeholderMs,
                    )
                    addedCount++
                }
                is LaneSlot.ClipSlot -> {
                    val clip = slot.clip
                    val safeStart = clip.trimStartMs.coerceAtLeast(0L)
                    val endMs = PlaybackSanitize.saturatingAdd(safeStart, placeholderMs)
                    val hasStartTrim = safeStart > 0L
                    val hasEndTrim = (clip.sourceDurationMs <= 0L && endMs > safeStart) ||
                        (clip.sourceDurationMs > 0L && endMs < clip.sourceDurationMs) ||
                        slot.playerDurationMs < clip.sourceSpanMs
                    val itemBuilder = MediaItem.Builder().setUri(Uri.fromFile(File(clip.path)))
                    if (hasStartTrim || hasEndTrim) {
                        val clipBuilder = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(safeStart)
                        if (hasEndTrim) clipBuilder.setEndPositionMs(endMs)
                        itemBuilder.setClippingConfiguration(clipBuilder.build())
                    }
                    builder.add(
                        mediaSourceFactory.createMediaSource(itemBuilder.build()),
                        placeholderMs,
                    )
                    addedCount++
                }
            }
        }
        if (addedCount == 0) {
            player.clearMediaItems()
            return
        }
        player.setMediaSource(builder.build())
        player.prepare()
    }


    /** Refresh non-structural audio DSP configs (volume, mute, fades, EQ, duck) without tearing down MediaSource. */
    fun updateAudioConfigs(clips: List<PlaybackAudioClip>) {
        if (clock.slots.isEmpty() || clips.isEmpty()) return
        val byId = clips.associateBy { it.clipId }
        val updatedSlots = clock.slots.map { slot ->
            when (slot) {
                is LaneSlot.Silence -> slot
                is LaneSlot.ClipSlot -> {
                    val fresh = byId[slot.clip.clipId]
                    if (fresh != null) slot.copy(clip = fresh) else slot
                }
            }
        }
        clock = LaneClock(updatedSlots)
        lastDspConfig = null
    }


    fun currentTimelineMs(): Long = clock.playerToTimeline(player.currentPosition.coerceAtLeast(0L))


    fun seekToTimeline(timelineMs: Long) {
        if (clock.slots.isEmpty()) return
        lastResyncAtMs = nowMs()
        player.seekTo(clock.timelineToPlayerPosition(timelineMs))
    }


    fun setEnabled(value: Boolean) {
        enabled = value
        if (!value) {
            player.playWhenReady = false
            player.volume = 0f
        }
    }


    /** Per-tick sync: slot params, throttled ramp speed, drift correction, transport. */
    fun sync(timelineMs: Long, playing: Boolean, duckGain: Float, monitorVolume: Float) {
        if (!enabled || clock.slots.isEmpty()) return
        val entry = clock.slotAtTimeline(timelineMs)
        if (entry != null) {
            val slot = entry.slot
            if (slot is LaneSlot.ClipSlot) {
                val clip = slot.clip
                val clipLocalMs = (timelineMs - entry.timelineStartMs)
                    .coerceIn(0L, slot.timelineDurationMs)
                processor.updatePositionMs(clipLocalMs)
                val targetConfig = if (
                    lastDspConfig != null &&
                    lastSlotIndex == entry.index &&
                    lastDspConfig?.duckTargetGain == duckGain &&
                    lastDspConfig?.clipDurationMs == slot.timelineDurationMs
                ) {
                    lastDspConfig
                } else {
                    clip.audio.copy(
                        clipDurationMs = slot.timelineDurationMs,
                        duckTargetGain = duckGain,
                    ).also { lastDspConfig = it }
                }
                if (targetConfig != null) processor.update(targetConfig)
                val sourcePos = (player.currentPosition - entry.playerStartMs)
                    .coerceIn(0L, slot.playerDurationMs)
                val targetSpeed = if (clip.speedRamp != SpeedRampPreset.NONE) {
                    PlaybackSanitize.speed(
                        SpeedRampEvaluator.speedAt(
                            preset = clip.speedRamp,
                            sourceTimeUs = sourcePos * 1_000L,
                            sourceDurationUs = clip.sourceSpanMs.coerceAtLeast(1L) * 1_000L,
                        ),
                    )
                } else {
                    PlaybackSanitize.speed(clip.playbackSpeed)
                }
                processor.updateSpeed(targetSpeed)
                applySpeedThrottled(targetSpeed, force = entry.index != lastSlotIndex)
            } else {
                if (lastDspConfig != null) {
                    lastDspConfig = null
                    processor.update(AudioDspConfig())
                }
                applySpeedThrottled(1f, force = entry.index != lastSlotIndex)
            }
            lastSlotIndex = entry.index
        }
        if (player.volume != monitorVolume) player.volume = monitorVolume
        val inActiveClip = entry?.slot is LaneSlot.ClipSlot
        if (playing && inActiveClip && player.playbackState != Player.STATE_BUFFERING) {
            val expectedPlayerPos = clock.timelineToPlayerPosition(timelineMs)
            val driftMs = clock.playerToTimeline(player.currentPosition) - timelineMs
            val sinceLastResync = nowMs() - lastResyncAtMs
            if ((player.playbackState == Player.STATE_ENDED && sinceLastResync >= AudioLaneScheduler.DRIFT_RESYNC_COOLDOWN_MS) ||
                AudioLaneScheduler.shouldResync(driftMs, sinceLastResync, isBuffering = false)
            ) {
                lastResyncAtMs = nowMs()
                player.seekTo(expectedPlayerPos)
            }
        }
        val shouldPlay = playing && timelineMs < clock.totalTimelineMs
        if (player.playWhenReady != shouldPlay) player.playWhenReady = shouldPlay
        if (shouldPlay && player.playbackState == Player.STATE_IDLE) {
            player.seekTo(clock.timelineToPlayerPosition(timelineMs))
            player.prepare()
        }
    }


    private fun applySpeedThrottled(target: Float, force: Boolean) {
        val now = nowMs()
        val changedEnough = abs(target - lastAppliedSpeed) > 0.02f
        if (player.playbackParameters.speed != target &&
            (force || (changedEnough && now - lastSpeedChangeAtMs >= SPEED_CHANGE_MIN_INTERVAL_MS))
        ) {
            player.setPlaybackSpeed(target)
            lastAppliedSpeed = target
            lastSpeedChangeAtMs = now
        }
    }


    fun release() {
        player.release()
    }


    companion object {
        const val SPEED_CHANGE_MIN_INTERVAL_MS: Long = 250L
    }
}
