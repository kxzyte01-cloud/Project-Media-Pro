package com.projectmediapro.app.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.media.VoiceoverRecorder
import com.projectmediapro.core.designsystem.theme.MediaProTimecodeStyle
import com.projectmediapro.core.model.BeatDetectionMode
import com.projectmediapro.core.model.BeatEffectKind
import com.projectmediapro.core.model.BeatSensitivity
import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.feature.captions.LyricTempoResolver
import com.projectmediapro.core.model.ChromaKeyConfig
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipTransition
import androidx.compose.foundation.Canvas
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.TimeFormat
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.videoClips
import com.projectmediapro.feature.news.NewsStudioSheet
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

/**
 * Exhaustive modal sheet router for all [EditorDialog] states.
 * - Resolves clip-scoped targets BEFORE rendering [ModalBottomSheet] so a deleted clip never
 *   leaves an empty ghost sheet on screen.
 * - Passes live [playheadFlow] into sheets that need up-to-date playhead tracking.
 * - Uses a low-alpha scrim on visual tuning sheets (Chroma Key, Effects, Position) so the
 *   preview stays visible while adjusting sliders.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorDialogHost(
    loaded: EditorUiState.Loaded,
    playheadFlow: StateFlow<Long>,
    mediaStorage: ProjectMediaStorage,
    onEvent: (EditorEvent) -> Unit,
    onImportSrt: () -> Unit = {},
    newVoiceoverRecorder: ((String) -> VoiceoverRecorder)? = null,
) {
    val dialog = loaded.activeDialog ?: return
    val dismiss = { onEvent(EditorEvent.DismissDialog) }

    // Resolve required clip before opening ModalBottomSheet to avoid empty ghost sheets.
    val requiredClipId: String? = when (dialog) {
        is EditorDialog.ChromaKey -> dialog.clipId
        is EditorDialog.ClipEffects -> dialog.clipId
        is EditorDialog.Volume -> dialog.clipId
        is EditorDialog.Trim -> dialog.clipId
        is EditorDialog.Speed -> dialog.clipId
        is EditorDialog.Transform -> dialog.clipId
        is EditorDialog.Crop -> dialog.clipId
        is EditorDialog.FreezeFrame -> dialog.clipId
        is EditorDialog.OverlayPosition -> dialog.clipId
        is EditorDialog.OverlayTiming -> dialog.clipId
        is EditorDialog.TextPosition -> dialog.clipId
        is EditorDialog.TextTiming -> dialog.clipId
        is EditorDialog.Keyframes -> dialog.clipId
        is EditorDialog.ClipAnimation -> dialog.clipId
        is EditorDialog.ClipMask -> dialog.clipId
        is EditorDialog.SilenceCut -> dialog.clipId
        is EditorDialog.TextEdit -> dialog.clipId
        is EditorDialog.MorphShapeEdit -> dialog.clipId
        is EditorDialog.BrushStrokeEdit -> dialog.clipId
        EditorDialog.Beats, EditorDialog.Voiceover, EditorDialog.ExportQuality,
        EditorDialog.Canvas, EditorDialog.Captions, EditorDialog.NewsStudio -> null
    }
    val resolvedClip: Clip? = requiredClipId?.let { loaded.clipFor(it) }
    if (requiredClipId != null && resolvedClip == null) {
        LaunchedEffect(requiredClipId) { onEvent(EditorEvent.DismissDialog) }
        return
    }

    if (EditorDialogPresentation.isDocked(dialog, hasCaptions = loaded.captionDocument != null)) {
        return
    }
    val modalHeightFraction = when (dialog) {
        is EditorDialog.Volume, EditorDialog.Voiceover -> 0.78f
        else -> 0.48f
    }
    val maxModalHeightDp = (LocalConfiguration.current.screenHeightDp * modalHeightFraction).dp.coerceAtLeast(280.dp)
    var dismissLocked by remember { mutableStateOf(false) }
    LaunchedEffect(dialog) { dismissLocked = false }
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target -> !(dismissLocked && target == SheetValue.Hidden) },
    )
    ModalBottomSheet(
        onDismissRequest = { if (!dismissLocked) dismiss() },
        sheetState = sheetState,
        scrimColor = Color.Black.copy(alpha = 0.48f),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxModalHeightDp)
                .imePadding(),
        ) {
            EditorDialogContent(
                dialog = dialog,
                loaded = loaded,
                resolvedClip = resolvedClip,
                playheadFlow = playheadFlow,
                mediaStorage = mediaStorage,
                onEvent = onEvent,
                onImportSrt = onImportSrt,
                newVoiceoverRecorder = newVoiceoverRecorder,
                dismiss = dismiss,
                onDismissLockedChange = { dismissLocked = it },
            )
        }
    }
}

@Composable
fun EditorDockedPanelHost(
    loaded: EditorUiState.Loaded,
    playheadFlow: StateFlow<Long>,
    mediaStorage: ProjectMediaStorage,
    onEvent: (EditorEvent) -> Unit,
    onImportSrt: () -> Unit = {},
    newVoiceoverRecorder: ((String) -> VoiceoverRecorder)? = null,
    modifier: Modifier = Modifier,
) {
    val dialog = loaded.activeDialog ?: return
    val dismiss = { onEvent(EditorEvent.DismissDialog) }
    val requiredClipId: String? = when (dialog) {
        is EditorDialog.ChromaKey -> dialog.clipId
        is EditorDialog.ClipEffects -> dialog.clipId
        is EditorDialog.Speed -> dialog.clipId
        is EditorDialog.OverlayPosition -> dialog.clipId
        is EditorDialog.TextPosition -> dialog.clipId
        is EditorDialog.ClipAnimation -> dialog.clipId
        is EditorDialog.ClipMask -> dialog.clipId
        is EditorDialog.MorphShapeEdit -> dialog.clipId
        is EditorDialog.BrushStrokeEdit -> dialog.clipId
        else -> null
    }
    val resolvedClip: Clip? = requiredClipId?.let { loaded.clipFor(it) }
    if (requiredClipId != null && resolvedClip == null) {
        LaunchedEffect(requiredClipId) { onEvent(EditorEvent.DismissDialog) }
        return
    }
    DockedEditorPanel(
        title = EditorDialogPresentation.titleFor(dialog),
        onDismiss = dismiss,
        modifier = modifier,
    ) {
        EditorDialogContent(
            dialog = dialog,
            loaded = loaded,
            resolvedClip = resolvedClip,
            playheadFlow = playheadFlow,
            mediaStorage = mediaStorage,
            onEvent = onEvent,
            onImportSrt = onImportSrt,
            newVoiceoverRecorder = newVoiceoverRecorder,
            dismiss = dismiss,
        )
    }
}

@Composable
private fun EditorDialogContent(
    dialog: EditorDialog,
    loaded: EditorUiState.Loaded,
    resolvedClip: Clip?,
    playheadFlow: StateFlow<Long>,
    mediaStorage: ProjectMediaStorage,
    onEvent: (EditorEvent) -> Unit,
    onImportSrt: () -> Unit,
    newVoiceoverRecorder: ((String) -> VoiceoverRecorder)?,
    dismiss: () -> Unit,
    onDismissLockedChange: (Boolean) -> Unit = {},
) {
    val projectDurationMs = remember(loaded.project) {
        TimelineSanitizer.latestClipEndMs(loaded.project.tracks)
            .coerceAtLeast(loaded.project.durationMs)
            .coerceAtLeast(60_000L)
    }
        when (dialog) {
            EditorDialog.Beats -> BeatsSheet(
                loaded = loaded,
                playheadFlow = playheadFlow,
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.ChromaKey -> ChromaKeySheet(
                clip = requireNotNull(resolvedClip),
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.ClipEffects -> ClipEffectsSheet(
                clip = requireNotNull(resolvedClip),
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.Volume -> VolumeSheet(
                clip = requireNotNull(resolvedClip),
                isAudioTrack = loaded.project.findClipLocation(dialog.clipId)?.trackType == TrackType.AUDIO,
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.SilenceCut -> SilenceCutSheet(
                loaded = loaded,
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            EditorDialog.Voiceover -> VoiceoverSheet(
                projectId = loaded.project.id,
                playheadFlow = playheadFlow,
                mediaStorage = mediaStorage,
                newVoiceoverRecorder = newVoiceoverRecorder,
                captionDocument = loaded.captionDocument,
                onEvent = onEvent,
                onDismiss = dismiss,
                onDismissLockedChange = onDismissLockedChange,
            )
            EditorDialog.ExportQuality -> ExportQualitySheet(
                loaded = loaded,
                playheadFlow = playheadFlow,
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            EditorDialog.Canvas -> CanvasSheet(
                loaded = loaded,
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.Trim -> TrimSheet(
                clip = requireNotNull(resolvedClip),
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.Speed -> SpeedSheet(
                clip = requireNotNull(resolvedClip),
                isOverlay = loaded.project.findClipLocation(dialog.clipId)?.trackType == TrackType.OVERLAY,
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.Transform -> TransformSheet(
                clip = requireNotNull(resolvedClip),
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.Crop -> CropSheet(
                clip = requireNotNull(resolvedClip),
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.FreezeFrame -> FreezeFrameSheet(
                clip = requireNotNull(resolvedClip),
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.OverlayPosition -> OverlayPositionSheet(
                clip = requireNotNull(resolvedClip),
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.OverlayTiming -> OverlayTimingSheet(
                clip = requireNotNull(resolvedClip),
                projectDurationMs = projectDurationMs,
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.TextEdit -> {
                val existing = dialog.clipId?.let { loaded.clipFor(it) }
                TextEditSheet(
                    existing = existing,
                    customFontPaths = loaded.customFontPaths,
                    onEvent = onEvent,
                    onDismiss = dismiss,
                )
            }
            is EditorDialog.MorphShapeEdit -> {
                val existing = dialog.clipId?.let { loaded.clipFor(it) }
                MorphShapeSheet(existing = existing, onEvent = onEvent, onDismiss = dismiss)
            }
            is EditorDialog.BrushStrokeEdit -> {
                val existing = dialog.clipId?.let { loaded.clipFor(it) }
                val aspectRatio = when (loaded.project.canvasAspect) {
                    CanvasAspect.RATIO_9_16 -> 9f / 16f
                    CanvasAspect.RATIO_1_1 -> 1f
                    CanvasAspect.RATIO_4_5 -> 4f / 5f
                    CanvasAspect.RATIO_16_9, CanvasAspect.ORIGINAL -> 16f / 9f
                }
                BrushStrokeSheet(
                    existing = existing,
                    canvasAspectRatio = aspectRatio,
                    onEvent = onEvent,
                    onDismiss = dismiss,
                )
            }
            is EditorDialog.TextPosition -> TextPositionSheet(
                clip = requireNotNull(resolvedClip),
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.TextTiming -> TextTimingSheet(
                clip = requireNotNull(resolvedClip),
                projectDurationMs = projectDurationMs,
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.Keyframes -> KeyframesSheet(
                clip = requireNotNull(resolvedClip),
                playheadFlow = playheadFlow,
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.ClipAnimation -> ClipAnimationSheet(
                clip = requireNotNull(resolvedClip),
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            is EditorDialog.ClipMask -> ClipMaskSheet(
                clip = requireNotNull(resolvedClip),
                showAutoCutout = loaded.selectedLocation()?.trackType == TrackType.VIDEO,
                onEvent = onEvent,
                onDismiss = dismiss,
            )
            EditorDialog.Captions -> CaptionsSheet(
                loaded = loaded,
                onEvent = onEvent,
                onImportSrt = onImportSrt,
                onDismiss = dismiss,
            )
            EditorDialog.NewsStudio -> NewsStudioSheet(
                overlays = loaded.project.newsOverlays,
                playheadFlow = playheadFlow,
                onAddOverlay = { onEvent(EditorEvent.AddNewsOverlay(it)) },
                onAddOverlayBatch = { onEvent(EditorEvent.AddNewsOverlayBatch(it)) },
                onUpdateOverlay = { onEvent(EditorEvent.UpdateNewsOverlay(it)) },
                onRemoveOverlay = { onEvent(EditorEvent.RemoveNewsOverlay(it)) },
                onApplyBrandToAll = { onEvent(EditorEvent.ApplyNewsBrandPresetToAll(it)) },
                onSeekTo = { ms -> onEvent(EditorEvent.SeekTimeline(ms, isScrubbing = false)) },
                onDismiss = dismiss,
            )
        }
    }

/**
 * Redesigned paused-friendly Beat Sync sheet:
 * - Collects live [playheadFlow] so tapping any beat timestamp updates "Add at ..." immediately.
 * - Tap any beat marker while paused to change its effect (`None / Zoom / Flash / Shake / Glitch`),
 *   jump playhead straight to that beat, or delete it.
 * - One-tap "Apply Effect to All Beats" row + Auto-Cut on Beats + Snap Cuts to Beats.
 */
