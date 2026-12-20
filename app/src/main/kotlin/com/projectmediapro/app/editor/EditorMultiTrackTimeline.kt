package com.projectmediapro.app.editor

import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlin.math.ceil
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Newspaper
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private enum class TimelineTrackFilter(val label: String) {
    ALL("All"),
    VIDEO("Video"),
    AUDIO("Audio"),
    OVERLAY("Overlay"),
    TEXT("Text"),
    CAPTIONS("Captions"),
    NEWS("News"),
}

/**
 * Accessible multi-track timeline built for one-glance mobile editing:
 * - Track Filter / Jump pills (`All`, `Video`, `Audio`, `Overlay`, `Text`, `Captions`) + Zoom.
 * - CapCut-style fixed center playhead: scrolling the timeline horizontally scrubs the video
 *   continuously under your finger, and playback smoothly glides the timeline under the playhead.
 * - Compact lane heights so Video, Audio, Overlay, Text, and Captions are visible together.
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
    val newsOverlays = project.newsOverlays
    val captionOffsetUs = loaded.captionDocument?.globalOffsetUs ?: 0L

    val videoDurationMs = remember(project) {
        TimelineSanitizer.videoDurationMs(project)
            .coerceAtLeast(project.durationMs)
    }
    val totalDurationMs = remember(project) {
        val newsEnd = project.newsOverlays.maxOfOrNull { it.endTimeMs } ?: 0L
        TimelineSanitizer.latestClipEndMs(project.tracks)
            .coerceAtLeast(project.durationMs)
            .coerceAtLeast(newsEnd)
            .coerceAtLeast(5_000L)
    }

    var filter by rememberSaveable { mutableStateOf(TimelineTrackFilter.ALL) }
    var dpPerSecond by rememberSaveable { mutableFloatStateOf(44f) }

    val density = LocalDensity.current
    val totalSec = (totalDurationMs.toFloat() / 1_000f).coerceAtLeast(1f)
    val maxSafeDpPerSecond = (30_000f / (density.density.coerceAtLeast(1f) * totalSec)).coerceIn(0.25f, 160f)
    val minDpPerSecond = minOf(16f, maxSafeDpPerSecond * 0.25f).coerceAtLeast(0.25f)
    val effectiveDpPerSecond = dpPerSecond.coerceIn(minDpPerSecond, maxSafeDpPerSecond)
    val pxPerMs = with(density) { (effectiveDpPerSecond.dp.toPx()) / 1_000f }.coerceAtLeast(1e-5f)
    val horizontalScroll = rememberScrollState()
    val verticalScroll = rememberScrollState()
    val headerWidth = 48.dp
    val contentWidthDp = (totalSec * effectiveDpPerSecond).dp
    val latestOnEvent by rememberUpdatedState(onEvent)

    val isProgrammaticScroll = remember { booleanArrayOf(false) }
    val lastProgrammaticPx = remember { intArrayOf(-1) }
    val userScrollingState = remember { booleanArrayOf(false) }
    // Suppress stale pre-seek playheadFlow emissions for 350 ms after a user scrub so the timeline never snaps back.
    val lastUserSeekWallMs = remember { longArrayOf(-1_000L) }
    val isTimelineDragged by horizontalScroll.interactionSource.collectIsDraggedAsState()
    val latestIsDragged by rememberUpdatedState(isTimelineDragged)

    // 1. User horizontal drag/fling -> continuously scrubs playhead & video (never fires on programmatic glides)
    LaunchedEffect(horizontalScroll, pxPerMs, totalDurationMs) {
        snapshotFlow { Triple(horizontalScroll.value, horizontalScroll.isScrollInProgress, latestIsDragged) }
            .collect { (scrollPx, isScrolling, isDragged) ->
                if (isProgrammaticScroll[0]) return@collect
                if (!isDragged && lastProgrammaticPx[0] >= 0 && abs(scrollPx - lastProgrammaticPx[0]) <= 2) {
                    return@collect
                }
                val targetMs = (scrollPx.toFloat() / pxPerMs).toLong().coerceIn(0L, totalDurationMs)
                if (isDragged || (userScrollingState[0] && isScrolling)) {
                    userScrollingState[0] = true
                    lastProgrammaticPx[0] = -1
                    lastUserSeekWallMs[0] = SystemClock.elapsedRealtime()
                    latestOnEvent(EditorEvent.SeekTimeline(targetMs, isScrubbing = true))
                } else if (userScrollingState[0]) {
                    userScrollingState[0] = false
                    lastUserSeekWallMs[0] = SystemClock.elapsedRealtime()
                    latestOnEvent(EditorEvent.SeekTimeline(targetMs, isScrubbing = false))
                }
            }
    }

    // 2. External playhead updates (playback, zoom, caption tap, beat tap) -> smoothly glide timeline
    LaunchedEffect(playheadFlow, horizontalScroll, pxPerMs, totalDurationMs) {
        // Reset settle guard on zoom/duration change and wait one frame so horizontalScroll.maxValue reflects new layout.
        lastUserSeekWallMs[0] = -1_000L
        withFrameNanos { }
        playheadFlow.collectLatest { ms ->
            val elapsedSinceScrub = SystemClock.elapsedRealtime() - lastUserSeekWallMs[0]
            if (elapsedSinceScrub in 0L until 350L) {
                delay(350L - elapsedSinceScrub)
            }
            if (!latestIsDragged && !horizontalScroll.isScrollInProgress) {
                val targetPx = (ms.coerceIn(0L, totalDurationMs).toFloat() * pxPerMs)
                    .roundToInt()
                    .coerceIn(0, horizontalScroll.maxValue)
                if (abs(horizontalScroll.value - targetPx) > 2) {
                    userScrollingState[0] = false
                    lastProgrammaticPx[0] = targetPx
                    isProgrammaticScroll[0] = true
                    try {
                        horizontalScroll.scrollTo(targetPx)
                    } finally {
                        isProgrammaticScroll[0] = false
                    }
                }
            }
        }
    }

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
                modifier = Modifier.weight(1f).horizontalEdgeFade(),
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
                        TimelineTrackFilter.CAPTIONS -> if (captionLines.isNotEmpty()) " (${captionLines.size})" else ""
                        TimelineTrackFilter.NEWS -> if (newsOverlays.isNotEmpty()) " (${newsOverlays.size})" else ""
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
                onClick = { dpPerSecond = (effectiveDpPerSecond * 0.78f).coerceIn(minDpPerSecond, maxSafeDpPerSecond) },
                enabled = effectiveDpPerSecond > minDpPerSecond + 0.05f,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(Icons.Rounded.ZoomOut, contentDescription = "Zoom out timeline", modifier = Modifier.size(20.dp))
            }
            IconButton(
                onClick = { dpPerSecond = (effectiveDpPerSecond * 1.28f).coerceIn(minDpPerSecond, maxSafeDpPerSecond) },
                enabled = effectiveDpPerSecond < maxSafeDpPerSecond - 0.05f,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(Icons.Rounded.ZoomIn, contentDescription = "Zoom in timeline", modifier = Modifier.size(20.dp))
            }
        }

        // Multi-Track Canvas with Fixed Center Playhead Overlay + 2-finger pinch-to-zoom (P1-F)
        val latestDpPerSec by rememberUpdatedState(effectiveDpPerSecond)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .systemGestureExclusion()
                .pointerInput(minDpPerSecond, maxSafeDpPerSecond) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount >= 2) {
                                val zoomChange = event.calculateZoom()
                                if (kotlin.math.abs(zoomChange - 1f) > 0.01f) {
                                    dpPerSecond = (latestDpPerSec * zoomChange)
                                        .coerceIn(minDpPerSecond, maxSafeDpPerSecond)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
        ) {
            val viewportWidthDp = (maxWidth - headerWidth).coerceAtLeast(1.dp)
            val halfViewportDp = viewportWidthDp / 2f
            val showVideoLane = filter == TimelineTrackFilter.ALL || filter == TimelineTrackFilter.VIDEO
            val showAudioLane = filter == TimelineTrackFilter.ALL || filter == TimelineTrackFilter.AUDIO
            val showOverlayLane = filter == TimelineTrackFilter.ALL || filter == TimelineTrackFilter.OVERLAY
            val showTextLane = filter == TimelineTrackFilter.ALL || filter == TimelineTrackFilter.TEXT
            val showCaptionsLane = filter == TimelineTrackFilter.CAPTIONS ||
                (filter == TimelineTrackFilter.ALL && captionLines.isNotEmpty())
            val showNewsLane = filter == TimelineTrackFilter.NEWS ||
                (filter == TimelineTrackFilter.ALL && newsOverlays.isNotEmpty())

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(verticalScroll),
            ) {
                // Fixed left lane icon headers (aligned 1:1 with scrollable track lanes on the right)
                Column(modifier = Modifier.width(headerWidth)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(30.dp)
                            .background(Color(0xFF0E1420))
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
                    if (showVideoLane) {
                        TimelineLaneHeader(
                            icon = Icons.Rounded.Videocam,
                            laneColor = Color(0xFF38BDF8),
                            laneHeight = 44.dp,
                            contentDescription = "Video",
                        )
                    }
                    if (showAudioLane) {
                        TimelineLaneHeader(
                            icon = Icons.Rounded.MusicNote,
                            laneColor = Color(0xFF34D399),
                            laneHeight = 34.dp,
                            contentDescription = "Audio",
                        )
                    }
                    if (showOverlayLane) {
                        TimelineLaneHeader(
                            icon = Icons.Rounded.Layers,
                            laneColor = Color(0xFF818CF8),
                            laneHeight = 30.dp,
                            contentDescription = "Overlays",
                        )
                    }
                    if (showTextLane) {
                        TimelineLaneHeader(
                            icon = Icons.Rounded.Title,
                            laneColor = Color(0xFFFACC15),
                            laneHeight = 30.dp,
                            contentDescription = "Text",
                        )
                    }
                    if (showCaptionsLane) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(28.dp)
                                .padding(vertical = 1.dp)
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
                    }
                    if (showNewsLane) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(28.dp)
                                .padding(vertical = 1.dp)
                                .background(Color(0xFF111724))
                                .clickable { onEvent(EditorEvent.OpenNewsStudio) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Newspaper,
                                contentDescription = "News Graphics",
                                tint = Color(0xFFEF4444),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }

                // Single shared horizontalScroll container for ruler + all lanes (eliminates ScrollState fighting)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(horizontalScroll),
                ) {
                    // 1. Time Ruler + Beat Marker Diamonds
                    Row(
                        modifier = Modifier
                            .height(30.dp)
                            .background(Color(0xFF0E1420)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(modifier = Modifier.width(halfViewportDp))
                        Box(
                            modifier = Modifier
                                .width(contentWidthDp)
                                .fillMaxHeight()
                                .pointerInput(totalDurationMs, pxPerMs) {
                                    detectTapGestures { offset ->
                                        lastUserSeekWallMs[0] = -1_000L
                                        val targetMs = (offset.x / pxPerMs).toLong().coerceIn(0L, totalDurationMs)
                                        latestOnEvent(EditorEvent.SeekTimeline(targetMs, isScrubbing = false))
                                    }
                                },
                        ) {
                            TimeRulerBar(
                                totalDurationMs = totalDurationMs,
                                dpPerSecond = effectiveDpPerSecond,
                                widthDp = contentWidthDp,
                                beatMarkers = project.beatMarkers,
                                onBeatTap = { marker ->
                                    lastUserSeekWallMs[0] = -1_000L
                                    onEvent(EditorEvent.SeekTimeline(marker.timeMs, isScrubbing = false))
                                },
                            )
                        }
                        Spacer(modifier = Modifier.width(halfViewportDp))
                    }

                    // 2. Video Lane
                    if (showVideoLane) {
                        TimelineTrackRow(
                            laneColor = Color(0xFF38BDF8),
                            laneHeight = 44.dp,
                            halfViewportDp = halfViewportDp,
                            contentWidth = contentWidthDp,
                            clips = videoClips,
                            selectedClipId = loaded.selectedClipId,
                            dpPerSecond = effectiveDpPerSecond,
                            pxPerMs = pxPerMs,
                            isFreeTimedLane = false,
                            maxTimedEndMs = null,
                            emptyHint = "Tap + Media below",
                            onSelectClip = handleClipTap,
                            onClearSelection = { onEvent(EditorEvent.ClearSelection) },
                            onMoveTimedClip = null,
                            onReorderVideoClip = { clipId, delta ->
                                onEvent(EditorEvent.SelectClip(clipId))
                                onEvent(EditorEvent.MoveSelected(delta))
                            },
                            onResizeStillClip = { clipId, newDurationMs ->
                                onEvent(EditorEvent.SetStillImageDuration(clipId, newDurationMs))
                            },
                            onTrimVideoClip = { clipId, newTrimStartMs, newTrimEndMs ->
                                onEvent(EditorEvent.SelectClip(clipId))
                                onEvent(EditorEvent.ApplyTrim(newTrimStartMs, newTrimEndMs))
                            },
                        )
                    }

                    // 3. Audio Lane
                    if (showAudioLane) {
                        TimelineTrackRow(
                            laneColor = Color(0xFF34D399),
                            laneHeight = 34.dp,
                            halfViewportDp = halfViewportDp,
                            contentWidth = contentWidthDp,
                            clips = audioClips,
                            selectedClipId = loaded.selectedClipId,
                            dpPerSecond = effectiveDpPerSecond,
                            pxPerMs = pxPerMs,
                            isFreeTimedLane = true,
                            maxTimedEndMs = null,
                            emptyHint = "Audio / Voiceover",
                            onSelectClip = handleClipTap,
                            onClearSelection = { onEvent(EditorEvent.ClearSelection) },
                            onMoveTimedClip = { clipId, newStartMs, durMs ->
                                onEvent(EditorEvent.ResizeTimedClip(clipId, newStartMs, durMs))
                            },
                            onReorderVideoClip = null,
                        )
                    }

                    // 4. Overlay / PiP Lane
                    if (showOverlayLane) {
                        TimelineTrackRow(
                            laneColor = Color(0xFF818CF8),
                            laneHeight = 30.dp,
                            halfViewportDp = halfViewportDp,
                            contentWidth = contentWidthDp,
                            clips = overlayClips,
                            selectedClipId = loaded.selectedClipId,
                            dpPerSecond = effectiveDpPerSecond,
                            pxPerMs = pxPerMs,
                            isFreeTimedLane = true,
                            maxTimedEndMs = videoDurationMs.takeIf { it > 0L },
                            emptyHint = "PiP / Overlays",
                            onSelectClip = handleClipTap,
                            onClearSelection = { onEvent(EditorEvent.ClearSelection) },
                            onMoveTimedClip = { clipId, newStartMs, durMs ->
                                onEvent(EditorEvent.ResizeTimedClip(clipId, newStartMs, durMs))
                            },
                            onReorderVideoClip = null,
                            allowTimedTrim = true,
                        )
                    }

                    // 5. Text Lane
                    if (showTextLane) {
                        TimelineTrackRow(
                            laneColor = Color(0xFFFACC15),
                            laneHeight = 30.dp,
                            halfViewportDp = halfViewportDp,
                            contentWidth = contentWidthDp,
                            clips = textClips,
                            selectedClipId = loaded.selectedClipId,
                            dpPerSecond = effectiveDpPerSecond,
                            pxPerMs = pxPerMs,
                            isFreeTimedLane = true,
                            maxTimedEndMs = videoDurationMs.takeIf { it > 0L },
                            emptyHint = "Text",
                            onSelectClip = handleClipTap,
                            onClearSelection = { onEvent(EditorEvent.ClearSelection) },
                            onMoveTimedClip = { clipId, newStartMs, durMs ->
                                onEvent(EditorEvent.ResizeTimedClip(clipId, newStartMs, durMs))
                            },
                            onReorderVideoClip = null,
                            allowTimedTrim = true,
                        )
                    }

                    // 6. Captions Lane
                    if (showCaptionsLane) {
                        Row(
                            modifier = Modifier
                                .height(28.dp)
                                .padding(vertical = 1.dp)
                                .background(Color(0xFF0D121D)),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Spacer(modifier = Modifier.width(halfViewportDp))
                            Box(
                                modifier = Modifier
                                    .width(contentWidthDp)
                                    .fillMaxHeight(),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (captionLines.isEmpty()) {
                                    Text(
                                        text = "Tap Captions to generate or import",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF94A3B8),
                                        modifier = Modifier
                                            .clickable { onEvent(EditorEvent.OpenCaptions) }
                                            .padding(start = 10.dp),
                                    )
                                } else {
                                    for (line in captionLines) {
                                        key(line.startTimeUs, line.endTimeUs, line.text) {
                                            val startUs = (line.startTimeUs + captionOffsetUs).coerceAtLeast(0L)
                                            val durUs = (line.endTimeUs - line.startTimeUs).coerceAtLeast(250_000L)
                                            val startDp = ((startUs / 1_000_000f) * effectiveDpPerSecond).dp
                                            val durDp = ((durUs / 1_000_000f) * effectiveDpPerSecond).dp
                                            val isCapSelected = loaded.isCaptionsSelected
                                            Box(
                                            modifier = Modifier
                                                .offset(x = startDp)
                                                .width(durDp.coerceAtLeast(28.dp))
                                                .fillMaxHeight()
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(if (isCapSelected) Color(0xFF831843) else Color(0xFF4A1936))
                                                .border(
                                                    width = if (isCapSelected) 2.dp else 1.dp,
                                                    color = if (isCapSelected) Color(0xFFF9A8D4) else Color(0xFFF472B6).copy(alpha = 0.6f),
                                                    shape = RoundedCornerShape(4.dp),
                                                )
                                                .clickable {
                                                    if (isCapSelected) {
                                                        onEvent(EditorEvent.OpenCaptions)
                                                    } else {
                                                        onEvent(EditorEvent.SelectCaptions)
                                                    }
                                                }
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
                            Spacer(modifier = Modifier.width(halfViewportDp))
                        }
                    }

                    // 7. Broadcast News Lane
                    if (showNewsLane) {
                        Row(
                            modifier = Modifier
                                .height(28.dp)
                                .padding(vertical = 1.dp)
                                .background(Color(0xFF0D121D)),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Spacer(modifier = Modifier.width(halfViewportDp))
                            Box(
                                modifier = Modifier
                                    .width(contentWidthDp)
                                    .fillMaxHeight(),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (newsOverlays.isEmpty()) {
                                    Text(
                                        text = "Tap News below to add broadcast graphics",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF94A3B8),
                                        modifier = Modifier
                                            .clickable { onEvent(EditorEvent.OpenNewsStudio) }
                                            .padding(start = 10.dp),
                                    )
                                } else {
                                    for (item in newsOverlays) {
                                        key(item.id) {
                                            val startDp = ((item.startTimeMs.coerceAtLeast(0L) / 1_000f) * effectiveDpPerSecond).dp
                                            val durDp = ((item.durationMs.coerceAtLeast(600L) / 1_000f) * effectiveDpPerSecond).dp
                                            val isNewsSelected = loaded.selectedNewsOverlayId == item.id
                                            Box(
                                                modifier = Modifier
                                                    .offset(x = startDp)
                                                    .width(durDp.coerceAtLeast(32.dp))
                                                    .fillMaxHeight()
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(if (isNewsSelected) Color(0xFF7F1D1D) else Color(0xFF4C141E))
                                                    .border(
                                                        width = if (isNewsSelected) 2.dp else 1.dp,
                                                        color = if (isNewsSelected) Color(0xFFFCA5A5) else Color(0xFFEF4444).copy(alpha = 0.75f),
                                                        shape = RoundedCornerShape(4.dp),
                                                    )
                                                    .clickable {
                                                        if (isNewsSelected) {
                                                            onEvent(EditorEvent.OpenNewsStudio)
                                                        } else {
                                                            onEvent(EditorEvent.SelectNewsOverlay(item.id))
                                                        }
                                                    }
                                                    .padding(horizontal = 4.dp),
                                                contentAlignment = Alignment.CenterStart,
                                            ) {
                                                Text(
                                                    text = item.headline.ifBlank { item.badgeLabel.ifBlank { "NEWS" } },
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = Color(0xFFFEE2E2),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.width(halfViewportDp))
                        }
                    }
                }
            }

            // Fixed Center Playhead Line Overlay (tracks stay interactive underneath)
            CenterFixedPlayheadBeam(headerWidth = headerWidth)
        }
    }
}

@Composable
private fun CenterFixedPlayheadBeam(headerWidth: Dp) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = headerWidth)
            .clipToBounds(),
    ) {
        val capPath = remember { Path() }
        Canvas(modifier = Modifier.fillMaxSize()) {
            val x = size.width / 2f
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
            capPath.rewind()
            capPath.moveTo(x - capHalfW, 1.dp.toPx())
            capPath.lineTo(x + capHalfW, 1.dp.toPx())
            capPath.lineTo(x + capHalfW, capHeight * 0.62f)
            capPath.lineTo(x, capHeight)
            capPath.lineTo(x - capHalfW, capHeight * 0.62f)
            capPath.close()
            drawPath(path = capPath, color = beamColor)
        }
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
    val totalSeconds = (totalDurationMs / 1_000L).coerceIn(5L, 86_400L).toInt()
    val baseStepSec = when {
        dpPerSecond >= 60f -> 1
        dpPerSecond >= 28f -> 2
        dpPerSecond >= 12f -> 5
        dpPerSecond >= 5f -> 15
        else -> 30
    }
    // Guarantee at least 72 dp between consecutive major timecode labels so digits never overlap at any zoom level.
    val minStepForLabelWidth = ceil(72f / dpPerSecond.coerceAtLeast(0.5f)).toInt().coerceAtLeast(1)
    val minStepForCap = maxOf(baseStepSec, minStepForLabelWidth, (totalSeconds / 120).coerceAtLeast(1))
    val cleanSteps = intArrayOf(1, 2, 5, 10, 15, 30, 60, 120, 300, 600)
    val tickStepSec = cleanSteps.firstOrNull { it >= minStepForCap } ?: 600
    Box(
        modifier = Modifier
            .width(widthDp)
            .fillMaxHeight(),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val pxPerSec = dpPerSecond.dp.toPx()
            val tickColor = Color(0xFF475569)
            val minorStepSec = if (pxPerSec < 8f) tickStepSec else (tickStepSec / 5).coerceAtLeast(1)
            for (sec in 0..totalSeconds step minorStepSec) {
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
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.offset(x = (sec * dpPerSecond + 3f).dp, y = 2.dp),
            )
        }
        for (marker in beatMarkers) {
            val pinColor = when (marker.effect) {
                BeatEffectKind.FLASH -> Color(0xFFFACC15)
                BeatEffectKind.ZOOM_PUNCH, BeatEffectKind.ZOOM_PULSE -> Color(0xFF38BDF8)
                BeatEffectKind.GLITCH -> Color(0xFFF472B6)
                BeatEffectKind.SHAKE -> Color(0xFFFB923C)
                BeatEffectKind.NONE -> Color(0xFF94A3B8)
            }
            Box(
                modifier = Modifier
                    .offset(x = ((marker.timeMs / 1_000f) * dpPerSecond).dp - 24.dp, y = 0.dp)
                    .size(48.dp)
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
private fun TimelineLaneHeader(
    icon: ImageVector,
    laneColor: Color,
    laneHeight: Dp,
    contentDescription: String,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(laneHeight)
            .padding(vertical = 2.dp)
            .background(Color(0xFF111724)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = laneColor,
            modifier = Modifier.size(16.dp),
        )
    }
}

/**
 * Edge handle side for direct timeline clip trimming (P1-F).
 */
