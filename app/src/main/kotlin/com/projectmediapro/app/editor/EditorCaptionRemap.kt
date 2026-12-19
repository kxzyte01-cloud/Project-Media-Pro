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
 * Resolves the instantaneous playback speed (including speed ramps) driving captions at [positionMs].
 * Prefers the active audio-track song clip when present; falls back to the active video clip.
 */
internal fun resolveActivePlaybackSpeed(project: Project, positionMs: Long): Float {
    val audio = project.audioClips()
    val candidates = if (audio.isNotEmpty()) audio else project.videoClips()
    if (candidates.isEmpty()) return 1f
    val activeClip = candidates.firstOrNull { clip ->
        val start = clip.startTimeMs.coerceAtLeast(0L)
        val dur = TimelineSanitizer.effectiveDurationMs(clip)
        positionMs >= start && positionMs < start + dur
    } ?: candidates.lastOrNull()?.takeIf { last ->
        val end = last.startTimeMs.coerceAtLeast(0L) + TimelineSanitizer.effectiveDurationMs(last)
        positionMs == end
    } ?: return 1f
    return instantaneousClipSpeed(activeClip, positionMs)
}

private fun instantaneousClipSpeed(clip: Clip, positionMs: Long): Float {
    val base = TimelineSanitizer.effectiveSpeed(clip).coerceIn(Clip.MIN_PLAYBACK_SPEED, Clip.MAX_PLAYBACK_SPEED)
    if (clip.speedRamp == SpeedRampPreset.NONE) return base
    val start = clip.startTimeMs.coerceAtLeast(0L)
    val relMs = (positionMs - start).coerceAtLeast(0L)
    val sourceSpanMs = TimelineSanitizer.effectiveSourceSpanMs(clip).coerceAtLeast(1L)
    val srcMs = SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
        timelineOffsetMs = relMs,
        sourceSpanMs = sourceSpanMs,
        baseSpeed = base,
        preset = clip.speedRamp,
    )
    return SpeedRampEvaluator.speedAt(
        preset = clip.speedRamp,
        sourceTimeUs = srcMs * 1_000L,
        sourceDurationUs = sourceSpanMs * 1_000L,
    ).coerceIn(Clip.MIN_PLAYBACK_SPEED, Clip.MAX_PLAYBACK_SPEED)
}

/**
 * Piece-wise remaps [document] word timestamps when clip boundaries, trims, order,
 * or speed ramps change between [previousProject] and [targetProject].
 * Supports both audio-track song clips and video-track clips.
 * Returns null when the driving timeline layout is unchanged.
 */
internal fun remapCaptionDocumentForTimelineChange(
    previousProject: Project,
    targetProject: Project,
    document: CaptionDocument,
): CaptionDocument? {
    if (document.rawWords.isEmpty()) return null
    val prevAudio = previousProject.audioClips()
    val nextAudio = targetProject.audioClips()
    if (prevAudio.isEmpty() != nextAudio.isEmpty()) return null
    val oldClips = if (prevAudio.isNotEmpty()) prevAudio else previousProject.videoClips()
    val newClips = if (nextAudio.isNotEmpty()) nextAudio else targetProject.videoClips()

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
    val oldClipsById = oldClips.associateBy { it.id }
    val newClipIds = newClips.mapTo(HashSet(newClips.size)) { it.id }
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
                baseSpeed = TimelineSanitizer.effectiveSpeed(oldClip),
                preset = oldClip.speedRamp,
            )
            val srcEndMs = oldTrimStartMs + SpeedRampEvaluator.timelineOffsetToSourceOffsetMs(
                timelineOffsetMs = relEndMs,
                sourceSpanMs = oldSourceSpanMs,
                baseSpeed = TimelineSanitizer.effectiveSpeed(oldClip),
                preset = oldClip.speedRamp,
            )
            val srcMidMs = (srcStartMs + srcEndMs) / 2L
            val targetClip = newClips.firstOrNull { candidate ->
                candidate.id == oldClip.id &&
                    srcMidMs >= TimelineSanitizer.effectiveTrimStartMs(candidate) &&
                    srcMidMs <= TimelineSanitizer.effectiveTrimEndMs(candidate)
            } ?: newClips.firstOrNull { candidate ->
                candidate.id !in oldClipsById &&
                    candidate.mediaUri == oldClip.mediaUri &&
                    srcMidMs >= TimelineSanitizer.effectiveTrimStartMs(candidate) &&
                    srcMidMs <= TimelineSanitizer.effectiveTrimEndMs(candidate)
            } ?: if (oldClip.id !in newClipIds) {
                newClips.firstOrNull { candidate ->
                    val prior = oldClipsById[candidate.id]
                    val alreadyCovered = prior != null &&
                        srcMidMs >= TimelineSanitizer.effectiveTrimStartMs(prior) &&
                        srcMidMs <= TimelineSanitizer.effectiveTrimEndMs(prior)
                    !alreadyCovered &&
                        candidate.mediaUri == oldClip.mediaUri &&
                        srcMidMs >= TimelineSanitizer.effectiveTrimStartMs(candidate) &&
                        srcMidMs <= TimelineSanitizer.effectiveTrimEndMs(candidate)
                }
            } else {
                null
            } ?: continue
            val newTrimStartMs = TimelineSanitizer.effectiveTrimStartMs(targetClip)
            val newTrimEndMs = TimelineSanitizer.effectiveTrimEndMs(targetClip)
            val newSourceSpanMs = (newTrimEndMs - newTrimStartMs).coerceAtLeast(1L)
            val clampedSrcStart = (srcStartMs - newTrimStartMs).coerceIn(0L, newSourceSpanMs)
            val clampedSrcEnd = (srcEndMs - newTrimStartMs).coerceIn(clampedSrcStart, newSourceSpanMs)
            val newRelStartMs = SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(
                sourceOffsetMs = clampedSrcStart,
                sourceSpanMs = newSourceSpanMs,
                baseSpeed = TimelineSanitizer.effectiveSpeed(targetClip),
                preset = targetClip.speedRamp,
            )
            val newRelEndMs = SpeedRampEvaluator.sourceOffsetToTimelineOffsetMs(
                sourceOffsetMs = clampedSrcEnd,
                sourceSpanMs = newSourceSpanMs,
                baseSpeed = TimelineSanitizer.effectiveSpeed(targetClip),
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
