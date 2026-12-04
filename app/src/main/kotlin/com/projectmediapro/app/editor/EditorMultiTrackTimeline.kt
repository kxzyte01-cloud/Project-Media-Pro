package com.projectmediapro.app.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Title
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectmediapro.core.designsystem.theme.MediaProTimecodeStyle
import com.projectmediapro.core.model.BeatEffectKind
import com.projectmediapro.core.model.BeatMarker
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.TimeFormat
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.audioClips
import com.projectmediapro.core.model.overlayClips
import com.projectmediapro.core.model.textClips
import com.projectmediapro.core.model.videoClips
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

private enum class TimelineTrackFilter(val label: String) {
    ALL("All"),
    VIDEO("Video"),
    AUDIO("Audio"),
    OVERLAY("Overlay"),
    TEXT("Text"),
}

/**
 * Accessible multi-track timeline built for one-glance mobile editing:
 * - Track Filter / Jump pills (`All`, `Video`, `Audio`, `Overlay`, `Text`) + Zoom controls.
 * - Compact lane heights so Video, Audio, Overlay, Text, and Captions are ALL visible at once
 *   without having to scroll down 2–4 times.
 * - Full-height vertical Playhead Line clipped cleanly to the scrollable track viewport with a
 *   48dp top drag cap (zero gesture cancellation on drag, zero overlap over left headers or clips).
 * - Tapping empty lane space or tapping an already-selected clip clears selection cleanly.
 */