enum class TimelineTrimEdge {
    LEFT,
    RIGHT,
}

/**
 * Pure, unit-testable edge-trim math matching [VideoTrackEngine.trimClip] and
 * [OverlayTrackEngine.updateTiming] / [TextTrackEngine.updateTiming] bounds.
 */
object TimelineEdgeTrimMath {
    fun computeVideoTrim(
        clip: Clip,
        edge: TimelineTrimEdge,
        deltaTimelineMs: Long,
    ): Pair<Long, Long> {
        val sourceDurationMs = TimelineSanitizer.effectiveSourceDurationMs(clip)
        val currentStartMs = TimelineSanitizer.effectiveTrimStartMs(clip)
        val currentEndMs = TimelineSanitizer.effectiveTrimEndMs(clip)
        val speed = clip.playbackSpeed.takeIf { it.isFinite() && it > 0f } ?: 1f
        val deltaSourceMs = (deltaTimelineMs * speed).roundToLong()
        val minDur = TimelineSanitizer.MIN_CLIP_DURATION_MS
        return when (edge) {
            TimelineTrimEdge.LEFT -> {
                val maxStart = (currentEndMs - minDur).coerceAtLeast(0L)
                val nextStart = (currentStartMs + deltaSourceMs).coerceIn(0L, maxStart)
                nextStart to currentEndMs
            }
            TimelineTrimEdge.RIGHT -> {
                val minEnd = (currentStartMs + minDur).coerceAtMost(sourceDurationMs)
                val nextEnd = (currentEndMs + deltaSourceMs).coerceIn(minEnd, sourceDurationMs)
                currentStartMs to nextEnd
            }
        }
    }

