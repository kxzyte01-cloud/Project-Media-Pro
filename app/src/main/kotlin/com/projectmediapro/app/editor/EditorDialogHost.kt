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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectmediapro.app.data.media.CubeLutStorage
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
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.MotionBlurConfig
import com.projectmediapro.core.model.RainGlassConfig
import com.projectmediapro.core.model.CustomLutConfig
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import com.projectmediapro.app.playback.effects.CornerPinMath
import com.projectmediapro.core.model.CornerPinConfig
import com.projectmediapro.core.model.GlowConfig
import com.projectmediapro.core.model.RainBlurType
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.RainGlassPreset
import com.projectmediapro.core.model.TimeFormat
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.feature.news.NewsStudioSheet
import com.projectmediapro.core.model.VideoFilterPreset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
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

    val isVisualTuningSheet = dialog is EditorDialog.ChromaKey ||
        dialog is EditorDialog.ClipEffects ||
        dialog is EditorDialog.ClipMask ||
        dialog is EditorDialog.OverlayPosition ||
        dialog is EditorDialog.TextPosition ||
        dialog is EditorDialog.MorphShapeEdit ||
        dialog is EditorDialog.BrushStrokeEdit
    val projectDurationMs = remember(loaded.project) {
        TimelineSanitizer.latestClipEndMs(loaded.project.tracks)
            .coerceAtLeast(loaded.project.durationMs)
            .coerceAtLeast(60_000L)
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = sheetState,
        scrimColor = if (isVisualTuningSheet) Color.Black.copy(alpha = 0.22f) else Color.Black.copy(alpha = 0.52f),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding(),
        ) {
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
                onEvent = onEvent,
                onDismiss = dismiss,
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
    }
}

