package com.projectmediapro.core.model

data class ResolvedTemplateMedia(val relativePath: String, val durationMs: Long, val isVideo: Boolean = false, val isStillImage: Boolean = false)

object TemplateApplier {
    fun buildProjectFromTemplate(baseProject: Project, template: Template, resolvedMediaBySlotId: Map<String, ResolvedTemplateMedia>, idProvider: () -> String, variableValues: Map<String, String> = emptyMap()): Project {
        var project = baseProject.copy(canvasAspect = template.canvasAspect, canvasBackground = template.canvasBackground, canvasBackgroundColorArgb = template.canvasBackgroundColorArgb, soundReactiveEnabled = template.soundReactiveEnabled, beatMarkers = template.beatMarkers)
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
                    keyframes = slot.keyframes,
                )
                project = TrackMutations.appendClip(project, shapeClip, idProvider(), TrackType.OVERLAY)
                continue
            }
            val slotBrush = slot.brushStroke?.sanitized()
            if (slotBrush != null && !slotBrush.isEmpty) {
                val desiredBrushDurationMs = if (slot.durationMs >= TimelineSanitizer.MIN_CLIP_DURATION_MS) {
                    slot.durationMs
                } else if (totalVideoMs > 0L) {
                    (totalVideoMs - slot.startTimeMs.coerceAtLeast(0L)).coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS)
                } else {
                    TemplateBuilder.DEFAULT_OVERLAY_DURATION_MS
                }
                val placement = clampTimedPlacement(slot.startTimeMs, desiredBrushDurationMs, totalVideoMs) ?: continue
                val brushClip = Clip(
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
                    displayName = slot.label.ifBlank { slotBrush.defaultDisplayName() },
                    brushStroke = slotBrush,
                    keyframes = slot.keyframes,
                )
                project = TrackMutations.appendClip(project, brushClip, idProvider(), TrackType.OVERLAY)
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
            val safePipSpeed = if (isPipVideo) TimelineSanitizer.sanitizeSpeed(slot.playbackSpeed) else Clip.DEFAULT_PLAYBACK_SPEED
            val pipSpeedRamp = if (isPipVideo) slot.speedRamp else SpeedRampPreset.NONE
            val desiredPipSourceMs = (placement.second * safePipSpeed).toLong().coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS)
            val pipTrimEnd = if (isPipVideo) minOf(media.durationMs, desiredPipSourceMs).coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS) else 0L
            val overlayDurationMs = if (isPipVideo) SpeedRampEvaluator.scaledDurationMs(pipTrimEnd, safePipSpeed, pipSpeedRamp).coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS) else placement.second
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
                rotationDegrees = slot.rotationDegrees,
                flipHorizontal = slot.flipHorizontal,
                flipVertical = slot.flipVertical,
                playbackSpeed = safePipSpeed,
                speedRamp = pipSpeedRamp,
                preservePitch = slot.preservePitch,
                volume = TimelineSanitizer.sanitizeVolume(slot.volume),
                audioBoost = TimelineSanitizer.sanitizeAudioBoost(slot.audioBoost),
                audioFadeInMs = TimelineSanitizer.sanitizeAudioFadeMs(slot.audioFadeInMs, overlayDurationMs),
                audioFadeOutMs = TimelineSanitizer.sanitizeAudioFadeMs(slot.audioFadeOutMs, overlayDurationMs),
                audioEnhance = slot.audioEnhance,
                isVideo = isPipVideo,
                muted = slot.muted,
                chromaKey = slot.chromaKey,
                animation = slot.animation?.sanitized(overlayDurationMs)?.takeUnless { it.isIdentity },
                mask = slot.mask?.sanitized()?.takeUnless { it.isIdentity },
                keyframes = slot.keyframes,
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
                rotationDegrees = textTemplate.rotationDegrees,
                animation = textTemplate.animation?.sanitized(placement.second)?.takeUnless { it.isIdentity },
                keyframes = textTemplate.keyframes,
            )
            project = TrackMutations.appendClip(project, textClip, idProvider(), TrackType.TEXT)
        }
        if (template.newsOverlays.isNotEmpty()) {
            val appliedNews = mutableListOf<NewsOverlayItem>()
            for (news in template.newsOverlays) {
                val placement = clampTimedPlacement(news.startTimeMs, news.durationMs, totalVideoMs) ?: continue
                val resolvedContent = news.content.copy(
                    tab1Label = TemplateVariableResolver.resolveText(news.content.tab1Label, template.variables, variableValues),
                    tab2Label = TemplateVariableResolver.resolveText(news.content.tab2Label, template.variables, variableValues),
                    locationLabel = TemplateVariableResolver.resolveText(news.content.locationLabel, template.variables, variableValues),
                    yearTag = TemplateVariableResolver.resolveText(news.content.yearTag, template.variables, variableValues),
                    dualBoxLeftLabel = TemplateVariableResolver.resolveText(news.content.dualBoxLeftLabel, template.variables, variableValues),
                    dualBoxRightLabel = TemplateVariableResolver.resolveText(news.content.dualBoxRightLabel, template.variables, variableValues),
                    sidebarHeadline = TemplateVariableResolver.resolveText(news.content.sidebarHeadline, template.variables, variableValues),
                    tickerItems = news.content.tickerItems.map { item ->
                        item.copy(
                            text = TemplateVariableResolver.resolveText(item.text, template.variables, variableValues),
                            delta = TemplateVariableResolver.resolveText(item.delta, template.variables, variableValues),
                        )
                    },
                )
                val resolvedNews = news.copy(
                    id = idProvider(),
                    headline = TemplateVariableResolver.resolveText(news.headline, template.variables, variableValues),
                    subline = TemplateVariableResolver.resolveText(news.subline, template.variables, variableValues),
                    badgeLabel = TemplateVariableResolver.resolveText(news.badgeLabel, template.variables, variableValues),
                    tickerText = TemplateVariableResolver.resolveText(news.tickerText, template.variables, variableValues),
                    content = resolvedContent,
                    startTimeMs = placement.first,
                    durationMs = placement.second,
                )
                appliedNews.add(resolvedNews)
            }
            if (appliedNews.isNotEmpty()) {
                project = NewsOverlayEngine.addAll(project, appliedNews)
            }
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
                    keyframes = slot.keyframes,
                )
            } else {
                val safeSpeed = TimelineSanitizer.sanitizeSpeed(slot.playbackSpeed)
                val desiredSourceMs = if (slot.durationMs >= TimelineSanitizer.MIN_CLIP_DURATION_MS) (slot.durationMs * safeSpeed).toLong().coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS) else sourceMs
                val targetTrimEndMs = minOf(sourceMs, desiredSourceMs)
                val effectiveDurationMs = SpeedRampEvaluator.scaledDurationMs(targetTrimEndMs, safeSpeed, slot.speedRamp).coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS)
                Clip(id = idProvider(), mediaUri = media.relativePath, startTimeMs = 0L, durationMs = effectiveDurationMs, trimStartMs = 0L, trimEndMs = targetTrimEndMs, sourceDurationMs = sourceMs, playbackSpeed = safeSpeed, speedRamp = slot.speedRamp, preservePitch = slot.preservePitch, volume = TimelineSanitizer.sanitizeVolume(slot.volume), muted = slot.muted, audioBoost = TimelineSanitizer.sanitizeAudioBoost(slot.audioBoost), audioFadeInMs = TimelineSanitizer.sanitizeAudioFadeMs(slot.audioFadeInMs, effectiveDurationMs), audioFadeOutMs = TimelineSanitizer.sanitizeAudioFadeMs(slot.audioFadeOutMs, effectiveDurationMs), audioEnhance = slot.audioEnhance, visualEffects = slot.visualEffects?.sanitized(effectiveDurationMs)?.takeUnless { it.isIdentity }, rotationDegrees = slot.rotationDegrees, flipHorizontal = slot.flipHorizontal, flipVertical = slot.flipVertical, crop = slot.crop, animation = slot.animation?.sanitized(effectiveDurationMs)?.takeUnless { it.isIdentity }, mask = slot.mask?.sanitized()?.takeUnless { it.isIdentity }, keyframes = slot.keyframes)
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
            val clip = Clip(id = idProvider(), mediaUri = media.relativePath, startTimeMs = slot.startTimeMs.coerceAtLeast(0L), durationMs = effectiveDurationMs, trimStartMs = 0L, trimEndMs = targetTrimEndMs, sourceDurationMs = sourceMs, playbackSpeed = safeSpeed, speedRamp = slot.speedRamp, preservePitch = slot.preservePitch, volume = TimelineSanitizer.sanitizeVolume(slot.volume), muted = slot.muted, audioBoost = TimelineSanitizer.sanitizeAudioBoost(slot.audioBoost), audioFadeInMs = TimelineSanitizer.sanitizeAudioFadeMs(slot.audioFadeInMs, effectiveDurationMs), audioFadeOutMs = TimelineSanitizer.sanitizeAudioFadeMs(slot.audioFadeOutMs, effectiveDurationMs), audioEnhance = slot.audioEnhance)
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
