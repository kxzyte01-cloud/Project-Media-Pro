package com.projectmediapro.app.editor

import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.SpeedRampPreset
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.audioClips
import com.projectmediapro.core.model.videoClips
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.LyricsPacingEngine

/**
 * Resolves the instantaneous playback speed (including speed-ramp curves) governing caption timing
 * at [positionMs]. When audio clips exist (music/voiceover), the active audio clip drives caption
 * speed; otherwise the active video clip drives it.
 */
internal fun resolveCaptionPlaybackSpeed(project: Project, positionMs: Long): Float {
    val audio = project.audioClips()
    val lane = if (audio.isNotEmpty()) audio else project.videoClips()
    if (lane.isEmpty()) return Clip.DEFAULT_PLAYBACK_SPEED
    val active = lane.firstOrNull { clip ->
        val start = clip.startTimeMs.coerceAtLeast(0L)
        val end = start + TimelineSanitizer.effectiveDurationMs(clip)
        positionMs >= start && positionMs < end
    } ?: lane.lastOrNull()?.takeIf { last ->
        val end = last.startTimeMs.coerceAtLeast(0L) + TimelineSanitizer.effectiveDurationMs(last)
        positionMs == end
    } ?: return Clip.DEFAULT_PLAYBACK_SPEED

    if (active.speedRamp == SpeedRampPreset.NONE) {
        return TimelineSanitizer.effectiveSpeed(active)
    }
    val sourceSpanMs = TimelineSanitizer.effectiveSourceSpanMs(active).coerceAtLeast(1L)
    val relTimelineMs = (positionMs - active.startTimeMs.coerceAtLeast(0L)).coerceAtLeast(0L)
    val relSourceMs = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
        timelineOffsetMs = relTimelineMs,
        sourceSpanMs = sourceSpanMs,
        baseSpeed = active.playbackSpeed,
        preset = active.speedRamp,
    )
    return SpeedRampEvaluator.speedAt(
        preset = active.speedRamp,
        sourceTimeUs = relSourceMs * 1_000L,
        sourceDurationUs = sourceSpanMs * 1_000L,
    )
}

/**
 * Piece-wise remaps [document] word timestamps when the governing timing track (audio track if
 * present, else video track) changes clip boundaries, trims, order, playback speed, or speed ramps
 * between [previousProject] and [targetProject].
 * Returns null when the governing track layout is unchanged.
 */
internal fun remapCaptionDocumentForTimelineChange(
    previousProject: Project,
    targetProject: Project,
    document: CaptionDocument,
): CaptionDocument? {
    if (document.rawWords.isEmpty()) return null
    val hadAudio = previousProject.audioClips().isNotEmpty()
    val hasAudio = targetProject.audioClips().isNotEmpty()
    val (oldClips, newClips) = if (hadAudio && hasAudio) {
        previousProject.audioClips() to targetProject.audioClips()
    } else if (!hadAudio && !hasAudio) {
        previousProject.videoClips() to targetProject.videoClips()
    } else {
        // Audio track was newly added or removed; keep existing caption timings untouched.
        return null
    }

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