@Composable
fun EditorMultiTrackTimeline(
    loaded: EditorUiState.Loaded,
    playheadFlow: StateFlow<Long>,
    onEvent: (EditorEvent) -> Unit,
) {
    val project = loaded.project
    val videoClips = remember(project) { project.videoClips() }
    val audioClips = remember(project) { project.audioClips() }
    val overlayClips = remember(project) { project.overlayClips() }
    val textClips = remember(project) { project.textClips() }
    val captionLines = loaded.captionDocument?.lines.orEmpty()

    val totalDurationMs = remember(project) {
        TimelineSanitizer.latestClipEndMs(project.tracks).coerceAtLeast(project.durationMs).coerceAtLeast(5_000L)
    }

    var filter by rememberSaveable { mutableStateOf(TimelineTrackFilter.ALL) }
    var dpPerSecond by rememberSaveable { mutableFloatStateOf(44f) }

    val density = LocalDensity.current
    val totalSec = (totalDurationMs.toFloat() / 1_000f).coerceAtLeast(1f)
    val maxSafeDpPerSecond = (240_000f / (density.density.coerceAtLeast(1f) * totalSec)).coerceAtLeast(2f)
    val effectiveDpPerSecond = dpPerSecond.coerceAtMost(maxSafeDpPerSecond)
    val pxPerMs = with(density) { (effectiveDpPerSecond.dp.toPx()) / 1_000f }
    val horizontalScroll = rememberScrollState()
    val verticalScroll = rememberScrollState()
    val headerWidth = 48.dp
    val contentWidthDp = (totalSec * effectiveDpPerSecond).dp + 120.dp

    val handleClipTap: (String) -> Unit = remember(loaded.selectedClipId, onEvent) {
        { clipId ->
            if (loaded.selectedClipId == clipId) {
                onEvent(EditorEvent.ClearSelection)
            } else {
                onEvent(EditorEvent.SelectClip(clipId))
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0E16)),
    ) {
        // Track Filter / Jump Pills + Zoom Controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(
                    items = TimelineTrackFilter.entries,
                    key = { it.name },
                ) { item ->
                    val countSuffix = when (item) {
                        TimelineTrackFilter.ALL -> ""
                        TimelineTrackFilter.VIDEO -> if (videoClips.isNotEmpty()) " (${videoClips.size})" else ""
                        TimelineTrackFilter.AUDIO -> if (audioClips.isNotEmpty()) " (${audioClips.size})" else ""
                        TimelineTrackFilter.OVERLAY -> if (overlayClips.isNotEmpty()) " (${overlayClips.size})" else ""
                        TimelineTrackFilter.TEXT -> if (textClips.isNotEmpty()) " (${textClips.size})" else ""
                    }
                    FilterChip(
                        selected = filter == item,
                        onClick = { filter = item },
                        label = {
                            Text(
                                text = "${item.label}$countSuffix",
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    )
                }
            }

            IconButton(
                onClick = { dpPerSecond = (dpPerSecond * 0.78f).coerceIn(16f, 160f) },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(Icons.Rounded.ZoomOut, contentDescription = "Zoom out timeline", modifier = Modifier.size(20.dp))
            }
            IconButton(
                onClick = { dpPerSecond = (dpPerSecond * 1.28f).coerceIn(16f, 160f) },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(Icons.Rounded.ZoomIn, contentDescription = "Zoom in timeline", modifier = Modifier.size(20.dp))
            }
        }

        // Multi-Track Canvas with Clipped Full-Height Vertical Playhead Line Overlay
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(verticalScroll),
            ) {
                // 1. Time Ruler + Beat Marker Diamonds
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp)
                        .background(Color(0xFF0E1420)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .width(headerWidth)
                            .fillMaxHeight()
                            .clickable { onEvent(EditorEvent.OpenBeats) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = "Beats",
                            tint = Color(0xFFFACC15),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .horizontalScroll(horizontalScroll)
                            .pointerInput(totalDurationMs, pxPerMs) {
                                detectTapGestures { offset ->
                                    val targetMs = (offset.x / pxPerMs).toLong().coerceIn(0L, totalDurationMs)
                                    onEvent(EditorEvent.SeekTimeline(targetMs, isScrubbing = false))
                                }
                            },
                    ) {
                        TimeRulerBar(
                            totalDurationMs = totalDurationMs,
                            dpPerSecond = effectiveDpPerSecond,
                            widthDp = contentWidthDp,
                            beatMarkers = project.beatMarkers,
                            onBeatTap = { marker ->
                                onEvent(EditorEvent.SeekTimeline(marker.timeMs, isScrubbing = false))
                            },
                        )
                    }
                }

                // 2. Video Lane
                if (filter == TimelineTrackFilter.ALL || filter == TimelineTrackFilter.VIDEO) {
                    TimelineTrackRow(
                        icon = Icons.Rounded.Videocam,
                        laneColor = Color(0xFF38BDF8),
                        laneHeight = 44.dp,
                        headerWidth = headerWidth,
                        contentWidth = contentWidthDp,
                        scrollState = horizontalScroll,
                        clips = videoClips,
                        selectedClipId = loaded.selectedClipId,
                        dpPerSecond = effectiveDpPerSecond,
                        emptyHint = "Tap + Video below",
                        onSelectClip = handleClipTap,
                        onClearSelection = { onEvent(EditorEvent.ClearSelection) },
                    )
                }

                // 3. Audio Lane (immediately visible right under Video!)
                if (filter == TimelineTrackFilter.ALL || filter == TimelineTrackFilter.AUDIO) {
                    TimelineTrackRow(
                        icon = Icons.Rounded.MusicNote,
                        laneColor = Color(0xFF34D399),
                        laneHeight = 34.dp,
                        headerWidth = headerWidth,
                        contentWidth = contentWidthDp,
                        scrollState = horizontalScroll,
                        clips = audioClips,
                        selectedClipId = loaded.selectedClipId,
                        dpPerSecond = effectiveDpPerSecond,
                        emptyHint = "Audio / Voiceover",
                        onSelectClip = handleClipTap,
                        onClearSelection = { onEvent(EditorEvent.ClearSelection) },
                    )
                }

                // 4. Overlay / PiP Lane
                if (filter == TimelineTrackFilter.ALL || filter == TimelineTrackFilter.OVERLAY) {
                    TimelineTrackRow(
                        icon = Icons.Rounded.Layers,
                        laneColor = Color(0xFF818CF8),
                        laneHeight = 30.dp,
                        headerWidth = headerWidth,
                        contentWidth = contentWidthDp,
                        scrollState = horizontalScroll,
                        clips = overlayClips,
                        selectedClipId = loaded.selectedClipId,
                        dpPerSecond = effectiveDpPerSecond,
                        emptyHint = "PiP / Overlays",
                        onSelectClip = handleClipTap,
                        onClearSelection = { onEvent(EditorEvent.ClearSelection) },
                    )
                }

                // 5. Text Lane
                if (filter == TimelineTrackFilter.ALL || filter == TimelineTrackFilter.TEXT) {
                    TimelineTrackRow(
                        icon = Icons.Rounded.Title,
                        laneColor = Color(0xFFFACC15),
                        laneHeight = 30.dp,
                        headerWidth = headerWidth,
                        contentWidth = contentWidthDp,
                        scrollState = horizontalScroll,
                        clips = textClips,
                        selectedClipId = loaded.selectedClipId,
                        dpPerSecond = effectiveDpPerSecond,
                        emptyHint = "Text",
                        onSelectClip = handleClipTap,
                        onClearSelection = { onEvent(EditorEvent.ClearSelection) },
                    )
                }

                // 6. Captions Lane (when captions exist; uses CaptionLine.startTimeUs / endTimeUs)
                if (filter == TimelineTrackFilter.ALL && captionLines.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(26.dp)
                            .padding(vertical = 1.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(headerWidth)
                                .fillMaxHeight()
                                .background(Color(0xFF111724))
                                .clickable { onEvent(EditorEvent.OpenCaptions) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Subtitles,
                                contentDescription = "Captions",
                                tint = Color(0xFFF472B6),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .horizontalScroll(horizontalScroll),
                        ) {
                            Box(modifier = Modifier.width(contentWidthDp).fillMaxHeight()) {
                                for (line in captionLines) {
                                    val startDp = ((line.startTimeUs / 1_000_000f) * effectiveDpPerSecond).dp
                                    val durDp = (((line.endTimeUs - line.startTimeUs).coerceAtLeast(250_000L) / 1_000_000f) * effectiveDpPerSecond).dp
                                    Box(
                                        modifier = Modifier
                                            .offset(x = startDp)
                                            .width(durDp.coerceAtLeast(28.dp))
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color(0xFF4A1936))
                                            .clickable { onEvent(EditorEvent.OpenCaptions) }
                                            .padding(horizontal = 4.dp),
                                        contentAlignment = Alignment.CenterStart,
                                    ) {
                                        Text(
                                            text = line.text,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFFFCE7F3),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Clipped Playhead Overlay (strictly inside track viewport, never covering left headers)
            FullHeightVerticalPlayheadOverlay(
                playheadFlow = playheadFlow,
                totalDurationMs = totalDurationMs,
                pxPerMs = pxPerMs,
                scrollOffsetPx = horizontalScroll.value,
                headerWidth = headerWidth,
                onEvent = onEvent,
            )
        }
    }
}

/**
 * Isolated 60 Hz playhead overlay:
 * - Draws a crisp full-height vertical line across EVERY track (non-interactive over lanes so
 *   narrow clips underneath stay tappable).
 * - Places a 48dp-wide interactive drag handle cap on the top ruler so dragging scrubs smoothly
 *   without ever cancelling mid-gesture (`rememberUpdatedState` prevents pointerInput restarts).
 */
@Composable
private fun FullHeightVerticalPlayheadOverlay(
    playheadFlow: StateFlow<Long>,
    totalDurationMs: Long,
    pxPerMs: Float,
    scrollOffsetPx: Int,
    headerWidth: Dp,
    onEvent: (EditorEvent) -> Unit,
) {
    val playheadMs by playheadFlow.collectAsStateWithLifecycle()
    val latestPlayheadMs by rememberUpdatedState(playheadMs)
    val latestOnEvent by rememberUpdatedState(onEvent)
    val density = LocalDensity.current
    val handleWidth = 48.dp
    val halfHandlePx = with(density) { (handleWidth / 2).toPx() }
    val playheadContentX = (playheadMs.toFloat() * pxPerMs) - scrollOffsetPx.toFloat()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = headerWidth)
            .clipToBounds(),
    ) {
        // 1. Non-interactive full-height glowing vertical beam across all tracks
        Canvas(modifier = Modifier.fillMaxSize()) {
            val x = playheadContentX
            if (x >= -12f && x <= size.width + 12f) {
                val capHeight = 16.dp.toPx()
                val capHalfW = 7.5.dp.toPx()
                val beamColor = Color(0xFF38BDF8)

                drawLine(
                    color = beamColor.copy(alpha = 0.28f),
                    start = Offset(x, capHeight),
                    end = Offset(x, size.height),
                    strokeWidth = 5.dp.toPx(),
                )
                drawLine(
                    color = Color.White,
                    start = Offset(x, capHeight),
                    end = Offset(x, size.height),
                    strokeWidth = 2.dp.toPx(),
                )
                val capPath = Path().apply {
                    moveTo(x - capHalfW, 1.dp.toPx())
                    lineTo(x + capHalfW, 1.dp.toPx())
                    lineTo(x + capHalfW, capHeight * 0.62f)
                    lineTo(x, capHeight)
                    lineTo(x - capHalfW, capHeight * 0.62f)
                    close()
                }
                drawPath(path = capPath, color = beamColor)
            }
        }

        // 2. Interactive 48dp x 36dp top scrubber handle (keyed without playheadMs -> never cancels on drag!)
        Box(
            modifier = Modifier
                .offset { IntOffset((playheadContentX - halfHandlePx).roundToInt(), 0) }
                .width(handleWidth)
                .height(36.dp)
                .pointerInput(totalDurationMs, pxPerMs) {
                    var scrubMs = latestPlayheadMs.toFloat()
                    detectHorizontalDragGestures(
                        onDragStart = { scrubMs = latestPlayheadMs.toFloat() },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            scrubMs = (scrubMs + dragAmount / pxPerMs).coerceIn(0f, totalDurationMs.toFloat())
                            latestOnEvent(EditorEvent.SeekTimeline(scrubMs.toLong(), isScrubbing = true))
                        },
                        onDragEnd = {
                            latestOnEvent(EditorEvent.SeekTimeline(scrubMs.toLong(), isScrubbing = false))
                        },
                        onDragCancel = {
                            latestOnEvent(EditorEvent.SeekTimeline(scrubMs.toLong(), isScrubbing = false))
                        },
                    )
                },
        )
    }
}