    fun computeTimedTrim(
        startTimeMs: Long,
        durationMs: Long,
        maxEndMs: Long?,
        edge: TimelineTrimEdge,
        deltaTimelineMs: Long,
    ): Pair<Long, Long> {
        val safeStart = startTimeMs.coerceAtLeast(0L)
        val minDur = TimelineSanitizer.MIN_CLIP_DURATION_MS
        val safeDur = durationMs.coerceAtLeast(minDur)
        val endMs = safeStart + safeDur
        return when (edge) {
            TimelineTrimEdge.LEFT -> {
                val maxStart = (endMs - minDur).coerceAtLeast(0L)
                val nextStart = (safeStart + deltaTimelineMs).coerceIn(0L, maxStart)
                val nextDur = (endMs - nextStart).coerceAtLeast(minDur)
                nextStart to nextDur
            }
            TimelineTrimEdge.RIGHT -> {
                val maxDur = if (maxEndMs != null) {
                    (maxEndMs - safeStart).coerceAtLeast(minDur)
                } else {
                    Long.MAX_VALUE
                }
                val nextDur = (safeDur + deltaTimelineMs).coerceIn(minDur, maxDur)
                safeStart to nextDur
            }
        }
    }
}

@Composable
private fun TimelineTrackRow(
    laneColor: Color,
    laneHeight: Dp,
    halfViewportDp: Dp,
    contentWidth: Dp,
    clips: List<Clip>,
    selectedClipId: String?,
    dpPerSecond: Float,
    pxPerMs: Float,
    isFreeTimedLane: Boolean,
    maxTimedEndMs: Long?,
    emptyHint: String,
    onSelectClip: (String) -> Unit,
    onClearSelection: () -> Unit,
    onMoveTimedClip: ((clipId: String, newStartMs: Long, durationMs: Long) -> Unit)?,
    onReorderVideoClip: ((clipId: String, delta: Int) -> Unit)?,
    onResizeStillClip: ((clipId: String, newDurationMs: Long) -> Unit)? = null,
    onTrimVideoClip: ((clipId: String, newTrimStartMs: Long, newTrimEndMs: Long) -> Unit)? = null,
    allowTimedTrim: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    Row(
        modifier = Modifier
            .height(laneHeight)
            .padding(vertical = 2.dp)
            .background(Color(0xFF0D121D))
            .pointerInput(Unit) {
                detectTapGestures { onClearSelection() }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
            Spacer(modifier = Modifier.width(halfViewportDp))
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
                        color = Color(0xFF94A3B8),
                        modifier = Modifier.padding(start = 10.dp),
                    )
                } else {
                    for (clip in clips) {
                        key(clip.id) {
                        val baseStartMs = clip.startTimeMs.coerceAtLeast(0L)
                        val durMs = TimelineSanitizer.effectiveDurationMs(clip)
                        val isSelected = clip.id == selectedClipId
                        val canTrimVideo = !clip.isStillImage && !isFreeTimedLane && onTrimVideoClip != null
                        val canTrimTimed = isFreeTimedLane && allowTimedTrim && onMoveTimedClip != null
                        val showLeftTrimHandle = isSelected && (canTrimVideo || canTrimTimed)
                        val showRightTrimHandle = isSelected && (canTrimVideo || canTrimTimed || (clip.isStillImage && onResizeStillClip != null))
                        val minClipWidthDp = when {
                            showLeftTrimHandle && showRightTrimHandle -> 64.dp
                            showRightTrimHandle -> 44.dp
                            else -> 24.dp
                        }
                        val widthDp = ((durMs / 1_000f) * dpPerSecond).dp.coerceAtLeast(minClipWidthDp)
                        val label = clip.textContent.takeIf { it.isNotBlank() }
                            ?: clip.displayName.takeIf { it.isNotBlank() }
                            ?: clip.mediaUri.substringAfterLast('/').ifBlank { "Clip" }

                        var isDragging by remember(clip.id) { mutableStateOf(false) }
                        var dragDeltaPx by remember(clip.id) { mutableFloatStateOf(0f) }
                        var isResizingStill by remember(clip.id) { mutableStateOf(false) }
                        var resizeDeltaPx by remember(clip.id) { mutableFloatStateOf(0f) }
                        var activeTrimEdge by remember(clip.id) { mutableStateOf<TimelineTrimEdge?>(null) }
                        var trimDeltaPx by remember(clip.id) { mutableFloatStateOf(0f) }

                        val latestClip by rememberUpdatedState(clip)
                        val latestBaseStartMs by rememberUpdatedState(baseStartMs)
                        val latestDurMs by rememberUpdatedState(durMs)
                        val latestPxPerMs by rememberUpdatedState(pxPerMs)
                        val latestMaxTimedEndMs by rememberUpdatedState(maxTimedEndMs)
                        val latestMoveTimed by rememberUpdatedState(onMoveTimedClip)
                        val latestReorderVideo by rememberUpdatedState(onReorderVideoClip)
                        val latestResizeStill by rememberUpdatedState(onResizeStillClip)
                        val latestTrimVideo by rememberUpdatedState(onTrimVideoClip)
                        val isTrimmingEdge = activeTrimEdge != null
                        val latestIsResizingStill by rememberUpdatedState(isResizingStill || isTrimmingEdge)

                        val previewStillDurMs = if (isResizingStill) {
                            (durMs + (resizeDeltaPx / pxPerMs).toLong()).coerceIn(
                                TimelineSanitizer.MIN_CLIP_DURATION_MS,
                                TimelineSanitizer.MAX_STILL_IMAGE_DURATION_MS,
                            )
                        } else {
                            durMs
                        }
                        val trimDeltaTimelineMs = if (isTrimmingEdge) (trimDeltaPx / pxPerMs).toLong() else 0L
                        val previewTrimDurMs = when {
                            !isTrimmingEdge -> durMs
                            canTrimVideo -> {
                                val (ns, ne) = TimelineEdgeTrimMath.computeVideoTrim(
                                    clip = clip,
                                    edge = activeTrimEdge ?: TimelineTrimEdge.RIGHT,
                                    deltaTimelineMs = trimDeltaTimelineMs,
                                )
                                val speed = clip.playbackSpeed.takeIf { it.isFinite() && it > 0f } ?: 1f
                                ((ne - ns) / speed).roundToLong().coerceAtLeast(TimelineSanitizer.MIN_CLIP_DURATION_MS)
                            }
                            canTrimTimed -> {
                                val (_, nd) = TimelineEdgeTrimMath.computeTimedTrim(
                                    startTimeMs = baseStartMs,
                                    durationMs = durMs,
                                    maxEndMs = maxTimedEndMs,
                                    edge = activeTrimEdge ?: TimelineTrimEdge.RIGHT,
                                    deltaTimelineMs = trimDeltaTimelineMs,
                                )
                                nd
                            }
                            else -> durMs
                        }
                        val previewTrimLeftShiftMs = if (activeTrimEdge == TimelineTrimEdge.LEFT) {
                            (durMs - previewTrimDurMs).coerceAtLeast(-baseStartMs)
                        } else {
                            0L
                        }
                        val effectiveWidthDp = when {
                            isResizingStill -> ((previewStillDurMs / 1_000f) * dpPerSecond).dp.coerceAtLeast(minClipWidthDp)
                            isTrimmingEdge -> ((previewTrimDurMs / 1_000f) * dpPerSecond).dp.coerceAtLeast(minClipWidthDp)
                            else -> widthDp
                        }
                        val maxAllowedStartMs = if (isFreeTimedLane && maxTimedEndMs != null) {
                            (maxTimedEndMs - durMs).coerceAtLeast(0L)
                        } else {
                            Long.MAX_VALUE
                        }

                        val previewStartMs = if (isDragging && isFreeTimedLane) {
                            (baseStartMs + (dragDeltaPx / pxPerMs).toLong()).coerceIn(0L, maxAllowedStartMs)
                        } else {
                            baseStartMs
                        }
                        val visualOffsetDp = if (isDragging) {
                            if (isFreeTimedLane) {
                                ((previewStartMs / 1_000f) * dpPerSecond).dp
                            } else {
                                val baseDp = ((baseStartMs / 1_000f) * dpPerSecond).dp
                                val deltaDp = with(density) { dragDeltaPx.toDp() }
                                (baseDp + deltaDp).coerceAtLeast(0.dp)
                            }
                        } else if (activeTrimEdge == TimelineTrimEdge.LEFT) {
                            (((baseStartMs + previewTrimLeftShiftMs).coerceAtLeast(0L) / 1_000f) * dpPerSecond).dp
                        } else {
                            ((baseStartMs / 1_000f) * dpPerSecond).dp
                        }

                        Box(
                            modifier = Modifier
                                .zIndex(if (isDragging || isResizingStill || isTrimmingEdge) 10f else if (isSelected) 2f else 0f)
                                .offset(x = visualOffsetDp)
                                .width(effectiveWidthDp)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    when {
                                        isDragging -> laneColor.copy(alpha = 0.55f)
                                        isSelected -> laneColor.copy(alpha = 0.34f)
                                        else -> laneColor.copy(alpha = 0.18f)
                                    },
                                )
                                .border(
                                    width = if (isDragging || isSelected) 2.dp else 1.dp,
                                    color = if (isDragging) Color(0xFFFACC15) else if (isSelected) Color.White else laneColor.copy(alpha = 0.65f),
                                    shape = RoundedCornerShape(6.dp),
                                )
                                .clickable { onSelectClip(clip.id) }
                                .pointerInput(clip.id, isFreeTimedLane) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            if (latestIsResizingStill) return@detectDragGesturesAfterLongPress
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            isDragging = true
                                            dragDeltaPx = 0f
                                        },
                                        onDrag = { change, dragAmount ->
                                            if (!isDragging || latestIsResizingStill) return@detectDragGesturesAfterLongPress
                                            change.consume()
                                            val basePx = latestBaseStartMs.toFloat() * latestPxPerMs
                                            val nextDelta = dragDeltaPx + dragAmount.x
                                            if (isFreeTimedLane) {
                                                val minDelta = -basePx
                                                val maxEnd = latestMaxTimedEndMs
                                                val maxDelta = if (maxEnd != null) {
                                                    val maxStartPx = (maxEnd - latestDurMs).coerceAtLeast(0L).toFloat() * latestPxPerMs
                                                    (maxStartPx - basePx).coerceAtLeast(minDelta)
                                                } else {
                                                    Float.MAX_VALUE
                                                }
                                                dragDeltaPx = nextDelta.coerceIn(minDelta, maxDelta)
                                            } else {
                                                dragDeltaPx = nextDelta.coerceAtLeast(-basePx)
                                            }
                                        },
                                        onDragEnd = {
                                            if (!isDragging) return@detectDragGesturesAfterLongPress
                                            val totalPx = dragDeltaPx
                                            isDragging = false
                                            dragDeltaPx = 0f
                                            if (isFreeTimedLane) {
                                                val deltaMs = (totalPx / latestPxPerMs).toLong()
                                                val maxEnd = latestMaxTimedEndMs
                                                val maxStart = if (maxEnd != null) {
                                                    (maxEnd - latestDurMs).coerceAtLeast(0L)
                                                } else {
                                                    Long.MAX_VALUE
                                                }
                                                val newStartMs = (latestBaseStartMs + deltaMs).coerceIn(0L, maxStart)
                                                if (newStartMs != latestBaseStartMs) {
                                                    latestMoveTimed?.invoke(clip.id, newStartMs, latestDurMs)
                                                }
                                            } else {
                                                val maxThresholdPx = with(density) { 64.dp.toPx() }
                                                val thresholdPx = (size.width * 0.35f).coerceIn(24f, maxThresholdPx)
                                                if (totalPx <= -thresholdPx) {
                                                    latestReorderVideo?.invoke(clip.id, -1)
                                                } else if (totalPx >= thresholdPx) {
                                                    latestReorderVideo?.invoke(clip.id, 1)
                                                }
                                            }
                                        },
                                        onDragCancel = {
                                            isDragging = false
                                            dragDeltaPx = 0f
                                        },
                                    )
                                },
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = if (showLeftTrimHandle) 22.dp else 6.dp,
                                        end = if (showRightTrimHandle) 22.dp else 6.dp,
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (clip.isStillImage) {
                                    Icon(
                                        imageVector = Icons.Rounded.Image,
                                        contentDescription = "Photo clip",
                                        tint = Color(0xFF7DD3FC),
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                                Text(
                                    text = when {
                                        isTrimmingEdge -> TimeFormat.standard(previewTrimDurMs)
                                        isResizingStill -> TimeFormat.standard(previewStillDurMs)
                                        isDragging && isFreeTimedLane -> TimeFormat.standard(previewStartMs)
                                        else -> label
                                    },
                                    style = if (isTrimmingEdge || isResizingStill || (isDragging && isFreeTimedLane)) MediaProTimecodeStyle else MaterialTheme.typography.labelSmall,
                                    color = if (isDragging || isResizingStill || isTrimmingEdge) Color(0xFFFEF08A) else Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (clip.chromaKey.enabled || clip.visualEffects?.rainGlass?.enabled == true || clip.visualEffects?.hasGlow == true) {
                                    Icon(
                                        imageVector = Icons.Rounded.AutoAwesome,
                                        contentDescription = "FX active",
                                        tint = Color(0xFFFACC15),
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                            }
                            if (showLeftTrimHandle) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterStart)
                                        .width(22.dp)
                                        .fillMaxHeight()
                                        .background(
                                            Color(0xFFFACC15).copy(alpha = 0.90f),
                                            RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp),
                                        )
                                        .pointerInput(clip.id, TimelineTrimEdge.LEFT) {
                                            detectHorizontalDragGestures(
                                                onDragStart = {
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    activeTrimEdge = TimelineTrimEdge.LEFT
                                                    trimDeltaPx = 0f
                                                },
                                                onHorizontalDrag = { change, dragAmount ->
                                                    change.consume()
                                                    trimDeltaPx += dragAmount
                                                },
                                                onDragEnd = {
                                                    val deltaMs = (trimDeltaPx / latestPxPerMs).toLong()
                                                    activeTrimEdge = null
                                                    trimDeltaPx = 0f
                                                    if (canTrimVideo) {
                                                        val (ns, ne) = TimelineEdgeTrimMath.computeVideoTrim(
                                                            clip = latestClip,
                                                            edge = TimelineTrimEdge.LEFT,
                                                            deltaTimelineMs = deltaMs,
                                                        )
                                                        latestTrimVideo?.invoke(latestClip.id, ns, ne)
                                                    } else if (canTrimTimed) {
                                                        val (ns, nd) = TimelineEdgeTrimMath.computeTimedTrim(
                                                            startTimeMs = latestBaseStartMs,
                                                            durationMs = latestDurMs,
                                                            maxEndMs = latestMaxTimedEndMs,
                                                            edge = TimelineTrimEdge.LEFT,
                                                            deltaTimelineMs = deltaMs,
                                                        )
                                                        latestMoveTimed?.invoke(latestClip.id, ns, nd)
                                                    }
                                                },
                                                onDragCancel = {
                                                    activeTrimEdge = null
                                                    trimDeltaPx = 0f
                                                },
                                            )
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(3.dp)
                                            .height(14.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(Color(0xFF0A0E16)),
                                    )
                                }
                            }
                            if (showRightTrimHandle && !(clip.isStillImage && onResizeStillClip != null)) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .width(22.dp)
                                        .fillMaxHeight()
                                        .background(
                                            Color(0xFFFACC15).copy(alpha = 0.90f),
                                            RoundedCornerShape(topEnd = 6.dp, bottomEnd = 6.dp),
                                        )
                                        .pointerInput(clip.id, TimelineTrimEdge.RIGHT) {
                                            detectHorizontalDragGestures(
                                                onDragStart = {
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    activeTrimEdge = TimelineTrimEdge.RIGHT
                                                    trimDeltaPx = 0f
                                                },
                                                onHorizontalDrag = { change, dragAmount ->
                                                    change.consume()
                                                    trimDeltaPx += dragAmount
                                                },
                                                onDragEnd = {
                                                    val deltaMs = (trimDeltaPx / latestPxPerMs).toLong()
                                                    activeTrimEdge = null
                                                    trimDeltaPx = 0f
                                                    if (canTrimVideo) {
                                                        val (ns, ne) = TimelineEdgeTrimMath.computeVideoTrim(
                                                            clip = latestClip,
                                                            edge = TimelineTrimEdge.RIGHT,
                                                            deltaTimelineMs = deltaMs,
                                                        )
                                                        latestTrimVideo?.invoke(latestClip.id, ns, ne)
                                                    } else if (canTrimTimed) {
                                                        val (ns, nd) = TimelineEdgeTrimMath.computeTimedTrim(
                                                            startTimeMs = latestBaseStartMs,
                                                            durationMs = latestDurMs,
                                                            maxEndMs = latestMaxTimedEndMs,
                                                            edge = TimelineTrimEdge.RIGHT,
                                                            deltaTimelineMs = deltaMs,
                                                        )
                                                        latestMoveTimed?.invoke(latestClip.id, ns, nd)
                                                    }
                                                },
                                                onDragCancel = {
                                                    activeTrimEdge = null
                                                    trimDeltaPx = 0f
                                                },
                                            )
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(3.dp)
                                            .height(14.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(Color(0xFF0A0E16)),
                                    )
                                }
                            }
                            if (isSelected && clip.isStillImage && onResizeStillClip != null) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .width(28.dp)
                                        .fillMaxHeight()
                                        .background(Color(0xFF38BDF8).copy(alpha = 0.85f))
                                        .pointerInput(clip.id) {
                                            detectHorizontalDragGestures(
                                                onDragStart = {
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    isResizingStill = true
                                                    resizeDeltaPx = 0f
                                                },
                                                onHorizontalDrag = { change, dragAmount ->
                                                    change.consume()
                                                    resizeDeltaPx += dragAmount
                                                },
                                                onDragEnd = {
                                                    val deltaMs = (resizeDeltaPx / latestPxPerMs).toLong()
                                                    val targetMs = (latestDurMs + deltaMs).coerceIn(
                                                        TimelineSanitizer.MIN_CLIP_DURATION_MS,
                                                        TimelineSanitizer.MAX_STILL_IMAGE_DURATION_MS,
                                                    )
                                                    isResizingStill = false
                                                    resizeDeltaPx = 0f
                                                    if (targetMs != latestDurMs) {
                                                        latestResizeStill?.invoke(clip.id, targetMs)
                                                    }
                                                },
                                                onDragCancel = {
                                                    isResizingStill = false
                                                    resizeDeltaPx = 0f
                                                },
                                            )
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(3.dp)
                                            .height(16.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(Color(0xFF0F172A)),
                                    )
                                }
                            }
                        }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.width(halfViewportDp))
    }
}
