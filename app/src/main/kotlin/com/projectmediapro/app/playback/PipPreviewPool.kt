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
import com.projectmediapro.app.playback.effects.ChromaKeyGlEffect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToLong


/**
 * Bounded LRU pool of PiP preview decoders (default max 2 concurrent video decoders alongside
 * the main player) so entering/exiting PiP windows never creates/destroys players per frame
 * and never exhausts device MediaCodec limits. Each pooled player owns ONE persistent
 * [ChromaKeyGlEffect] whose uniforms update lock-free — zero setVideoEffects rebuilds on drags.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PipPreviewPool(
    private val context: Context,
    private val maxPlayers: Int = 2,
    private val nowMs: () -> Long,
    private val memoryBudget: DeviceMemoryBudget? = null,
    private val onError: (String, PlaybackException) -> Unit,
    private val onPoolOverflow: (() -> Unit)? = null,
    registerCacheTrimmer: ((() -> Unit) -> () -> Unit)? = null,
) {
    private class Entry(
        val clipId: String,
        val player: ExoPlayer,
        val chroma: ChromaKeyGlEffect,
        var structuralKey: List<Any?>,
        var lastUsedMs: Long,
        var lastSeekAtMs: Long,
    )


    private val entries = LinkedHashMap<String, Entry>()
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()
    private var activeTickIds: Set<String> = emptySet()
    private var unregisterCacheTrimmer: (() -> Unit)? = null


    init {
        unregisterCacheTrimmer = registerCacheTrimmer?.invoke { releaseIdle() }
    }


    fun playerFor(clipId: String): ExoPlayer? = entries[clipId]?.player


    /** Acquires/refreshes the pooled player for a visible PiP; honors trim + constant speed. */
    fun sync(clip: PlaybackPipClip, timelineMs: Long, playing: Boolean, monitorVolume: Float) {
        if (clip.path.isBlank() || !clip.isVisibleAt(timelineMs)) return
        val now = nowMs()
        var entry = entries[clip.clipId]
        val key = clip.structuralKey()
        if (entry != null && entry.structuralKey != key) {
            entry.player.release()
            entries.remove(clip.clipId)
            entry = null
            _version.value += 1
        }
        val speed = PlaybackSanitize.speed(clip.playbackSpeed)
        val localTimelineMs = (timelineMs - clip.startTimeMs.coerceAtLeast(0L))
            .coerceIn(0L, clip.durationMs)
        val span = (clip.trimEndMs - clip.trimStartMs).coerceAtLeast(1L)
        val sourcePos = (localTimelineMs * speed).roundToLong().coerceIn(0L, span)
        var freshlyCreated = false
        if (entry == null) {
            val capacity = maxPlayers.coerceAtLeast(1)
            while (entries.size >= capacity) {
                val lru = entries.entries
                    .filter { it.key !in activeTickIds }
                    .minByOrNull { it.value.lastUsedMs } ?: break
                lru.value.player.release()
                entries.remove(lru.key)
            }
            if (entries.size >= capacity) {
                onPoolOverflow?.invoke()
                return
            }
            entry = createEntry(clip, key, now, initialSourcePosMs = sourcePos)
            entries[clip.clipId] = entry
            _version.value += 1
            freshlyCreated = true
        }
        entry.lastUsedMs = now
        entry.chroma.update(clip.chroma)
        if (entry.player.playbackParameters.speed != speed) entry.player.setPlaybackSpeed(speed)
        val targetVolume = if (clip.muted) 0f else PlaybackSanitize.volume(clip.volume) * monitorVolume
        if (entry.player.volume != targetVolume) entry.player.volume = targetVolume
        if (!freshlyCreated) {
            val drift = abs(entry.player.currentPosition - sourcePos)
            if ((!playing && drift > 0L) || drift > SEEK_DRIFT_THRESHOLD_MS) {
                if (now - entry.lastSeekAtMs >= SEEK_MIN_INTERVAL_MS || !playing) {
                    entry.lastSeekAtMs = now
                    entry.player.seekTo(sourcePos)
                }
            }
        }
        if (entry.player.playWhenReady != playing) entry.player.playWhenReady = playing
        if (playing && entry.player.playbackState == Player.STATE_IDLE) {
            entry.player.seekTo(sourcePos)
            entry.player.prepare()
        }
    }


    fun markActive(ids: Set<String>) {
        val snapshot = ids.toSet()
        activeTickIds = snapshot
        val stale = entries.keys.filter { it !in snapshot }
        for (id in stale) {
            val entry = entries[id] ?: continue
            entry.player.playWhenReady = false
        }
    }

    fun pauseAll() {
        for (entry in entries.values) {
            entry.player.playWhenReady = false
        }
    }


    /** Memory-trim entry point via AppContainer.registerCacheTrimmer: drop everything idle. */
    fun releaseIdle() {
        val idle = entries.entries.filter { it.key !in activeTickIds }
        if (idle.isNotEmpty()) {
            for (item in idle) {
                item.value.player.release()
                entries.remove(item.key)
            }
            _version.value += 1
        }
    }


    fun release() {
        unregisterCacheTrimmer?.invoke()
        unregisterCacheTrimmer = null
        for (entry in entries.values) entry.player.release()
        entries.clear()
        activeTickIds = emptySet()
        _version.value += 1
    }


    private fun createEntry(
        clip: PlaybackPipClip,
        key: List<Any?>,
        now: Long,
        initialSourcePosMs: Long,
    ): Entry {
        val chroma = ChromaKeyGlEffect().also { it.update(clip.chroma) }
        val player = ExoPlayer.Builder(context)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        memoryBudget?.videoBufferMinMs ?: 1_500,
                        memoryBudget?.videoBufferMaxMs ?: 6_000,
                        500,
                        1_000,
                    )
                    .build(),
            )
            .build()
            .apply {
                playWhenReady = false
                repeatMode = Player.REPEAT_MODE_OFF
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    /* handleAudioFocus= */ false,
                )
                setVideoEffects(listOf(chroma))
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        onError(clip.clipId, error)
                    }
                })
            }
        val safeStart = clip.trimStartMs.coerceAtLeast(0L)
        val hasStartTrim = safeStart > 0L
        val hasEndTrim = clip.trimEndMs > safeStart
        val itemBuilder = MediaItem.Builder().setUri(Uri.fromFile(File(clip.path)))
        if (hasStartTrim || hasEndTrim) {
            val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(safeStart)
            if (hasEndTrim) clipBuilder.setEndPositionMs(clip.trimEndMs)
            itemBuilder.setClippingConfiguration(clipBuilder.build())
        }
        val item = itemBuilder.build()
        player.setMediaItem(item, initialSourcePosMs.coerceAtLeast(0L))
        player.prepare()
        return Entry(clip.clipId, player, chroma, key, now, now)
    }


    companion object {
        const val SEEK_DRIFT_THRESHOLD_MS: Long = 300L
        const val SEEK_MIN_INTERVAL_MS: Long = 120L

    }
}