@Composable
private fun TimeRulerBar(
    totalDurationMs: Long,
    dpPerSecond: Float,
    widthDp: Dp,
    beatMarkers: List<BeatMarker>,
    onBeatTap: (BeatMarker) -> Unit,
) {
    val totalSeconds = ((totalDurationMs / 1_000L) + 2L).toInt().coerceAtLeast(5)
    val tickStepSec = when {
        dpPerSecond >= 60f -> 1
        dpPerSecond >= 28f -> 2
        else -> 5
    }
    Box(
        modifier = Modifier
            .width(widthDp)
            .fillMaxHeight(),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val pxPerSec = dpPerSecond.dp.toPx()
            val tickColor = Color(0xFF475569)
            for (sec in 0..totalSeconds) {
                val x = sec * pxPerSec
                val major = sec % tickStepSec == 0
                drawLine(
                    color = if (major) Color(0xFF94A3B8) else tickColor,
                    start = Offset(x, if (major) size.height * 0.45f else size.height * 0.72f),
                    end = Offset(x, size.height),
                    strokeWidth = if (major) 1.5f else 1f,
                )
            }
        }
        for (sec in 0..totalSeconds step tickStepSec) {
            Text(
                text = TimeFormat.standard(sec * 1_000L),
                style = MediaProTimecodeStyle,
                color = Color(0xFF94A3B8),
                modifier = Modifier
                    .offset(x = (sec * dpPerSecond).dp + 3.dp, y = 2.dp),
            )
        }
        // Beat Marker pins directly on the ruler
        for (marker in beatMarkers) {
            val pinColor = when (marker.effect) {
                BeatEffectKind.NONE -> Color(0xFFFACC15)
                BeatEffectKind.ZOOM_PUNCH -> Color(0xFF0EA5E9)
                BeatEffectKind.ZOOM_PULSE -> Color(0xFF38BDF8)
                BeatEffectKind.FLASH -> Color(0xFFFFFFFF)
                BeatEffectKind.SHAKE -> Color(0xFFFB7185)
                BeatEffectKind.GLITCH -> Color(0xFFC084FC)
            }
            Box(
                modifier = Modifier
                    .offset(x = ((marker.timeMs / 1_000f) * dpPerSecond).dp - 12.dp, y = 4.dp)
                    .size(24.dp)
                    .clickable { onBeatTap(marker) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(pinColor),
                )
            }
        }
    }
}