/**
 * Redesigned paused-friendly Beat Sync sheet:
 * - Collects live [playheadFlow] so tapping any beat timestamp updates "Add at ..." immediately.
 * - Tap any beat marker while paused to change its effect (`None / Zoom / Flash / Shake / Glitch`),
 *   jump playhead straight to that beat, or delete it.
 * - One-tap "Apply Effect to All Beats" row + Auto-Cut on Beats + Snap Cuts to Beats.
 */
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { onEvent(EditorEvent.AutoCutOnBeats) },
                    enabled = canMutate && markers.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.ContentCut, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Auto-Cut")
                }
                OutlinedButton(
                    onClick = { onEvent(EditorEvent.SnapCutsToBeats) },
                    enabled = canMutate && markers.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Snap Cuts")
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
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
            Switch(checked = enabled, onCheckedChange = { enabled = it })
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
                        .clickable { keyColorHex = hexStr }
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
            onValueChange = { similarity = it },
        )
        LabeledSlider(
            label = "Edge Smoothness",
            valueText = "${(smoothness * 100f).roundToInt()}%",
            value = smoothness,
            range = 0.01f..0.40f,
            onValueChange = { smoothness = it },
        )
        LabeledSlider(
            label = "Spill Suppression",
            valueText = "${(spill * 100f).roundToInt()}%",
            value = spill,
            range = 0f..1f,
            onValueChange = { spill = it },
        )
        LabeledSlider(
            label = "Matte Choke",
            valueText = "${(edgeChoke * 100f).roundToInt()}%",
            value = edgeChoke,
            range = -1f..1f,
            onValueChange = { edgeChoke = it },
        )
        LabeledSlider(
            label = "Edge Feather",
            valueText = "${(edgeFeather * 100f).roundToInt()}%",
            value = edgeFeather,
            range = 0f..1f,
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

/**
 * Visual Effects sheet: Color Grade (ranges aligned 1:1 with EditorPlaybackMapper),
 * Upgraded Raindrop Glass (preset chips auto-fill all 6 numeric sliders), and Motion Blur.
 */
@Composable
internal fun ClipEffectsSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val init = (clip.visualEffects ?: ClipVisualEffects()).sanitized()
    val initRain = init.rainGlass ?: RainGlassConfig()
    val initGlow = init.glow ?: GlowConfig()
    val initCornerPin = (init.cornerPin ?: CornerPinConfig()).sanitized()
    val initBlur = init.motionBlur ?: MotionBlurConfig()
    val initLut = init.customLut ?: CustomLutConfig()

    var filter by remember(clip.id) { mutableStateOf(init.filter) }
    var lookIntensity by remember(clip.id) { mutableFloatStateOf(init.lookIntensity) }
    var customLutId by remember(clip.id) { mutableStateOf(initLut.lutId) }
    var customLutName by remember(clip.id) { mutableStateOf(initLut.displayName) }
    var customLutIntensity by remember(clip.id) { mutableFloatStateOf(initLut.intensity) }
    var availableLuts by remember { mutableStateOf<List<com.projectmediapro.app.data.media.StoredCubeLut>>(emptyList()) }
    LaunchedEffect(Unit) {
        availableLuts = withContext(Dispatchers.IO) { CubeLutStorage.listLuts(context) }
    }
    var lutStatusMessage by remember(clip.id) { mutableStateOf<String?>(null) }
    var importingLut by remember { mutableStateOf(false) }

    val lutPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) {
            importingLut = false
            return@rememberLauncherForActivityResult
        }
        importingLut = true
        lutStatusMessage = null
        scope.launch {
            try {
                val importedList = withContext(Dispatchers.IO) {
                    CubeLutStorage.importAllFromUri(context, uri)
                }
                val firstImported = importedList.first()
                val refreshed = withContext(Dispatchers.IO) {
                    CubeLutStorage.listLuts(context)
                }
                availableLuts = refreshed
                customLutId = firstImported.id
                customLutName = firstImported.title
                if (customLutIntensity <= 0.01f) customLutIntensity = 1f
                lutStatusMessage = if (importedList.size == 1) {
                    "Imported \"${firstImported.title}\" (${firstImported.size}³)"
                } else {
                    "Imported ${importedList.size} LUTs (selected \"${firstImported.title}\")"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lutStatusMessage = e.message ?: "Could not import .cube LUT."
            } finally {
                importingLut = false
            }
        }
    }
    var brightness by remember(clip.id) { mutableFloatStateOf(init.brightness) }
    var contrast by remember(clip.id) { mutableFloatStateOf(init.contrast) }
    var highlights by remember(clip.id) { mutableFloatStateOf(init.highlights) }
    var shadows by remember(clip.id) { mutableFloatStateOf(init.shadows) }
    var saturation by remember(clip.id) { mutableFloatStateOf(init.saturation) }
    var warmth by remember(clip.id) { mutableFloatStateOf(init.warmth) }
    var tint by remember(clip.id) { mutableFloatStateOf(init.tint) }
    var vignette by remember(clip.id) { mutableFloatStateOf(init.vignette) }
    var sharpen by remember(clip.id) { mutableFloatStateOf(init.sharpen) }
    var filmGrain by remember(clip.id) { mutableFloatStateOf(init.filmGrain) }
    var halation by remember(clip.id) { mutableFloatStateOf(init.halation) }
    var halftone by remember(clip.id) { mutableFloatStateOf(init.halftone) }
    var flowWarp by remember(clip.id) { mutableFloatStateOf(init.flowWarp) }
    var flowAura by remember(clip.id) { mutableFloatStateOf(init.flowAura) }
    var selectiveHueStrength by remember(clip.id) { mutableFloatStateOf(init.selectiveHueStrength) }
    var selectiveHueTarget by remember(clip.id) { mutableFloatStateOf(init.selectiveHueTarget) }
    var crtRetro by remember(clip.id) { mutableFloatStateOf(init.crtRetro) }
    var slitScan by remember(clip.id) { mutableFloatStateOf(init.slitScan) }
    var deletingLutId by remember { mutableStateOf<String?>(null) }

    var rainEnabled by remember(clip.id) { mutableStateOf(initRain.enabled) }
    var rainPreset by remember(clip.id) { mutableStateOf(initRain.preset) }
    var rainDensity by remember(clip.id) { mutableFloatStateOf(initRain.density) }
    var rainDropSize by remember(clip.id) { mutableFloatStateOf(initRain.dropSize) }
    var rainFallSpeed by remember(clip.id) { mutableFloatStateOf(initRain.fallSpeed) }
    var rainRefraction by remember(clip.id) { mutableFloatStateOf(initRain.refraction) }
    var rainFogBlur by remember(clip.id) { mutableFloatStateOf(initRain.fogBlur) }
    var rainGloss by remember(clip.id) { mutableFloatStateOf(initRain.gloss) }
    var rainBlurType by remember(clip.id) { mutableStateOf(initRain.blurType) }

    var glowEnabled by remember(clip.id) { mutableStateOf(initGlow.enabled) }
    var glowScattering by remember(clip.id) { mutableFloatStateOf(initGlow.scattering) }
    var glowThreshold by remember(clip.id) { mutableFloatStateOf(initGlow.threshold) }
    var glowIntensity by remember(clip.id) { mutableFloatStateOf(initGlow.intensity) }
    var glowColorArgb by remember(clip.id) { mutableIntStateOf(initGlow.glowColorArgb) }

    var cpEnabled by remember(clip.id) { mutableStateOf(initCornerPin.enabled) }
    var cpTlX by remember(clip.id) { mutableFloatStateOf(initCornerPin.topLeftX) }
    var cpTlY by remember(clip.id) { mutableFloatStateOf(initCornerPin.topLeftY) }
    var cpTrX by remember(clip.id) { mutableFloatStateOf(initCornerPin.topRightX) }
    var cpTrY by remember(clip.id) { mutableFloatStateOf(initCornerPin.topRightY) }
    var cpBlX by remember(clip.id) { mutableFloatStateOf(initCornerPin.bottomLeftX) }
    var cpBlY by remember(clip.id) { mutableFloatStateOf(initCornerPin.bottomLeftY) }
    var cpBrX by remember(clip.id) { mutableFloatStateOf(initCornerPin.bottomRightX) }
    var cpBrY by remember(clip.id) { mutableFloatStateOf(initCornerPin.bottomRightY) }
    var cpFeather by remember(clip.id) { mutableFloatStateOf(initCornerPin.edgeFeather) }
    var activeCornerIdx by remember(clip.id) { mutableIntStateOf(-1) }

    var blurIntensity by remember(clip.id) { mutableFloatStateOf(initBlur.intensity) }
    var transitionIn by remember(clip.id) { mutableStateOf(init.transitionIn) }
    var fadeInMs by remember(clip.id) { mutableFloatStateOf(init.fadeInMs.toFloat()) }
    var transitionOut by remember(clip.id) { mutableStateOf(init.transitionOut) }
    var fadeOutMs by remember(clip.id) { mutableFloatStateOf(init.fadeOutMs.toFloat()) }

    fun applyRainPreset(preset: RainGlassPreset) {
        val cfg = RainGlassConfig.forPreset(preset = preset, enabled = rainEnabled, blurType = rainBlurType)
        rainPreset = cfg.preset
        rainDensity = cfg.density
        rainDropSize = cfg.dropSize
        rainFallSpeed = cfg.fallSpeed
        rainRefraction = cfg.refraction
        rainFogBlur = cfg.fogBlur
        rainGloss = cfg.gloss
    }

    fun buildEffects(): ClipVisualEffects = init.copy(
        filter = filter,
        lookIntensity = lookIntensity,
        brightness = brightness,
        contrast = contrast,
        highlights = highlights,
        shadows = shadows,
        saturation = saturation,
        warmth = warmth,
        tint = tint,
        vignette = vignette,
        sharpen = sharpen,
        filmGrain = filmGrain,
        halation = halation,
        halftone = halftone,
        flowWarp = flowWarp,
        flowAura = flowAura,
        selectiveHueStrength = selectiveHueStrength,
        selectiveHueTarget = selectiveHueTarget,
        crtRetro = crtRetro,
        slitScan = slitScan,
        transitionIn = transitionIn,
        fadeInMs = if (transitionIn == ClipTransition.NONE) 0L else fadeInMs.roundToInt().toLong(),
        transitionOut = transitionOut,
        fadeOutMs = if (transitionOut == ClipTransition.NONE) 0L else fadeOutMs.roundToInt().toLong(),
        rainGlass = RainGlassConfig(
            enabled = rainEnabled,
            preset = rainPreset,
            density = rainDensity,
            dropSize = rainDropSize,
            fallSpeed = rainFallSpeed,
            refraction = rainRefraction,
            fogBlur = rainFogBlur,
            gloss = rainGloss,
            blurType = rainBlurType,
        ),
        glow = GlowConfig(
            enabled = glowEnabled,
            scattering = glowScattering,
            threshold = glowThreshold,
            intensity = glowIntensity,
            glowColorArgb = glowColorArgb,
        ),
        motionBlur = MotionBlurConfig(
            intensity = blurIntensity,
            angleDegrees = initBlur.angleDegrees,
        ),
        customLut = if (customLutId.isNotBlank()) {
            CustomLutConfig(
                lutId = customLutId,
                displayName = customLutName,
                intensity = customLutIntensity,
            )
        } else {
            null
        },
        cornerPin = CornerPinConfig(
            enabled = cpEnabled,
            topLeftX = cpTlX,
            topLeftY = cpTlY,
            topRightX = cpTrX,
            topRightY = cpTrY,
            bottomLeftX = cpBlX,
            bottomLeftY = cpBlY,
            bottomRightX = cpBrX,
            bottomRightY = cpBrY,
            edgeFeather = cpFeather,
        ).sanitized().takeUnless { it.isIdentity },
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(title = "Effects & Color", onDismiss = onDismiss)

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Color Look & Grade", style = MaterialTheme.typography.labelMedium)
            TextButton(
                onClick = {
                    filter = VideoFilterPreset.NONE
                    lookIntensity = 1f
                    customLutId = ""
                    customLutName = ""
                    customLutIntensity = 1f
                    brightness = 0f
                    contrast = 0f
                    highlights = 0f
                    shadows = 0f
                    saturation = 0f
                    warmth = 0f
                    tint = 0f
                    vignette = 0f
                    sharpen = 0f
                    filmGrain = 0f
                    halation = 0f
                    halftone = 0f
                    flowWarp = 0f
                    flowAura = 0f
                    selectiveHueStrength = 0f
                    selectiveHueTarget = 0f
                    crtRetro = 0f
                    slitScan = 0f
                },
            ) {
                Text("Reset Color")
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = VideoFilterPreset.entries, key = { it.name }) { preset ->
                FilterChip(
                    selected = filter == preset,
                    onClick = {
                        filter = preset
                        if (preset != VideoFilterPreset.NONE && lookIntensity <= 0.01f) {
                            lookIntensity = 1f
                        }
                    },
                    label = { Text(preset.name.replace('_', ' ')) },
                )
            }
        }
        if (filter != VideoFilterPreset.NONE) {
            LabeledSlider("Look Strength", "${(lookIntensity * 100).roundToInt()}%", lookIntensity, 0f..1f) { lookIntensity = it }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("3D LUTs (.cube)", style = MaterialTheme.typography.labelMedium)
            TextButton(
                enabled = !importingLut && deletingLutId == null,
                onClick = {
                    importingLut = true
                    try {
                        lutPickerLauncher.launch(arrayOf("*/*"))
                    } catch (_: android.content.ActivityNotFoundException) {
                        importingLut = false
                        lutStatusMessage = "No file picker available on this device."
                    }
                },
            ) {
                Text(if (importingLut) "Importing..." else "Import .cube / .zip")
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item(key = "lut_none") {
                FilterChip(
                    selected = customLutId.isBlank(),
                    enabled = !importingLut && deletingLutId == null,
                    onClick = {
                        customLutId = ""
                        customLutName = ""
                    },
                    label = { Text("None") },
                )
            }
            items(items = availableLuts, key = { "lut_${it.id}" }) { lut ->
                FilterChip(
                    selected = customLutId == lut.id,
                    enabled = deletingLutId != lut.id && !importingLut,
                    onClick = {
                        customLutId = lut.id
                        customLutName = lut.title
                        if (customLutIntensity <= 0.01f) customLutIntensity = 1f
                    },
                    label = { Text(lut.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = if (lut.isBuiltIn) {
                        null
                    } else {
                        {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                .clickable(enabled = deletingLutId == null && !importingLut) {
                                    deletingLutId = lut.id
                                    scope.launch {
                                        try {
                                            val deleted = withContext(Dispatchers.IO) {
                                                CubeLutStorage.deleteLut(context, lut.id)
                                            }
                                            if (deleted) {
                                                if (customLutId == lut.id) {
                                                    customLutId = ""
                                                    customLutName = ""
                                                }
                                                lutStatusMessage = "Deleted LUT: ${lut.title}"
                                            } else {
                                                lutStatusMessage = "Could not delete LUT: ${lut.title}."
                                            }
                                            availableLuts = withContext(Dispatchers.IO) {
                                                CubeLutStorage.listLuts(context)
                                            }
                                        } catch (e: kotlinx.coroutines.CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            lutStatusMessage = e.message ?: "Could not delete LUT."
                                        } finally {
                                            deletingLutId = null
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                                Icon(
                                    imageVector = Icons.Rounded.Delete,
                                    contentDescription = "Delete ${lut.title}",
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    },
                )
            }
        }
        if (customLutId.isNotBlank()) {
            LabeledSlider(
                label = "LUT Strength",
                valueText = "${(customLutIntensity * 100).roundToInt()}%",
                value = customLutIntensity,
                range = 0f..1f,
            ) { customLutIntensity = it }
        }
        lutStatusMessage?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Ranges aligned 1:1 with EditorPlaybackMapper.toColorGradeParams
        LabeledSlider("Brightness", "${(brightness * 200).roundToInt()}%", brightness, -0.5f..0.5f) { brightness = it }
        LabeledSlider("Contrast", "${(contrast * 200).roundToInt()}%", contrast, -0.5f..0.5f) { contrast = it }
        LabeledSlider("Highlights", "${(highlights * 100).roundToInt()}%", highlights, -1f..1f) { highlights = it }
        LabeledSlider("Shadows", "${(shadows * 100).roundToInt()}%", shadows, -1f..1f) { shadows = it }
        LabeledSlider("Saturation", "${saturation.roundToInt()}%", saturation, -100f..100f) { saturation = it }
        LabeledSlider("Warmth", "${(warmth * 200).roundToInt()}%", warmth, -0.5f..0.5f) { warmth = it }
        LabeledSlider("Tint", "${(tint * 200).roundToInt()}%", tint, -0.5f..0.5f) { tint = it }
        LabeledSlider("Vignette", "${(vignette * 100).roundToInt()}%", vignette, 0f..1f) { vignette = it }
        LabeledSlider("Sharpen", "${(sharpen * 100).roundToInt()}%", sharpen, 0f..1f) { sharpen = it }
        LabeledSlider("Film Grain", "${(filmGrain * 100).roundToInt()}%", filmGrain, 0f..1f) { filmGrain = it }
        LabeledSlider("Halation", "${(halation * 100).roundToInt()}%", halation, 0f..1f) { halation = it }
        LabeledSlider("Halftone", "${(halftone * 100).roundToInt()}%", halftone, 0f..1f) { halftone = it }
        LabeledSlider("Flow Warp", "${(flowWarp * 100).roundToInt()}%", flowWarp, 0f..1f) { flowWarp = it }
        LabeledSlider("Flow Aura", "${(flowAura * 100).roundToInt()}%", flowAura, 0f..1f) { flowAura = it }

        Text("Selective Color (HueCorrect)", style = MaterialTheme.typography.labelMedium)
        val huePresets = remember {
            listOf(
                "Red" to 0f,
                "Yellow" to 60f,
                "Green" to 120f,
                "Cyan" to 180f,
                "Blue" to 240f,
                "Magenta" to 300f,
            )
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = huePresets, key = { it.first }) { (label, deg) ->
                val selected = kotlin.math.abs(selectiveHueTarget - deg) < 15f ||
                    (deg == 0f && selectiveHueTarget >= 345f)
                FilterChip(
                    selected = selected,
                    onClick = {
                        selectiveHueTarget = deg
                        if (selectiveHueStrength < 0.05f) {
                            selectiveHueStrength = 0.5f
                        }
                    },
                    label = { Text(label) },
                )
            }
        }
        LabeledSlider(
            label = "Selective Color",
            valueText = "${(selectiveHueStrength * 100).roundToInt()}%",
            value = selectiveHueStrength,
            range = 0f..1f,
        ) { selectiveHueStrength = it }
        if (selectiveHueStrength > 0.01f) {
            LabeledSlider(
                label = "Hue Target",
                valueText = "${selectiveHueTarget.roundToInt()}°",
                value = selectiveHueTarget,
                range = 0f..360f,
            ) { selectiveHueTarget = it }
        }
        LabeledSlider("CRT Retro", "${(crtRetro * 100).roundToInt()}%", crtRetro, 0f..1f) { crtRetro = it }
        LabeledSlider("Slit-Scan", "${(slitScan * 100).roundToInt()}%", slitScan, 0f..1f) { slitScan = it }
        LabeledSlider("Motion Blur", "${(blurIntensity * 100).roundToInt()}%", blurIntensity, 0f..1f) { blurIntensity = it }

        Text("Transition In", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = ClipTransition.entries, key = { "in_${it.name}" }) { trans ->
                FilterChip(
                    selected = transitionIn == trans,
                    onClick = {
                        transitionIn = trans
                        fadeInMs = when (trans) {
                            ClipTransition.NONE -> 0f
                            ClipTransition.MORPH_CUT -> if (fadeInMs > 0f) {
                                fadeInMs.coerceIn(
                                    ClipVisualEffects.MIN_MORPH_CUT_MS.toFloat(),
                                    ClipVisualEffects.MAX_MORPH_CUT_MS.toFloat(),
                                )
                            } else {
                                ClipVisualEffects.DEFAULT_MORPH_CUT_MS.toFloat()
                            }
                            else -> if (fadeInMs <= 0f) {
                                ClipVisualEffects.DEFAULT_FADE_MS.toFloat()
                            } else {
                                fadeInMs.coerceIn(
                                    ClipVisualEffects.MIN_FADE_MS.toFloat(),
                                    ClipVisualEffects.MAX_FADE_MS.toFloat(),
                                )
                            }
                        }
                    },
                    label = { Text(formatTransitionLabel(trans)) },
                )
            }
        }
        if (transitionIn != ClipTransition.NONE) {
            val minMs = if (transitionIn == ClipTransition.MORPH_CUT) ClipVisualEffects.MIN_MORPH_CUT_MS else ClipVisualEffects.MIN_FADE_MS
            val maxMs = if (transitionIn == ClipTransition.MORPH_CUT) ClipVisualEffects.MAX_MORPH_CUT_MS else ClipVisualEffects.MAX_FADE_MS
            val clampedInMs = fadeInMs.coerceIn(minMs.toFloat(), maxMs.toFloat())
            if (transitionIn == ClipTransition.MORPH_CUT) {
                Text(
                    text = "Seamless optical-flow warp + smooth audio seam at the cut.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LabeledSlider(
                label = "In Duration",
                valueText = "${clampedInMs.roundToInt()} ms",
                value = clampedInMs,
                range = minMs.toFloat()..maxMs.toFloat(),
            ) { fadeInMs = it }
        }

        Text("Transition Out", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = ClipTransition.entries, key = { "out_${it.name}" }) { trans ->
                FilterChip(
                    selected = transitionOut == trans,
                    onClick = {
                        transitionOut = trans
                        fadeOutMs = when (trans) {
                            ClipTransition.NONE -> 0f
                            ClipTransition.MORPH_CUT -> if (fadeOutMs > 0f) {
                                fadeOutMs.coerceIn(
                                    ClipVisualEffects.MIN_MORPH_CUT_MS.toFloat(),
                                    ClipVisualEffects.MAX_MORPH_CUT_MS.toFloat(),
                                )
                            } else {
                                ClipVisualEffects.DEFAULT_MORPH_CUT_MS.toFloat()
                            }
                            else -> if (fadeOutMs <= 0f) {
                                ClipVisualEffects.DEFAULT_FADE_MS.toFloat()
                            } else {
                                fadeOutMs.coerceIn(
                                    ClipVisualEffects.MIN_FADE_MS.toFloat(),
                                    ClipVisualEffects.MAX_FADE_MS.toFloat(),
                                )
                            }
                        }
                    },
                    label = { Text(formatTransitionLabel(trans)) },
                )
            }
        }
        if (transitionOut != ClipTransition.NONE) {
            val minMs = if (transitionOut == ClipTransition.MORPH_CUT) ClipVisualEffects.MIN_MORPH_CUT_MS else ClipVisualEffects.MIN_FADE_MS
            val maxMs = if (transitionOut == ClipTransition.MORPH_CUT) ClipVisualEffects.MAX_MORPH_CUT_MS else ClipVisualEffects.MAX_FADE_MS
            val clampedOutMs = fadeOutMs.coerceIn(minMs.toFloat(), maxMs.toFloat())
            if (transitionOut == ClipTransition.MORPH_CUT) {
                Text(
                    text = "Seamless optical-flow warp + smooth audio seam at the cut.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LabeledSlider(
                label = "Out Duration",
                valueText = "${clampedOutMs.roundToInt()} ms",
                value = clampedOutMs,
                range = minMs.toFloat()..maxMs.toFloat(),
            ) { fadeOutMs = it }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Raindrop Glass", style = MaterialTheme.typography.titleSmall)
            Switch(checked = rainEnabled, onCheckedChange = { rainEnabled = it })
        }

        if (rainEnabled) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items = RainGlassPreset.entries, key = { it.name }) { preset ->
                    FilterChip(
                        selected = rainPreset == preset,
                        onClick = { applyRainPreset(preset) },
                        label = { Text(preset.name.replace('_', ' ')) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (blurOption in RainBlurType.entries) {
                    FilterChip(
                        selected = rainBlurType == blurOption,
                        onClick = { rainBlurType = blurOption },
                        label = { Text(if (blurOption == RainBlurType.GLASS) "Glass Blur" else "Gaussian Blur") },
                    )
                }
            }
            LabeledSlider("Density", "${(rainDensity * 100).roundToInt()}%", rainDensity, 0f..1f) { rainDensity = it }
            LabeledSlider("Drop Size", "${(rainDropSize * 100).roundToInt()}%", rainDropSize, 0.5f..2.0f) { rainDropSize = it }
            LabeledSlider("Fall Speed", "${(rainFallSpeed * 100).roundToInt()}%", rainFallSpeed, 0f..2.5f) { rainFallSpeed = it }
            LabeledSlider("Refraction", "${(rainRefraction * 100).roundToInt()}%", rainRefraction, 0f..1.5f) { rainRefraction = it }
            LabeledSlider(
                "Blur",
                String.format(Locale.US, "%.2f", rainFogBlur),
                rainFogBlur,
                0f..2.0f,
            ) { rainFogBlur = it }
            LabeledSlider("Gloss", "${(rainGloss * 100).roundToInt()}%", rainGloss, 0f..1.5f) { rainGloss = it }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Glow (Bloom)", style = MaterialTheme.typography.titleSmall)
            Switch(checked = glowEnabled, onCheckedChange = { glowEnabled = it })
        }

        if (glowEnabled) {
            val glowPresets = remember {
                listOf(
                    "White" to 0xFFFFFFFF.toInt(),
                    "Cyan" to 0xFF38BDF8.toInt(),
                    "Pink" to 0xFFF472B6.toInt(),
                    "Gold" to 0xFFFBBF24.toInt(),
                    "Violet" to 0xFFA78BFA.toInt(),
                    "Red" to 0xFFFB7185.toInt(),
                )
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items = glowPresets, key = { it.first }) { (label, argb) ->
                    FilterChip(
                        selected = glowColorArgb == argb,
                        onClick = { glowColorArgb = argb },
                        label = { Text(label) },
                    )
                }
            }
            LabeledSlider(
                "Threshold",
                String.format(Locale.US, "%.2f", glowThreshold),
                glowThreshold,
                0f..1.0f,
            ) { glowThreshold = it }
            LabeledSlider(
                "Scattering",
                String.format(Locale.US, "%.1f", glowScattering),
                glowScattering,
                0f..15.0f,
            ) { glowScattering = it }
            LabeledSlider(
                "Intensity",
                String.format(Locale.US, "%.1f", glowIntensity),
                glowIntensity,
                0f..100.0f,
            ) { glowIntensity = it }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("4-Point CornerPin (Perspective)", style = MaterialTheme.typography.titleSmall)
            Switch(checked = cpEnabled, onCheckedChange = { cpEnabled = it })
        }

        if (cpEnabled) {
            val cpPresets = remember {
                listOf(
                    "Flat" to CornerPinConfig(enabled = true),
                    "Billboard L" to CornerPinConfig.BILLBOARD_LEFT,
                    "Billboard R" to CornerPinConfig.BILLBOARD_RIGHT,
                    "Tilt Up" to CornerPinConfig.TILT_UP,
                    "Tilt Down" to CornerPinConfig.TILT_DOWN,
                    "Screen" to CornerPinConfig.SCREEN_MOCKUP,
                )
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items = cpPresets, key = { it.first }) { (label, preset) ->
                    val isSelected = kotlin.math.abs(cpTlX - preset.topLeftX) < 0.01f &&
                        kotlin.math.abs(cpTlY - preset.topLeftY) < 0.01f &&
                        kotlin.math.abs(cpTrX - preset.topRightX) < 0.01f &&
                        kotlin.math.abs(cpTrY - preset.topRightY) < 0.01f &&
                        kotlin.math.abs(cpBlX - preset.bottomLeftX) < 0.01f &&
                        kotlin.math.abs(cpBlY - preset.bottomLeftY) < 0.01f &&
                        kotlin.math.abs(cpBrX - preset.bottomRightX) < 0.01f &&
                        kotlin.math.abs(cpBrY - preset.bottomRightY) < 0.01f
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            cpTlX = preset.topLeftX; cpTlY = preset.topLeftY
                            cpTrX = preset.topRightX; cpTrY = preset.topRightY
                            cpBlX = preset.bottomLeftX; cpBlY = preset.bottomLeftY
                            cpBrX = preset.bottomRightX; cpBrY = preset.bottomRightY
                            cpFeather = preset.edgeFeather
                        },
                        label = { Text(label) },
                    )
                }
            }
            val cpIsConvex = CornerPinMath.isConvexQuad(cpTlX, cpTlY, cpTrX, cpTrY, cpBlX, cpBlY, cpBrX, cpBrY)
            val cpPrimary = if (cpIsConvex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            val cpTertiary = MaterialTheme.colorScheme.tertiary
            val cpGrid = MaterialTheme.colorScheme.outlineVariant
            val cpBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
            val cpDensity = LocalDensity.current
            val cpPadPx = with(cpDensity) { 14.dp.toPx() }
            val cpHitRadiusPx = with(cpDensity) { 28.dp.toPx() }
            val latestTlX by rememberUpdatedState(cpTlX)
            val latestTlY by rememberUpdatedState(cpTlY)
            val latestTrX by rememberUpdatedState(cpTrX)
            val latestTrY by rememberUpdatedState(cpTrY)
            val latestBlX by rememberUpdatedState(cpBlX)
            val latestBlY by rememberUpdatedState(cpBlY)
            val latestBrX by rememberUpdatedState(cpBrX)
            val latestBrY by rememberUpdatedState(cpBrY)
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(156.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(cpBg)
                    .pointerInput(clip.id, cpPadPx, cpHitRadiusPx) {
                        val pad = cpPadPx
                        detectDragGestures(
                            onDragStart = { start ->
                                val pw = (size.width - pad * 2f).coerceAtLeast(1f)
                                val ph = (size.height - pad * 2f).coerceAtLeast(1f)
                                val pts = listOf(
                                    Offset(pad + latestTlX * pw, pad + latestTlY * ph),
                                    Offset(pad + latestTrX * pw, pad + latestTrY * ph),
                                    Offset(pad + latestBlX * pw, pad + latestBlY * ph),
                                    Offset(pad + latestBrX * pw, pad + latestBrY * ph),
                                )
                                var bestIdx = -1
                                var bestDist = cpHitRadiusPx
                                pts.forEachIndexed { idx, pt ->
                                    val d = (pt - start).getDistance()
                                    if (d < bestDist) {
                                        bestDist = d
                                        bestIdx = idx
                                    }
                                }
                                activeCornerIdx = bestIdx
                            },
                            onDragEnd = { activeCornerIdx = -1 },
                            onDragCancel = { activeCornerIdx = -1 },
                            onDrag = { change, dragAmount ->
                                val idx = activeCornerIdx
                                if (idx >= 0) {
                                    change.consume()
                                    val pw = (size.width - pad * 2f).coerceAtLeast(1f)
                                    val ph = (size.height - pad * 2f).coerceAtLeast(1f)
                                    val dx = dragAmount.x / pw
                                    val dy = dragAmount.y / ph
                                    when (idx) {
                                        0 -> {
                                            cpTlX = (cpTlX + dx).coerceIn(0f, 0.85f)
                                            cpTlY = (cpTlY + dy).coerceIn(0f, 0.85f)
                                        }
                                        1 -> {
                                            cpTrX = (cpTrX + dx).coerceIn(0.15f, 1f)
                                            cpTrY = (cpTrY + dy).coerceIn(0f, 0.85f)
                                        }
                                        2 -> {
                                            cpBlX = (cpBlX + dx).coerceIn(0f, 0.85f)
                                            cpBlY = (cpBlY + dy).coerceIn(0.15f, 1f)
                                        }
                                        3 -> {
                                            cpBrX = (cpBrX + dx).coerceIn(0.15f, 1f)
                                            cpBrY = (cpBrY + dy).coerceIn(0.15f, 1f)
                                        }
                                    }
                                }
                            },
                        )
                    },
            ) {
                val pad = cpPadPx
                val pw = (size.width - pad * 2f).coerceAtLeast(1f)
                val ph = (size.height - pad * 2f).coerceAtLeast(1f)
                fun pt(nx: Float, ny: Float): Offset = Offset(pad + nx * pw, pad + ny * ph)
                // Reference frame border
                drawRect(
                    color = cpGrid,
                    topLeft = Offset(pad, pad),
                    size = androidx.compose.ui.geometry.Size(pw, ph),
                    style = Stroke(width = 1.5f),
                )
                val pTl = pt(cpTlX, cpTlY)
                val pTr = pt(cpTrX, cpTrY)
                val pBr = pt(cpBrX, cpBrY)
                val pBl = pt(cpBlX, cpBlY)
                val quadPath = Path().apply {
                    moveTo(pTl.x, pTl.y)
                    lineTo(pTr.x, pTr.y)
                    lineTo(pBr.x, pBr.y)
                    lineTo(pBl.x, pBl.y)
                    close()
                }
                drawPath(path = quadPath, color = cpPrimary.copy(alpha = 0.20f))
                drawPath(path = quadPath, color = cpPrimary, style = Stroke(width = 3f, cap = StrokeCap.Round))
                listOf(pTl, pTr, pBl, pBr).forEachIndexed { idx, center ->
                    if (activeCornerIdx == idx) {
                        drawCircle(cpTertiary.copy(alpha = 0.30f), radius = 18f, center = center)
                    }
                    drawCircle(cpTertiary, radius = 9f, center = center)
                }
            }
            Text(
                text = if (cpIsConvex) {
                    "Drag any of the 4 corner handles to warp perspective."
                } else {
                    "Corners must form a convex quad (currently falling back to flat)."
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (cpIsConvex) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            )
            LabeledSlider(
                label = "Edge Feather",
                valueText = "${(cpFeather * 1000f).roundToInt()}",
                value = cpFeather,
                range = 0f..CornerPinConfig.MAX_FEATHER,
            ) { cpFeather = it }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                onClick = {
                    val defaultRain = RainGlassConfig()
                    val defaultGlow = GlowConfig()
                    filter = VideoFilterPreset.NONE
                    lookIntensity = 1f
                    customLutId = ""
                    customLutName = ""
                    customLutIntensity = 1f
                    brightness = 0f
                    contrast = 0f
                    highlights = 0f
                    shadows = 0f
                    saturation = 0f
                    warmth = 0f
                    tint = 0f
                    vignette = 0f
                    sharpen = 0f
                    filmGrain = 0f
                    halation = 0f
                    halftone = 0f
                    flowWarp = 0f
                    flowAura = 0f
                    selectiveHueStrength = 0f
                    selectiveHueTarget = 0f
                    crtRetro = 0f
                    slitScan = 0f
                    transitionIn = ClipTransition.NONE
                    fadeInMs = 0f
                    transitionOut = ClipTransition.NONE
                    fadeOutMs = 0f
                    rainEnabled = defaultRain.enabled
                    rainPreset = defaultRain.preset
                    rainDensity = defaultRain.density
                    rainDropSize = defaultRain.dropSize
                    rainFallSpeed = defaultRain.fallSpeed
                    rainRefraction = defaultRain.refraction
                    rainFogBlur = defaultRain.fogBlur
                    rainGloss = defaultRain.gloss
                    rainBlurType = defaultRain.blurType
                    glowEnabled = defaultGlow.enabled
                    glowScattering = defaultGlow.scattering
                    glowThreshold = defaultGlow.threshold
                    glowIntensity = defaultGlow.intensity
                    glowColorArgb = defaultGlow.glowColorArgb
                    blurIntensity = 0f
                    cpEnabled = false
                    cpTlX = 0f; cpTlY = 0f; cpTrX = 1f; cpTrY = 0f
                    cpBlX = 0f; cpBlY = 1f; cpBrX = 1f; cpBrY = 1f
                    cpFeather = 0f
                    activeCornerIdx = -1
                },
            ) {
                Text("Reset All")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onEvent(EditorEvent.ApplyClipEffectsToAll(buildEffects())) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Apply to All")
            }
            Button(
                onClick = { onEvent(EditorEvent.ApplyClipEffects(buildEffects())) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Apply")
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

private fun formatTransitionLabel(transition: ClipTransition): String = when (transition) {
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
