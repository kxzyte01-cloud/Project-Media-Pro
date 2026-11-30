package com.projectmediapro.app.editor

import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ProjectTimeline

/**
 * One resolved block on the timeline. [startDp]/[widthDp] are exact linear projections of
 * [startMs]/[durationMs] through [TimelineScale], with no minimum-width inflation and no inter-block
 * gaps, so a block's left edge always lands on the same dp the ruler assigns to [startMs].
 */
data class TimelineClipSpan(
    val index: Int,
    val clip: Clip,
    val startMs: Long,
    val durationMs: Long,
    val startDp: Float,
    val widthDp: Float,
) {
    val clipId: String get() = clip.id
    val number: Int get() = index + 1
    val endMs: Long get() = ProjectTimeline.saturatingAdd(startMs, durationMs)
    val endDp: Float get() = startDp + widthDp

    fun containsMs(timeMs: Long): Boolean = timeMs >= startMs && timeMs < endMs
}

/**
 * Single authority for timeline geometry.
 *
 * The timeline axis is strictly linear: `dp == ms / 1000 * dpPerSecond`. Every consumer — ruler
 * ticks and labels, the fixed centre playhead, sequential video/audio lanes, timed overlay/text
 * lanes, scrub hit-testing and drag-to-trim deltas — converts through this object, so they cannot
 * drift apart.
 *
 * Pure JVM: no Compose imports, dp values are plain [Float].
 */