@Composable
private fun TimelineTrackRow(
    icon: ImageVector,
    laneColor: Color,
    laneHeight: Dp,
    headerWidth: Dp,
    contentWidth: Dp,
    scrollState: ScrollState,
    clips: List<Clip>,
    selectedClipId: String?,
    dpPerSecond: Float,
    emptyHint: String,
    onSelectClip: (String) -> Unit,
    onClearSelection: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(laneHeight)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Fixed left lane icon header
        Box(
            modifier = Modifier
                .width(headerWidth)
                .fillMaxHeight()
                .background(Color(0xFF111724)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = emptyHint,
                tint = laneColor,
                modifier = Modifier.size(16.dp),
            )
        }

        // Scrollable clip lane (tapping empty lane space clears selection cleanly)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(Color(0xFF0D121D))
                .horizontalScroll(scrollState)
                .pointerInput(Unit) {
                    detectTapGestures { onClearSelection() }
                },
        ) {
            Box(
                modifier = Modifier
                    .width(contentWidth)
                    .fillMaxHeight(),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (clips.isEmpty()) {
                    Text(
                        text = emptyHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF475569),
                        modifier = Modifier.padding(start = 10.dp),
                    )
                } else {
                    for (clip in clips) {
                        val startDp = ((clip.startTimeMs.coerceAtLeast(0L) / 1_000f) * dpPerSecond).dp
                        val durMs = TimelineSanitizer.effectiveDurationMs(clip)
                        val widthDp = ((durMs / 1_000f) * dpPerSecond).dp.coerceAtLeast(24.dp)
                        val isSelected = clip.id == selectedClipId
                        val label = clip.textContent.takeIf { it.isNotBlank() }
                            ?: clip.mediaUri.substringAfterLast('/').ifBlank { "Clip" }

                        Box(
                            modifier = Modifier
                                .offset(x = startDp)
                                .width(widthDp)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    if (isSelected) laneColor.copy(alpha = 0.34f) else laneColor.copy(alpha = 0.18f),
                                )
                                .border(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) Color.White else laneColor.copy(alpha = 0.65f),
                                    shape = RoundedCornerShape(6.dp),
                                )
                                .clickable { onSelectClip(clip.id) }
                                .padding(horizontal = 6.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (clip.chromaKey.enabled || clip.visualEffects?.rainGlass?.enabled == true) {
                                    Icon(
                                        imageVector = Icons.Rounded.AutoAwesome,
                                        contentDescription = "FX active",
                                        tint = Color(0xFFFACC15),
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
