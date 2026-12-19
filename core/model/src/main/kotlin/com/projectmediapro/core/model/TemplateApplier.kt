package com.projectmediapro.core.model

data class ResolvedTemplateMedia(val relativePath: String, val durationMs: Long, val isVideo: Boolean = false, val isStillImage: Boolean = false)

object TemplateApplier {
    fun buildProjectFromTemplate(baseProject: Project, template: Template, resolvedMediaBySlotId: Map<String, ResolvedTemplateMedia>, idProvider: () -> String, variableValues: Map<String, String> = emptyMap()): Project {
        var project = baseProject.copy(canvasAspect = template.canvasAspect, canvasBackground = template.canvasBackground, soundReactiveEnabled = template.soundReactiveEnabled)
        val orderedVideoSlots = buildList { template.introSlot()?.let(::add); addAll(template.mainVideoSlots()); template.outroSlot()?.let(::add) }
        project = appendSequentialSlots(project, orderedVideoSlots, resolvedMediaBySlotId, idProvider)
        project = appendPositionedAudioSlots(project, template.audioSlots(), resolvedMediaBySlotId, idProvider)
        val totalVideoMs = videoDurationMs(project)
        for (slot in template.overlaySlots()) {
            val slotMorph = slot.morphShape?.sanitized()
            if (slotMorph != null) {
                val desiredMorphDurationMs = if (slot.durationMs >= TimelineSanitizer.MIN_CLIP_DURATION_MS) {
                    slot.durationMs
                } else if (totalVideoMs > 0L) {
                    (totalVideoMs - slot.startTimeMs.coerceAtLeast(0L)).coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS)
                } else {
                    TemplateBuilder.DEFAULT_OVERLAY_DURATION_MS
                }
                val placement = clampTimedPlacement(slot.startTimeMs, desiredMorphDurationMs, totalVideoMs) ?: continue
                val shapeClip = Clip(
                    id = idProvider(),
                    mediaUri = "",
                    startTimeMs = placement.first,
                    durationMs = placement.second,
                    overlayCenterX = slot.overlayCenterX,
                    overlayCenterY = slot.overlayCenterY,
                    overlayWidthFraction = slot.overlayWidthFraction,
                    overlayStyle = slot.overlayStyle,
                    rotationDegrees = slot.rotationDegrees,
                    flipHorizontal = slot.flipHorizontal,
                    flipVertical = slot.flipVertical,
                    animation = slot.animation?.sanitized(placement.second)?.takeUnless { it.isIdentity },
                    mask = slot.mask?.sanitized()?.takeUnless { it.isIdentity },
                    displayName = slot.label.ifBlank { slotMorph.defaultDisplayName() },
                    morphShape = slotMorph,
                )
                project = TrackMutations.appendClip(project, shapeClip, idProvider(), TrackType.OVERLAY)
                continue
            }
            val media = resolvedMediaBySlotId[slot.id] ?: continue
            val isPipVideo = media.isVideo
            if (isPipVideo && media.durationMs < TimelineSanitizer.MIN_CLIP_DURATION_MS) continue
            val desiredOverlayDurationMs = if (slot.durationMs >= TimelineSanitizer.MIN_CLIP_DURATION_MS) {
                slot.durationMs
            } else if (totalVideoMs > 0L) {
                (totalVideoMs - slot.startTimeMs.coerceAtLeast(0L)).coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS)
            } else if (isPipVideo && media.durationMs >= TimelineSanitizer.MIN_CLIP_DURATION_MS) {
                media.durationMs
            } else {
                TemplateBuilder.DEFAULT_OVERLAY_DURATION_MS
            }
            val placement = clampTimedPlacement(slot.startTimeMs, desiredOverlayDurationMs, totalVideoMs) ?: continue
            val pipTrimEnd = if (isPipVideo) minOf(media.durationMs, placement.second).coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS) else 0L
            val overlayDurationMs = if (isPipVideo) pipTrimEnd else placement.second
            val clip = Clip(
                id = idProvider(),
                mediaUri = media.relativePath,
                startTimeMs = placement.first,
                durationMs = overlayDurationMs,
                trimStartMs = 0L,
                trimEndMs = pipTrimEnd,
                sourceDurationMs = if (isPipVideo) media.durationMs else 0L,
                overlayCenterX = slot.overlayCenterX,
                overlayCenterY = slot.overlayCenterY,
                overlayWidthFraction = slot.overlayWidthFraction,
                overlayStyle = slot.overlayStyle,
                isVideo = isPipVideo,
                muted = slot.muted,
                chromaKey = slot.chromaKey,
                animation = slot.animation?.sanitized(overlayDurationMs)?.takeUnless { it.isIdentity },
                mask = slot.mask?.sanitized()?.takeUnless { it.isIdentity },
            )
            project = TrackMutations.appendClip(project, clip, idProvider(), TrackType.OVERLAY)
        }
        for (textTemplate in template.textClips) {
            val resolvedText = TemplateVariableResolver.resolveText(
                rawText = textTemplate.textContent,
                variables = template.variables,
                overrides = variableValues,
            )
            if (resolvedText.isBlank()) continue
            val desiredTextDurationMs = if (textTemplate.durationMs >= TimelineSanitizer.MIN_CLIP_DURATION_MS) {
                textTemplate.durationMs
            } else if (totalVideoMs > 0L) {
                (totalVideoMs - textTemplate.startTimeMs.coerceAtLeast(0L)).coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS)
            } else {
                TemplateBuilder.DEFAULT_OVERLAY_DURATION_MS
            }
            val placement = clampTimedPlacement(textTemplate.startTimeMs, desiredTextDurationMs, totalVideoMs) ?: continue
            val textClip = Clip(
                id = idProvider(),
                mediaUri = "",
                startTimeMs = placement.first,
                durationMs = placement.second,
                overlayCenterX = textTemplate.centerX,
                overlayCenterY = textTemplate.centerY,
                overlayWidthFraction = textTemplate.widthFraction,
                textContent = resolvedText,
                textStyle = textTemplate.textStyle,
                animation = textTemplate.animation?.sanitized(placement.second)?.takeUnless { it.isIdentity },
            )
            project = TrackMutations.appendClip(project, textClip, idProvider(), TrackType.TEXT)
        }
        return project
    }

    private fun clampTimedPlacement(rawStartMs: Long, rawDurationMs: Long, totalVideoMs: Long): Pair<Long, Long>? {
        val startMs = rawStartMs.coerceAtLeast(0L)
        val safeDurationMs = rawDurationMs.coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS)
        if (totalVideoMs <= 0L) return startMs to safeDurationMs
        val remainingMs = totalVideoMs - startMs
        if (remainingMs < TimelineSanitizer.MIN_CLIP_DURATION_MS) return null
        return startMs to minOf(safeDurationMs, remainingMs)
    }

    private fun appendSequentialSlots(project: Project, slots: List<Slot>, resolvedMediaBySlotId: Map<String, ResolvedTemplateMedia>, idProvider: () -> String): Project {
        var updated = project
        for (slot in slots) {
            val media = resolvedMediaBySlotId[slot.id] ?: continue
            val sourceMs = media.durationMs.coerceAtLeast(0L)
            if (sourceMs <= 0L) continue
            val clip = if (media.isStillImage) {
                val stillMs = (if (slot.durationMs >= TimelineSanitizer.MIN_CLIP_DURATION_MS) slot.durationMs else sourceMs)
                    .coerceIn(TimelineSanitizer.MIN_CLIP_DURATION_MS, TimelineSanitizer.MAX_STILL_IMAGE_DURATION_MS)
                Clip(
                    id = idProvider(),
                    mediaUri = media.relativePath,
                    startTimeMs = 0L,
                    durationMs = stillMs,
                    trimStartMs = 0L,
                    trimEndMs = stillMs,
                    sourceDurationMs = stillMs,
                    volume = 0f,
                    visualEffects = slot.visualEffects?.sanitized(stillMs)?.takeUnless { it.isIdentity },
                    rotationDegrees = slot.rotationDegrees,
                    flipHorizontal = slot.flipHorizontal,
                    flipVertical = slot.flipVertical,
                    crop = slot.crop,
                    isStillImage = true,
                    isVideo = false,
                    animation = slot.animation?.sanitized(stillMs)?.takeUnless { it.isIdentity },
                    mask = slot.mask?.sanitized()?.takeUnless { it.isIdentity },
                )
            } else {
                val safeSpeed = TimelineSanitizer.sanitizeSpeed(slot.playbackSpeed)
                val desiredSourceMs = if (slot.durationMs >= TimelineSanitizer.MIN_CLIP_DURATION_MS) (slot.durationMs * safeSpeed).toLong().coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS) else sourceMs
                val targetTrimEndMs = minOf(sourceMs, desiredSourceMs)
                val effectiveDurationMs = SpeedRampEvaluator.scaledDurationMs(targetTrimEndMs, safeSpeed, slot.speedRamp).coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS)
                Clip(id = idProvider(), mediaUri = media.relativePath, startTimeMs = 0L, durationMs = effectiveDurationMs, trimStartMs = 0L, trimEndMs = targetTrimEndMs, sourceDurationMs = sourceMs, playbackSpeed = safeSpeed, speedRamp = slot.speedRamp, volume = TimelineSanitizer.sanitizeVolume(slot.volume), muted = slot.muted, audioBoost = TimelineSanitizer.sanitizeAudioBoost(slot.audioBoost), audioFadeInMs = TimelineSanitizer.sanitizeAudioFadeMs(slot.audioFadeInMs, effectiveDurationMs), audioFadeOutMs = TimelineSanitizer.sanitizeAudioFadeMs(slot.audioFadeOutMs, effectiveDurationMs), audioEnhance = slot.audioEnhance, visualEffects = slot.visualEffects?.sanitized(effectiveDurationMs)?.takeUnless { it.isIdentity }, rotationDegrees = slot.rotationDegrees, flipHorizontal = slot.flipHorizontal, flipVertical = slot.flipVertical, crop = slot.crop, animation = slot.animation?.sanitized(effectiveDurationMs)?.takeUnless { it.isIdentity }, mask = slot.mask?.sanitized()?.takeUnless { it.isIdentity })
            }
            updated = VideoTrackEngine.appendClip(updated, clip, idProvider())
        }
        return updated
    }

    private fun appendPositionedAudioSlots(project: Project, slots: List<Slot>, resolvedMediaBySlotId: Map<String, ResolvedTemplateMedia>, idProvider: () -> String): Project {
        var updated = project
        for (slot in slots) {
            val media = resolvedMediaBySlotId[slot.id] ?: continue
            val sourceMs = media.durationMs.coerceAtLeast(0L)
            if (sourceMs <= 0L) continue
            val safeSpeed = TimelineSanitizer.sanitizeSpeed(slot.playbackSpeed)
            val desiredSourceMs = if (slot.durationMs >= TimelineSanitizer.MIN_CLIP_DURATION_MS) (slot.durationMs * safeSpeed).toLong().coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS) else sourceMs
            val targetTrimEndMs = minOf(sourceMs, desiredSourceMs)
            val effectiveDurationMs = SpeedRampEvaluator.scaledDurationMs(targetTrimEndMs, safeSpeed, slot.speedRamp).coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS)
            val clip = Clip(id = idProvider(), mediaUri = media.relativePath, startTimeMs = slot.startTimeMs.coerceAtLeast(0L), durationMs = effectiveDurationMs, trimStartMs = 0L, trimEndMs = targetTrimEndMs, sourceDurationMs = sourceMs, playbackSpeed = safeSpeed, speedRamp = slot.speedRamp, volume = TimelineSanitizer.sanitizeVolume(slot.volume), muted = slot.muted, audioBoost = TimelineSanitizer.sanitizeAudioBoost(slot.audioBoost), audioFadeInMs = TimelineSanitizer.sanitizeAudioFadeMs(slot.audioFadeInMs, effectiveDurationMs), audioFadeOutMs = TimelineSanitizer.sanitizeAudioFadeMs(slot.audioFadeOutMs, effectiveDurationMs), audioEnhance = slot.audioEnhance)
            updated = AudioTrackEngine.addPositionedClip(updated, clip, idProvider(), slot.audioLane)
        }
        return updated
    }

    private fun videoDurationMs(project: Project): Long {
        var total = 0L
        for (clip in project.videoClips()) total = TimelineSanitizer.saturatingAdd(total, TimelineSanitizer.effectiveDurationMs(clip))
        return total
    }
}