class TimelineGeometry private constructor(
    val dpPerSecond: Float,
    val totalDurationMs: Long,
    /** Width of the real time region, excluding trailing scroll padding. */
    val timelineWidthDp: Float,
    /** Scrollable column width, including trailing padding. */
    val contentWidthDp: Float,
    val videoSpans: List<TimelineClipSpan>,
    val audioSpans: List<TimelineClipSpan>,
) {

    fun msToDp(ms: Long): Float = TimelineScale.msToDp(ms, dpPerSecond)

    /** Absolute dp to timeline ms, clamped to the project extent. */
    fun dpToMs(dp: Float): Long =
        TimelineScale.dpToMs(dp, dpPerSecond).coerceIn(0L, totalDurationMs)

    /** Signed drag delta in dp to signed milliseconds. Never clamped. */
    fun signedDpToMs(deltaDp: Float): Long = TimelineScale.signedDpToMs(deltaDp, dpPerSecond)

    fun videoSpanAtMs(timeMs: Long): TimelineClipSpan? = spanAtMs(videoSpans, timeMs)

    fun audioSpanAtMs(timeMs: Long): TimelineClipSpan? = spanAtMs(audioSpans, timeMs)

    /**
     * Span for a free-timed overlay or text clip. These use [Clip.durationMs] directly, matching
     * [TimelineClock.isOverlayVisibleAt]; sequential video/audio spans use
     * [ProjectTimeline.effectiveDurationMs], matching [TimelineClock.activeClipAt].
     */
    fun timedSpan(index: Int, clip: Clip): TimelineClipSpan {
        val startMs = clip.startTimeMs.coerceAtLeast(0L)
        val durationMs = clip.durationMs.coerceAtLeast(0L)
        return TimelineClipSpan(
            index = index,
            clip = clip,
            startMs = startMs,
            durationMs = durationMs,
            startDp = msToDp(startMs),
            widthDp = msToDp(durationMs),
        )
    }

    /**
     * Greedy row packing for timed lanes using true linear widths, so a row break reflects a real
     * time overlap instead of an inflated block collision.
     */
    fun packTimedRows(clips: List<Clip>): List<List<TimelineClipSpan>> {
        if (clips.isEmpty()) return emptyList()
        val rows = mutableListOf<MutableList<TimelineClipSpan>>()
        val rowRightEdgesDp = mutableListOf<Float>()
        clips.forEachIndexed { index, clip ->
            val span = timedSpan(index, clip)
            val targetRow = rowRightEdgesDp.indexOfFirst { rightEdge ->
                span.startDp >= rightEdge + TIMED_ROW_GAP_DP
            }
            if (targetRow >= 0) {
                rows[targetRow].add(span)
                rowRightEdgesDp[targetRow] = span.endDp
            } else {
                rows.add(mutableListOf(span))
                rowRightEdgesDp.add(span.endDp)
            }
        }
        return rows
    }

    companion object {
        const val MIN_CONTENT_WIDTH_DP: Float = 240f
        const val TRAILING_PAD_DP: Float = 64f
        const val MIN_TOTAL_DURATION_MS: Long = 1_000L

        /** Two 14 dp handles plus 2 dp of breathing room. */
        const val MIN_TRIM_WIDTH_DP: Float = 30f
        /** Minimum inner width before the block label is drawn. */
        const val MIN_LABEL_WIDTH_DP: Float = 18f
        /** Minimum inner width before the duration readout is drawn. */
        const val MIN_DURATION_WIDTH_DP: Float = 34f
        /** Minimum block width before the mute badge is drawn. */
        const val MIN_BADGE_WIDTH_DP: Float = 40f

        private const val TIMED_ROW_GAP_DP: Float = 6f

        fun build(
            dpPerSecond: Float,
            videoClips: List<Clip>,
            audioClips: List<Clip> = emptyList(),
            overlayClips: List<Clip> = emptyList(),
            textClips: List<Clip> = emptyList(),
            projectDurationMs: Long = 0L,
        ): TimelineGeometry {
            val safeZoom = TimelineScale.clampZoom(dpPerSecond)
            val videoSpans = sequentialSpans(videoClips, safeZoom)
            val audioSpans = sequentialSpans(audioClips, safeZoom)
            val totalDurationMs = maxOf(
                projectDurationMs.coerceAtLeast(0L),
                videoSpans.lastOrNull()?.endMs ?: 0L,
                audioSpans.lastOrNull()?.endMs ?: 0L,
                timedExtentMs(overlayClips),
                timedExtentMs(textClips),
                MIN_TOTAL_DURATION_MS,
            )
            val timelineWidthDp = TimelineScale.msToDp(totalDurationMs, safeZoom)
                .coerceAtLeast(MIN_CONTENT_WIDTH_DP)
            return TimelineGeometry(
                dpPerSecond = safeZoom,
                totalDurationMs = totalDurationMs,
                timelineWidthDp = timelineWidthDp,
                contentWidthDp = timelineWidthDp + TRAILING_PAD_DP,
                videoSpans = videoSpans,
                audioSpans = audioSpans,
            )
        }

        private fun sequentialSpans(
            clips: List<Clip>,
            dpPerSecond: Float,
        ): List<TimelineClipSpan> {
            if (clips.isEmpty()) return emptyList()
            val spans = ArrayList<TimelineClipSpan>(clips.size)
            var cursorMs = 0L
            clips.forEachIndexed { index, clip ->
                val durationMs = ProjectTimeline.effectiveDurationMs(clip).coerceAtLeast(0L)
                spans.add(
                    TimelineClipSpan(
                        index = index,
                        clip = clip,
                        startMs = cursorMs,
                        durationMs = durationMs,
                        startDp = TimelineScale.msToDp(cursorMs, dpPerSecond),
                        widthDp = TimelineScale.msToDp(durationMs, dpPerSecond),
                    ),
                )
                cursorMs = ProjectTimeline.saturatingAdd(cursorMs, durationMs)
            }
            return spans
        }

        private fun timedExtentMs(clips: List<Clip>): Long {
            var extentMs = 0L
            for (clip in clips) {
                val endMs = ProjectTimeline.saturatingAdd(
                    clip.startTimeMs.coerceAtLeast(0L),
                    clip.durationMs.coerceAtLeast(0L),
                )
                if (endMs > extentMs) extentMs = endMs
            }
            return extentMs
        }

        private fun spanAtMs(
            spans: List<TimelineClipSpan>,
            timeMs: Long,
        ): TimelineClipSpan? {
            if (spans.isEmpty()) return null
            val target = timeMs.coerceAtLeast(0L)
            for (index in spans.indices) {
                val span = spans[index]
                if (span.durationMs <= 0L) continue
                if (span.containsMs(target)) return span
                if (index == spans.lastIndex) return span
            }
            return spans.last()
        }
    }
}
