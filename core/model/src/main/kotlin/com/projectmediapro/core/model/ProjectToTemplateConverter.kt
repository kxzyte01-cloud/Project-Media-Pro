package com.projectmediapro.core.model

object ProjectToTemplateConverter {
    fun fromProject(baseTemplate: Template, project: Project, description: String, replaceableClipIds: Set<String>, lockedMediaPathsByClipId: Map<String, String>, captionStyleJson: String? = null, idProvider: () -> String): Template {
        val slots = mutableListOf<Slot>()
        project.videoClips().forEachIndexed { index, clip ->
            val isReplaceable = clip.id in replaceableClipIds
            val lockedPath = if (isReplaceable) null else lockedMediaPathsByClipId[clip.id]
            slots.add(Slot(id = idProvider(), label = "Clip ${index + 1}", requiredType = TrackType.VIDEO, filledMediaUri = lockedPath, role = SlotRole.MAIN_VIDEO, isReplaceable = isReplaceable || lockedPath == null, durationMs = clip.durationMs.coerceAtLeast(0L), visualEffects = clip.visualEffects, playbackSpeed = clip.playbackSpeed, speedRamp = clip.speedRamp, preservePitch = clip.preservePitch, volume = clip.volume, muted = clip.muted, audioBoost = clip.audioBoost, audioFadeInMs = clip.audioFadeInMs, audioFadeOutMs = clip.audioFadeOutMs, audioEnhance = clip.audioEnhance, rotationDegrees = clip.rotationDegrees, flipHorizontal = clip.flipHorizontal, flipVertical = clip.flipVertical, crop = clip.crop, animation = clip.animation?.takeUnless { it.isIdentity }, mask = clip.mask?.sanitized()?.takeUnless { it.isIdentity }, keyframes = clip.keyframes))
        }
        var audioIndex = 0
        project.tracksOf(TrackType.AUDIO).forEach { track ->
            track.clips.forEach { clip ->
                audioIndex += 1
                val isReplaceable = clip.id in replaceableClipIds
                val lockedPath = if (isReplaceable) null else lockedMediaPathsByClipId[clip.id]
                slots.add(Slot(id = idProvider(), label = "Audio $audioIndex", requiredType = TrackType.AUDIO, filledMediaUri = lockedPath, role = SlotRole.AUDIO, isReplaceable = isReplaceable || lockedPath == null, durationMs = clip.durationMs.coerceAtLeast(0L), startTimeMs = clip.startTimeMs.coerceAtLeast(0L), audioLane = track.audioLane, playbackSpeed = clip.playbackSpeed, speedRamp = clip.speedRamp, preservePitch = clip.preservePitch, volume = clip.volume, muted = clip.muted, audioBoost = clip.audioBoost, audioFadeInMs = clip.audioFadeInMs, audioFadeOutMs = clip.audioFadeOutMs, audioEnhance = clip.audioEnhance))
            }
        }
        project.overlayClips().forEachIndexed { index, clip ->
            val isProcedural = clip.isMorphShape || clip.isBrushStroke
            val isReplaceable = if (isProcedural) false else (clip.id in replaceableClipIds)
            val lockedPath = if (isProcedural || isReplaceable) null else lockedMediaPathsByClipId[clip.id]
            val slotLabel = when {
                clip.isMorphShape -> clip.displayName.ifBlank { "Shape ${index + 1}" }
                clip.isBrushStroke -> clip.displayName.ifBlank { "Brush ${index + 1}" }
                else -> "Overlay ${index + 1}"
            }
            slots.add(Slot(id = idProvider(), label = slotLabel, requiredType = TrackType.OVERLAY, filledMediaUri = lockedPath, role = SlotRole.OVERLAY, isReplaceable = if (isProcedural) false else (isReplaceable || lockedPath == null), durationMs = clip.durationMs.coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS), startTimeMs = clip.startTimeMs.coerceAtLeast(0L), overlayCenterX = clip.overlayCenterX, overlayCenterY = clip.overlayCenterY, overlayWidthFraction = clip.overlayWidthFraction, playbackSpeed = clip.playbackSpeed, speedRamp = clip.speedRamp, preservePitch = clip.preservePitch, volume = clip.volume, audioBoost = clip.audioBoost, audioFadeInMs = clip.audioFadeInMs, audioFadeOutMs = clip.audioFadeOutMs, audioEnhance = clip.audioEnhance, overlayStyle = clip.overlayStyle, rotationDegrees = clip.rotationDegrees, flipHorizontal = clip.flipHorizontal, flipVertical = clip.flipVertical, isVideo = clip.isVideo, muted = clip.muted, chromaKey = clip.chromaKey, animation = clip.animation?.takeUnless { it.isIdentity }, mask = clip.mask?.sanitized()?.takeUnless { it.isIdentity }, morphShape = clip.morphShape?.sanitized(), brushStroke = clip.brushStroke?.sanitized(), keyframes = clip.keyframes))
        }
        val textClips = project.textClips().filter { it.textContent.isNotBlank() }.map { clip ->
            TemplateTextClip(id = idProvider(), textContent = clip.textContent, startTimeMs = clip.startTimeMs.coerceAtLeast(0L), durationMs = clip.durationMs.coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS), centerX = clip.overlayCenterX, centerY = clip.overlayCenterY, widthFraction = clip.overlayWidthFraction, textStyle = clip.textStyle, animation = clip.animation?.takeUnless { it.isIdentity }, rotationDegrees = clip.rotationDegrees, keyframes = clip.keyframes)
        }
        val newsOverlays = project.newsOverlays.map { item ->
            item.copy(id = idProvider())
        }
        val detectedVarKeys = LinkedHashSet<String>()
        for (textClip in textClips) {
            detectedVarKeys.addAll(TemplateVariableResolver.extractKeys(textClip.textContent))
        }
        for (news in newsOverlays) {
            detectedVarKeys.addAll(TemplateVariableResolver.extractKeys(news.headline))
            detectedVarKeys.addAll(TemplateVariableResolver.extractKeys(news.subline))
            detectedVarKeys.addAll(TemplateVariableResolver.extractKeys(news.badgeLabel))
            detectedVarKeys.addAll(TemplateVariableResolver.extractKeys(news.tickerText))
            detectedVarKeys.addAll(TemplateVariableResolver.extractKeys(news.content.tab1Label))
            detectedVarKeys.addAll(TemplateVariableResolver.extractKeys(news.content.tab2Label))
            detectedVarKeys.addAll(TemplateVariableResolver.extractKeys(news.content.locationLabel))
            detectedVarKeys.addAll(TemplateVariableResolver.extractKeys(news.content.yearTag))
            detectedVarKeys.addAll(TemplateVariableResolver.extractKeys(news.content.dualBoxLeftLabel))
            detectedVarKeys.addAll(TemplateVariableResolver.extractKeys(news.content.dualBoxRightLabel))
            detectedVarKeys.addAll(TemplateVariableResolver.extractKeys(news.content.sidebarHeadline))
            for (item in news.content.tickerItems) {
                detectedVarKeys.addAll(TemplateVariableResolver.extractKeys(item.text))
                detectedVarKeys.addAll(TemplateVariableResolver.extractKeys(item.delta))
            }
        }
        val mergedVariables = TemplateVariable.sanitizeAll(
            baseTemplate.variables + detectedVarKeys.map { key ->
                TemplateVariable(
                    key = key,
                    label = key.replace('_', ' ').replaceFirstChar { ch -> ch.uppercaseChar() },
                    defaultValue = "",
                )
            },
        )
        return baseTemplate.copy(
            description = description.trim(),
            slots = slots,
            canvasAspect = project.canvasAspect,
            canvasBackground = project.canvasBackground,
            canvasBackgroundColorArgb = project.canvasBackgroundColorArgb,
            textClips = textClips,
            soundReactiveEnabled = project.soundReactiveEnabled,
            captionStyleJson = captionStyleJson,
            variables = mergedVariables,
            newsOverlays = newsOverlays,
            beatMarkers = project.beatMarkers,
        )
    }
}
