package com.projectmediapro.app.playback


import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.SpeedRampPreset
import kotlin.math.abs
import kotlin.math.roundToLong


/** One slot in a lane's absolute timeline: streaming silence or a positioned clip. */
sealed interface LaneSlot {
    val playerDurationMs: Long
    val timelineDurationMs: Long


    data class Silence(override val playerDurationMs: Long) : LaneSlot {
        override val timelineDurationMs: Long get() = playerDurationMs
    }


    data class ClipSlot(
        val clip: PlaybackAudioClip,
        override val playerDurationMs: Long,
        override val timelineDurationMs: Long,
    ) : LaneSlot
}


/**
 * Builds sample-accurate positioned lane slot tables: leading silence, clip, gaps, trailing pad.
 * Same-lane overlaps are non-destructively trimmed (earlier clip yields to the next start) —
 * the export planner applies the identical policy so preview == export.
 */
object AudioLaneScheduler {
    const val DRIFT_RESYNC_THRESHOLD_MS: Long = 150L
    const val DRIFT_RESYNC_COOLDOWN_MS: Long = 3_000L
    private const val MIN_SLOT_MS: Long = 1L


    fun build(clips: List<PlaybackAudioClip>, totalDurationMs: Long): List<LaneSlot> {
        val playable = clips.filter { it.isPlayable }.sortedBy { it.startTimeMs.coerceAtLeast(0L) }
        if (playable.isEmpty()) {
            val pad = totalDurationMs.coerceAtLeast(MIN_SLOT_MS)
            return listOf(LaneSlot.Silence(pad))
        }
        val slots = ArrayList<LaneSlot>(playable.size * 2 + 2)
        var cursorTimeline = 0L
        for (i in playable.indices) {
            val clip = playable[i]
            val start = clip.startTimeMs.coerceAtLeast(0L)
            var timelineSpan = clip.timelineDurationMs
            val nextStart = playable.getOrNull(i + 1)?.startTimeMs?.coerceAtLeast(0L)
            if (nextStart != null) {
                val available = (nextStart - start).coerceAtLeast(0L)
                if (timelineSpan > available) timelineSpan = available
            }
            if (timelineSpan < MIN_SLOT_MS) continue
            if (start > cursorTimeline) {
                slots.add(LaneSlot.Silence(start - cursorTimeline))
                cursorTimeline = start
            }
            val speed = PlaybackSanitize.speed(clip.playbackSpeed)
            val sourceSpan = if (clip.speedRamp != SpeedRampPreset.NONE) {
                SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
                    timelineOffsetMs = timelineSpan,
                    sourceSpanMs = clip.sourceSpanMs.coerceAtLeast(1L),
                    baseSpeed = speed,
                    preset = clip.speedRamp,
                ).coerceAtLeast(MIN_SLOT_MS)
            } else {
                (timelineSpan * speed).roundToLong().coerceAtLeast(MIN_SLOT_MS)
            }
            slots.add(LaneSlot.ClipSlot(clip, sourceSpan, timelineSpan))
            cursorTimeline = PlaybackSanitize.saturatingAdd(cursorTimeline, timelineSpan)
        }
        if (slots.isEmpty()) {
            return listOf(LaneSlot.Silence(totalDurationMs.coerceAtLeast(MIN_SLOT_MS)))
        }
        if (totalDurationMs > cursorTimeline) {
            slots.add(LaneSlot.Silence(totalDurationMs - cursorTimeline))
        }
        return slots
    }


    fun shouldResync(driftMs: Long, msSinceLastResync: Long, isBuffering: Boolean): Boolean =
        !isBuffering &&
            abs(driftMs) > DRIFT_RESYNC_THRESHOLD_MS &&
            msSinceLastResync >= DRIFT_RESYNC_COOLDOWN_MS
}


/** Bidirectional mapping between a lane player's window position and absolute timeline ms. */
class LaneClock(val slots: List<LaneSlot>) {