/**
 * Pure, unit-testable guard explaining why Beat Sync cut actions are disabled (P1-E, S09).
 */
object BeatSyncActionGuard {
    fun disabledReason(beatCount: Int, hasVideo: Boolean, isBusy: Boolean): String? = when {
        isBusy -> "Wait for the current operation to finish."
        !hasVideo -> "Add a video clip to the timeline first."
        beatCount <= 0 -> "Run Auto Detect or tap Add at playhead to add at least 1 beat marker first."
        else -> null
    }
}

@Composable
internal fun BeatsSheet(
    loaded: EditorUiState.Loaded,
    playheadFlow: StateFlow<Long>,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val playheadMs by playheadFlow.collectAsStateWithLifecycle()
    val markers = loaded.project.beatMarkers
    val canMutate = !loaded.isDetectingBeats
    val displayBpm = remember(loaded.detectedBeatBpm, markers) {
        if (markers.isEmpty()) {
            null
        } else {
            loaded.detectedBeatBpm?.takeIf { it > 0f }
                ?: LyricTempoResolver.estimateBpmFromBeatTimesMs(
                    LongArray(markers.size) { markers[it].timeMs },
                )
        }
    }
    val sheetTitle = if (displayBpm != null && displayBpm > 0f) {
        "Beat Sync (${markers.size}) • ${displayBpm.roundToInt()} BPM"
    } else {
        "Beat Sync (${markers.size})"
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "beats_header") {
            SheetHeaderRow(title = sheetTitle, onDismiss = onDismiss)
        }

        item(key = "beats_modes") {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                items(items = BeatDetectionMode.entries, key = { "mode_${it.name}" }) { mode ->
                    FilterChip(
                        selected = loaded.beatDetectionMode == mode,
                        enabled = canMutate,
                        onClick = {
                            onEvent(
                                EditorEvent.UpdateBeatDetectionOptions(
                                    mode = mode,
                                    sensitivity = loaded.beatSensitivity,
                                    percussiveFocus = loaded.beatPercussiveFocus,
                                ),
                            )
                        },
                        label = { Text(beatDetectionModeLabel(mode)) },
                    )
                }
            }
        }

        item(key = "beats_sensitivity_and_focus") {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                items(items = BeatSensitivity.entries, key = { "sens_${it.name}" }) { sens ->
                    FilterChip(
                        selected = loaded.beatSensitivity == sens,
                        enabled = canMutate,
                        onClick = {
                            onEvent(
                                EditorEvent.UpdateBeatDetectionOptions(
                                    mode = loaded.beatDetectionMode,
                                    sensitivity = sens,
                                    percussiveFocus = loaded.beatPercussiveFocus,
                                ),
                            )
                        },
                        label = { Text(beatSensitivityLabel(sens), style = MaterialTheme.typography.labelSmall) },
                    )
                }
                item(key = "beat_drum_focus") {
                    FilterChip(
                        selected = loaded.beatPercussiveFocus,
                        enabled = canMutate,
                        onClick = {
                            onEvent(
                                EditorEvent.UpdateBeatDetectionOptions(
                                    mode = loaded.beatDetectionMode,
                                    sensitivity = loaded.beatSensitivity,
                                    percussiveFocus = !loaded.beatPercussiveFocus,
                                ),
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                            )
                        },
                        label = { Text("Drum Focus", style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
        }

        if (loaded.isDetectingBeats) {
            item(key = "beats_detecting_status") {
                Text(
                    text = "Analyzing audio for beats — this may take a few seconds on longer tracks…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        } else if (loaded.error == EditorError.BEATS_DETECT_FAILED) {
            item(key = "beats_detect_error") {
                Text(
                    text = "No clear beats detected in this audio. Try High sensitivity or turn off Drum Focus.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        item(key = "beats_primary_actions") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { onEvent(EditorEvent.AutoDetectBeats) },
                    enabled = canMutate,
                    modifier = Modifier.weight(1f),
                ) {
                    if (loaded.isDetectingBeats) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.GraphicEq, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (loaded.isDetectingBeats) "Detecting…" else "Auto Detect")
                }
                OutlinedButton(
                    onClick = { onEvent(EditorEvent.TapBeatMarker(playheadMs, BeatEffectKind.NONE)) },
                    enabled = canMutate,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.TouchApp, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add at ${TimeFormat.standard(playheadMs)}")
                }
            }
        }

        item(key = "beats_cut_actions") {
            val hasVideo = loaded.project.videoClips().isNotEmpty()
            val cutDisabledReason = BeatSyncActionGuard.disabledReason(
                beatCount = markers.size,
                hasVideo = hasVideo,
                isBusy = !canMutate,
            )
            var shownDisabledReason by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(cutDisabledReason) {
                if (cutDisabledReason == null) shownDisabledReason = null
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val alphaMod = if (cutDisabledReason == null) 1f else 0.48f
                    OutlinedButton(
                        onClick = {
                            if (cutDisabledReason != null) {
                                shownDisabledReason = cutDisabledReason
                            } else {
                                onEvent(EditorEvent.AutoCutOnBeats)
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            Icons.Rounded.ContentCut,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary.copy(alpha = alphaMod),
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Auto-Cut",
                            color = MaterialTheme.colorScheme.primary.copy(alpha = alphaMod),
                            maxLines = 1,
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            if (cutDisabledReason != null) {
                                shownDisabledReason = cutDisabledReason
                            } else {
                                onEvent(EditorEvent.SnapCutsToBeats)
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            Icons.Rounded.AutoFixHigh,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary.copy(alpha = alphaMod),
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Snap Cuts",
                            color = MaterialTheme.colorScheme.primary.copy(alpha = alphaMod),
                            maxLines = 1,
                        )
                    }
                }
                shownDisabledReason?.let { reason ->
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item(key = "beats_sound_reactive") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Sound-Reactive FX", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Triggers each beat's assigned effect during playback & export",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = loaded.project.soundReactiveEnabled,
                    enabled = canMutate,
                    onCheckedChange = { onEvent(EditorEvent.ToggleSoundReactive(it)) },
                )
            }
        }

        if (markers.isNotEmpty()) {
            item(key = "beats_bulk_fx") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Apply Effect to All Beats",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(vertical = 2.dp),
                    ) {
                        items(items = BeatEffectKind.entries, key = { "bulk_${it.name}" }) { kind ->
                            val allMatch = markers.all { it.effect == kind }
                            FilterChip(
                                selected = allMatch,
                                enabled = canMutate,
                                onClick = { onEvent(EditorEvent.ApplyBeatEffectToAll(kind)) },
                                label = { Text(beatEffectLabel(kind)) },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Tap any beat to change its effect (works paused)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { onEvent(EditorEvent.ClearBeatMarkers) },
                            enabled = canMutate,
                        ) {
                            Text("Clear All", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            items(items = markers, key = { it.id }) { marker ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            TextButton(
                                onClick = { onEvent(EditorEvent.SeekTimeline(marker.timeMs, isScrubbing = false)) },
                            ) {
                                Text(
                                    text = TimeFormat.precise(marker.timeMs),
                                    style = MediaProTimecodeStyle,
                                )
                            }
                            IconButton(
                                onClick = { onEvent(EditorEvent.RemoveBeatMarker(marker.id)) },
                                enabled = canMutate,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Delete,
                                    contentDescription = "Delete beat",
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(items = BeatEffectKind.entries, key = { "${marker.id}_${it.name}" }) { kind ->
                                FilterChip(
                                    selected = marker.effect == kind,
                                    enabled = canMutate,
                                    onClick = { onEvent(EditorEvent.UpdateBeatMarkerEffect(marker.id, kind)) },
                                    label = { Text(beatEffectLabel(kind), style = MaterialTheme.typography.labelSmall) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Live GPU Chroma Key sheet (low-alpha scrim keeps preview visible; Reset button included).
 */
@Composable
internal fun ChromaKeySheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val initial = clip.chromaKey.sanitized()
    var enabled by remember(clip.id) { mutableStateOf(initial.enabled) }
    var keyColorHex by remember(clip.id) { mutableStateOf(initial.keyColorHex) }
    var similarity by remember(clip.id) { mutableFloatStateOf(initial.similarity) }
    var smoothness by remember(clip.id) { mutableFloatStateOf(initial.smoothness) }
    var spill by remember(clip.id) { mutableFloatStateOf(initial.spillSuppression) }
    var edgeChoke by remember(clip.id) { mutableFloatStateOf(initial.edgeChoke) }
    var edgeFeather by remember(clip.id) { mutableFloatStateOf(initial.edgeFeather) }

    fun emitLiveChroma() {
        onEvent(
            EditorEvent.ApplyChromaKey(
                ChromaKeyConfig(
                    enabled = enabled,
                    keyColorHex = keyColorHex,
                    similarity = similarity,
                    smoothness = smoothness,
                    spillSuppression = spill,
                    edgeChoke = edgeChoke,
                    edgeFeather = edgeFeather,
                ),
            ),
        )
    }

    val colorPresets = remember {
        listOf(
            Triple("Green", "#00FF00", 0xFF00FF00L),
            Triple("Studio Green", "#00B140", 0xFF00B140L),
            Triple("Blue", "#0047BB", 0xFF0047BBL),
            Triple("Cyan", "#00D4FF", 0xFF00D4FFL),
            Triple("Red", "#E11D48", 0xFFE11D48L),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(title = "Chroma Key (Green Screen)", onDismiss = onDismiss)

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Enable Chroma Key", style = MaterialTheme.typography.bodyLarge)
            Switch(checked = enabled, onCheckedChange = { enabled = it; emitLiveChroma() })
        }

        Text("Key Color", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items = colorPresets, key = { it.first }) { (label, hexStr, argb) ->
                val selected = keyColorHex.equals(hexStr, ignoreCase = true)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .widthIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { keyColorHex = hexStr; emitLiveChroma() }
                        .padding(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(argb.toInt()))
                            .border(
                                width = if (selected) 3.dp else 1.dp,
                                color = if (selected) Color.White else Color.Gray,
                                shape = CircleShape,
                            ),
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(label, style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        LabeledSlider(
            label = "Similarity",
            valueText = "${(similarity * 100f).roundToInt()}%",
            value = similarity,
            range = 0.02f..0.75f,
            onValueChangeFinished = { emitLiveChroma() },
            onValueChange = { similarity = it },
        )
        LabeledSlider(
            label = "Edge Smoothness",
            valueText = "${(smoothness * 100f).roundToInt()}%",
            value = smoothness,
            range = 0.01f..0.40f,
            onValueChangeFinished = { emitLiveChroma() },
            onValueChange = { smoothness = it },
        )
        LabeledSlider(
            label = "Spill Suppression",
            valueText = "${(spill * 100f).roundToInt()}%",
            value = spill,
            range = 0f..1f,
            onValueChangeFinished = { emitLiveChroma() },
            onValueChange = { spill = it },
        )
        LabeledSlider(
            label = "Matte Choke",
            valueText = "${(edgeChoke * 100f).roundToInt()}%",
            value = edgeChoke,
            range = -1f..1f,
            onValueChangeFinished = { emitLiveChroma() },
            onValueChange = { edgeChoke = it },
        )
        LabeledSlider(
            label = "Edge Feather",
            valueText = "${(edgeFeather * 100f).roundToInt()}%",
            value = edgeFeather,
            range = 0f..1f,
            onValueChangeFinished = { emitLiveChroma() },
            onValueChange = { edgeFeather = it },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = {
                    val defaults = ChromaKeyConfig(enabled = false)
                    enabled = defaults.enabled
                    keyColorHex = defaults.keyColorHex
                    similarity = defaults.similarity
                    smoothness = defaults.smoothness
                    spill = defaults.spillSuppression
                    edgeChoke = defaults.edgeChoke
                    edgeFeather = defaults.edgeFeather
                    onEvent(EditorEvent.ApplyChromaKey(defaults))
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Reset")
            }
            Button(
                onClick = {
                    onEvent(
                        EditorEvent.ApplyChromaKey(
                            ChromaKeyConfig(
                                enabled = enabled,
                                keyColorHex = keyColorHex,
                                similarity = similarity,
                                smoothness = smoothness,
                                spillSuppression = spill,
                                edgeChoke = edgeChoke,
                                edgeFeather = edgeFeather,
                            ),
                        ),
                    )
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Apply Chroma Key")
            }
        }
    }
}

@Composable
internal fun SheetHeaderRow(
    title: String,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onDismiss) {
            Text("Close")
        }
    }
}

@Composable
internal fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChangeFinished: (() -> Unit)? = null,
    onValueChange: (Float) -> Unit,
) {
    val safeRange = if (range.endInclusive > range.start) range else range.start..(range.start + 1f)
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = label, style = MaterialTheme.typography.bodySmall)
            Text(
                text = valueText,
                style = MediaProTimecodeStyle,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Slider(
            value = value.coerceIn(safeRange.start, safeRange.endInclusive),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = safeRange,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun beatDetectionModeLabel(mode: BeatDetectionMode): String = when (mode) {
    BeatDetectionMode.ALL_BEATS -> "All Beats"
    BeatDetectionMode.STRONG_DOWNBEATS -> "Downbeats"
    BeatDetectionMode.HALF_TIME -> "Half-Time"
    BeatDetectionMode.BASS_DROPS -> "Bass Drops"
}

private fun beatSensitivityLabel(sensitivity: BeatSensitivity): String = when (sensitivity) {
    BeatSensitivity.LOW -> "Low"
    BeatSensitivity.BALANCED -> "Balanced"
    BeatSensitivity.HIGH -> "High"
}

private fun beatEffectLabel(kind: BeatEffectKind): String = when (kind) {
    BeatEffectKind.NONE -> "None"
    BeatEffectKind.ZOOM_PUNCH -> "Zoom Punch"
    BeatEffectKind.ZOOM_PULSE -> "Zoom"
    BeatEffectKind.FLASH -> "Flash"
    BeatEffectKind.SHAKE -> "Shake"
    BeatEffectKind.GLITCH -> "Glitch"
}

internal fun formatTransitionLabel(transition: ClipTransition): String = when (transition) {
    ClipTransition.NONE -> "None"
    ClipTransition.FADE_BLACK -> "Fade Black"
    ClipTransition.FADE_WHITE -> "Fade White"
    ClipTransition.ZOOM_IN -> "Zoom In"
    ClipTransition.ZOOM_OUT -> "Zoom Out"
    ClipTransition.WHIP_LEFT -> "Whip Left"
    ClipTransition.WHIP_RIGHT -> "Whip Right"
    ClipTransition.SLIDE_UP -> "Slide Up"
    ClipTransition.SLIDE_DOWN -> "Slide Down"
    ClipTransition.SPIN_CW -> "Spin CW"
    ClipTransition.SPIN_CCW -> "Spin CCW"
    ClipTransition.FLASH_ZOOM -> "Flash Zoom"
    ClipTransition.DREAM_BLUR -> "Dream Blur"
    ClipTransition.GLITCH_WHIP -> "Glitch Whip"
    ClipTransition.MORPH_CUT -> "Morph Cut"
    ClipTransition.LUMA_BURN -> "Luma Burn"
    ClipTransition.SWIRL_TWIST -> "Swirl Twist"
    ClipTransition.RIPPLE_WAVE -> "Ripple Wave"
    ClipTransition.PIXEL_MOSAIC -> "Pixel Mosaic"
    ClipTransition.PRISM_SPLIT -> "Prism Split"
    ClipTransition.RADIAL_WIPE -> "Radial Wipe"
    ClipTransition.CIRCLE_IRIS -> "Circle Iris"
    ClipTransition.DIAMOND_GRID -> "Diamond Grid"
    ClipTransition.DOORWAY_SPLIT -> "Doorway Split"
    ClipTransition.BARREL_WARP -> "Barrel Warp"
    ClipTransition.GLITCH_SLICES -> "Glitch Slices"
    ClipTransition.KALEIDO_SPIN -> "Kaleido Spin"
    ClipTransition.HEX_DISSOLVE -> "Hex Dissolve"
}
