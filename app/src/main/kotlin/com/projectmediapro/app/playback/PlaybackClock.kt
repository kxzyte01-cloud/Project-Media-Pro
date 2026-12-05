package com.projectmediapro.app.playback


import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.SpeedRampPreset
import kotlin.math.roundToLong


/**
 * Pure bidirectional master-clock mapping for the sequential main track.
 * Timeline domain honors per-segment speed + ramps; player domain is source-media milliseconds
 * relative to each item's clip start. Missing segments keep their timeline extent but have no
 * player index, so seeks through a gap clamp to the nearest playable boundary.
 */
class PlaybackClock(val segments: List<PlaybackVideoSegment>) {


    data class Entry(
        val index: Int,
        val segment: PlaybackVideoSegment,
        val timelineStartMs: Long,
        val timelineDurationMs: Long,
        val playerIndex: Int?,
    ) {
        val timelineEndMs: Long
            get() = PlaybackSanitize.saturatingAdd(timelineStartMs, timelineDurationMs)
    }


    data class VideoSeekTarget(
        val playerIndex: Int,
        val sourcePositionMs: Long,
        val entry: Entry,
    )


    val entries: List<Entry>
    val playableCount: Int
    val totalTimelineMs: Long


    private val byPlayerIndex: Map<Int, Entry>


    init {
        val built = ArrayList<Entry>(segments.size)
        var cursor = 0L
        var playerIdx = 0
        for (i in segments.indices) {
            val segment = segments[i]
            val duration = segment.timelineDurationMs
            val pIdx = if (segment.isPlayable) playerIdx++ else null
            built.add(Entry(i, segment, cursor, duration, pIdx))
            cursor = PlaybackSanitize.saturatingAdd(cursor, duration)
        }
        entries = built
        playableCount = playerIdx
        totalTimelineMs = cursor
        byPlayerIndex = built.filter { it.playerIndex != null }.associateBy { requireNotNull(it.playerIndex) }
    }


    fun activeAt(timelineMs: Long): Entry? {
        if (entries.isEmpty()) return null
        val target = timelineMs.coerceAtLeast(0L)
        for (entry in entries) {
            if (entry.timelineDurationMs <= 0L) continue
            if (target < entry.timelineEndMs) return entry
        }
        return entries.last()
    }


    fun entryByPlayerIndex(playerIndex: Int): Entry? = byPlayerIndex[playerIndex]


    fun timelineToSource(timelineMs: Long): VideoSeekTarget? {
        val active = activeAt(timelineMs) ?: return null
        val target = timelineMs.coerceIn(0L, totalTimelineMs)
        val resolved = if (active.playerIndex != null) {
            active
        } else {
            entries.firstOrNull { it.index > active.index && it.playerIndex != null }
                ?: entries.lastOrNull { it.index < active.index && it.playerIndex != null }
                ?: return null
        }
        val posInClip = (target - resolved.timelineStartMs).coerceIn(0L, resolved.timelineDurationMs)
        val playerIndex = requireNotNull(resolved.playerIndex)
        return VideoSeekTarget(playerIndex, toSourcePosition(resolved, posInClip), resolved)
    }


    fun playerToTimeline(playerIndex: Int, sourcePositionMs: Long): Long {
        val entry = byPlayerIndex[playerIndex] ?: return 0L
        val posInClip = fromSourcePosition(entry, sourcePositionMs.coerceAtLeast(0L))
        return PlaybackSanitize.saturatingAdd(entry.timelineStartMs, posInClip)
    }


    fun toSourcePosition(entry: Entry, positionInClipMs: Long): Long {
        val segment = entry.segment
        if (segment.isStillImage) {
            return positionInClipMs.coerceIn(0L, entry.timelineDurationMs)
        }
        val span = segment.sourceSpanMs.coerceAtLeast(1L)
        val speed = PlaybackSanitize.speed(segment.playbackSpeed)
        return if (segment.speedRamp != SpeedRampPreset.NONE) {
            SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
                timelineOffsetMs = positionInClipMs,
                sourceSpanMs = span,
                baseSpeed = speed,
                preset = segment.speedRamp,
            ).coerceIn(0L, span)
        } else {
            (positionInClipMs * speed).roundToLong().coerceIn(0L, span)
        }
    }


    fun fromSourcePosition(entry: Entry, sourcePositionMs: Long): Long {
        val segment = entry.segment
        if (segment.isStillImage) {
            return sourcePositionMs.coerceIn(0L, entry.timelineDurationMs)
        }
        val span = segment.sourceSpanMs.coerceAtLeast(1L)
        val speed = PlaybackSanitize.speed(segment.playbackSpeed)
        return if (segment.speedRamp != SpeedRampPreset.NONE) {
            SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(
                sourceOffsetMs = sourcePositionMs.coerceIn(0L, span),
                sourceSpanMs = span,
                baseSpeed = speed,
                preset = segment.speedRamp,
            ).coerceIn(0L, entry.timelineDurationMs)
        } else {
            (sourcePositionMs / speed).roundToLong().coerceIn(0L, entry.timelineDurationMs)
        }
    }


    companion object {
        fun frameStepMs(frameRate: Float, frames: Int): Long {
            val perFrame = 1_000f / PlaybackSanitize.frameRate(frameRate)
            return (perFrame * frames).roundToLong()
        }
    }
}