    data class SlotEntry(
        val index: Int,
        val slot: LaneSlot,
        val playerStartMs: Long,
        val timelineStartMs: Long,
    ) {
        val playerEndMs: Long get() = playerStartMs + slot.playerDurationMs
        val timelineEndMs: Long get() = timelineStartMs + slot.timelineDurationMs
    }


    val entries: List<SlotEntry>
    val totalTimelineMs: Long
    val totalPlayerMs: Long


    init {
        val built = ArrayList<SlotEntry>(slots.size)
        var playerCursor = 0L
        var timelineCursor = 0L
        for (i in slots.indices) {
            val slot = slots[i]
            built.add(SlotEntry(i, slot, playerCursor, timelineCursor))
            playerCursor += slot.playerDurationMs
            timelineCursor += slot.timelineDurationMs
        }
        entries = built
        totalPlayerMs = playerCursor
        totalTimelineMs = timelineCursor
    }


    fun slotAtTimeline(timelineMs: Long): SlotEntry? {
        if (entries.isEmpty()) return null
        val target = timelineMs.coerceAtLeast(0L)
        for (entry in entries) {
            if (target < entry.timelineEndMs) return entry
        }
        return entries.last()
    }


    fun timelineToPlayerPosition(timelineMs: Long): Long {
        val entry = slotAtTimeline(timelineMs) ?: return 0L
        val target = timelineMs.coerceIn(0L, totalTimelineMs)
        val posInSlot = (target - entry.timelineStartMs).coerceIn(0L, entry.slot.timelineDurationMs)
        return entry.playerStartMs + slotToPlayerOffset(entry.slot, posInSlot)
    }


    fun playerToTimeline(playerPositionMs: Long): Long {
        if (entries.isEmpty()) return 0L
        val target = playerPositionMs.coerceIn(0L, totalPlayerMs)
        for (entry in entries) {
            if (target < entry.playerEndMs || entry.index == entries.lastIndex) {
                val offset = (target - entry.playerStartMs).coerceIn(0L, entry.slot.playerDurationMs)
                return entry.timelineStartMs + playerToSlotOffset(entry.slot, offset)
            }
        }
        return totalTimelineMs
    }


    private fun slotToPlayerOffset(slot: LaneSlot, timelineOffsetMs: Long): Long = when (slot) {
        is LaneSlot.Silence -> timelineOffsetMs
        is LaneSlot.ClipSlot -> {
            val clip = slot.clip
            val speed = PlaybackSanitize.speed(clip.playbackSpeed)
            if (clip.speedRamp != SpeedRampPreset.NONE) {
                SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
                    timelineOffsetMs = timelineOffsetMs,
                    sourceSpanMs = clip.sourceSpanMs.coerceAtLeast(1L),
                    baseSpeed = speed,
                    preset = clip.speedRamp,
                ).coerceIn(0L, slot.playerDurationMs)
            } else {
                (timelineOffsetMs * speed).roundToLong().coerceIn(0L, slot.playerDurationMs)
            }
        }
    }


    private fun playerToSlotOffset(slot: LaneSlot, playerOffsetMs: Long): Long = when (slot) {
        is LaneSlot.Silence -> playerOffsetMs
        is LaneSlot.ClipSlot -> {
            val clip = slot.clip
            val speed = PlaybackSanitize.speed(clip.playbackSpeed)
            if (clip.speedRamp != SpeedRampPreset.NONE) {
                SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(
                    sourceOffsetMs = playerOffsetMs,
                    sourceSpanMs = clip.sourceSpanMs.coerceAtLeast(1L),
                    baseSpeed = speed,
                    preset = clip.speedRamp,
                ).coerceIn(0L, slot.timelineDurationMs)
            } else {
                (playerOffsetMs / speed).roundToLong().coerceIn(0L, slot.timelineDurationMs)
            }
        }
    }
}
