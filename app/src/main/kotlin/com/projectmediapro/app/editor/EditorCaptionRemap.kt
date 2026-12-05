package com.projectmediapro.app.editor


import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.audioClips
import com.projectmediapro.core.model.videoClips
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.LyricsPacingEngine


/**
 * Piece-wise remaps [document] word timestamps when video clip boundaries, trims, order,
 * or speed ramps change between [previousProject] and [targetProject].
 * Returns null when the video timeline layout is unchanged.
 */
internal fun remapCaptionDocumentForTimelineChange(
    previousProject: Project,
    targetProject: Project,
    document: CaptionDocument,
): CaptionDocument? {
    if (document.rawWords.isEmpty()) return null
    // Audio-track songs own caption timing independently of video-track copies/edits.
    if (previousProject.audioClips().isNotEmpty() && targetProject.audioClips().isNotEmpty()) return null
    val oldClips = previousProject.videoClips()
    val newClips = targetProject.videoClips()
    val unchanged = oldClips.size == newClips.size && oldClips.indices.all { i ->
        val a = oldClips[i]
        val b = newClips[i]
        a.id == b.id &&
            a.mediaUri == b.mediaUri &&
            a.startTimeMs == b.startTimeMs &&
            TimelineSanitizer.effectiveDurationMs(a) == TimelineSanitizer.effectiveDurationMs(b) &&
            TimelineSanitizer.effectiveTrimStartMs(a) == TimelineSanitizer.effectiveTrimStartMs(b) &&
            TimelineSanitizer.effectiveTrimEndMs(a) == TimelineSanitizer.effectiveTrimEndMs(b) &&
            a.playbackSpeed == b.playbackSpeed &&
            a.speedRamp == b.speedRamp
    }
    if (unchanged) return null
    if (oldClips.isEmpty() || newClips.isEmpty()) {
        return document.copy(
            rawWords = emptyList(),
            lines = LyricsPacingEngine.buildLines(emptyList(), document.style),
        )
    }
    val remappedWords = buildList(document.rawWords.size) {
        for (word in document.rawWords) {
            val midMs = ((word.startUs + word.endUs) / 2L) / 1_000L
            val oldClip = oldClips.firstOrNull { clip ->
                val dur = TimelineSanitizer.effectiveDurationMs(clip)
                midMs >= clip.startTimeMs && midMs < clip.startTimeMs + dur
            } ?: continue
            val oldSourceSpanMs = TimelineSanitizer.effectiveSourceSpanMs(oldClip).coerceAtLeast(1L)
            val oldTrimStartMs = TimelineSanitizer.effectiveTrimStartMs(oldClip)
            val relStartMs = (word.startUs / 1_000L - oldClip.startTimeMs).coerceAtLeast(0L)
            val relEndMs = (word.endUs / 1_000L - oldClip.startTimeMs).coerceAtLeast(relStartMs)
            val srcStartMs = oldTrimStartMs + SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
                timelineOffsetMs = relStartMs,
                sourceSpanMs = oldSourceSpanMs,
                baseSpeed = oldClip.playbackSpeed,
                preset = oldClip.speedRamp,
            )
            val srcEndMs = oldTrimStartMs + SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
                timelineOffsetMs = relEndMs,
                sourceSpanMs = oldSourceSpanMs,
                baseSpeed = oldClip.playbackSpeed,
                preset = oldClip.speedRamp,
            )
            val srcMidMs = (srcStartMs + srcEndMs) / 2L
            val targetClip = newClips.firstOrNull { candidate ->
                candidate.mediaUri == oldClip.mediaUri &&
                    srcMidMs >= TimelineSanitizer.effectiveTrimStartMs(candidate) &&
                    srcMidMs <= TimelineSanitizer.effectiveTrimEndMs(candidate)
            } ?: continue
            val newTrimStartMs = TimelineSanitizer.effectiveTrimStartMs(targetClip)
            val newTrimEndMs = TimelineSanitizer.effectiveTrimEndMs(targetClip)
            val newSourceSpanMs = (newTrimEndMs - newTrimStartMs).coerceAtLeast(1L)
            val clampedSrcStart = (srcStartMs - newTrimStartMs).coerceIn(0L, newSourceSpanMs)
            val clampedSrcEnd = (srcEndMs - newTrimStartMs).coerceIn(clampedSrcStart, newSourceSpanMs)
            val newRelStartMs = SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(
                sourceOffsetMs = clampedSrcStart,
                sourceSpanMs = newSourceSpanMs,
                baseSpeed = targetClip.playbackSpeed,
                preset = targetClip.speedRamp,
            )
            val newRelEndMs = SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(
                sourceOffsetMs = clampedSrcEnd,
                sourceSpanMs = newSourceSpanMs,
                baseSpeed = targetClip.playbackSpeed,
                preset = targetClip.speedRamp,
            )
            val newStartUs = (targetClip.startTimeMs + newRelStartMs) * 1_000L
            val newEndUs = ((targetClip.startTimeMs + newRelEndMs) * 1_000L).coerceAtLeast(newStartUs + 40_000L)
            add(word.copy(startUs = newStartUs, endUs = newEndUs))
        }
    }.sortedBy { it.startUs }
    return document.copy(
        rawWords = remappedWords,
        lines = LyricsPacingEngine.buildLines(remappedWords, document.style),
    )
}
