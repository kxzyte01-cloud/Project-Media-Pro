package com.projectmediapro.app.editor

import androidx.compose.ui.zIndex
import androidx.compose.runtime.key
import androidx.compose.foundation.border
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FirstPage
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LastPage
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Newspaper
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Title
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.projectmediapro.app.R
import com.projectmediapro.core.designsystem.theme.MediaProTimecodeLargeStyle
import com.projectmediapro.core.designsystem.theme.MediaProTimecodeStyle
import com.projectmediapro.core.designsystem.theme.MediaProMotionDuration
import com.projectmediapro.core.designsystem.theme.MediaProMotionSpecs
import com.projectmediapro.core.designsystem.theme.rememberPopInScale
import com.projectmediapro.core.model.TimeFormat
import com.projectmediapro.core.model.TrackType

/**
 * Pure, unit-testable selection toolbar policy (P1-E):
 * implements the CapCut-style quick action row with a "More" toggle so primary actions
 * stay 1 tap away while preserving every existing & RUN-1 action.
 */
enum class ToolbarSelectionKind {
    NONE,
    VIDEO,
    VIDEO_STILL,
    AUDIO,
    OVERLAY,
    TEXT,
    CAPTIONS,
    NEWS,
}

object EditorToolbarPolicy {
    fun primaryActionIds(kind: ToolbarSelectionKind): List<String> = when (kind) {
        ToolbarSelectionKind.NONE -> listOf(
            "add_video", "add_audio", "add_overlay", "add_text", "add_shape", "add_draw",
            "beats", "captions", "news", "voiceover", "canvas",
        )
        ToolbarSelectionKind.VIDEO -> listOf(
            "clear_sel", "split", "speed", "animate", "mask", "effects", "more", "delete",
        )
        ToolbarSelectionKind.VIDEO_STILL -> listOf(
            "clear_sel", "duration", "animate", "mask", "effects", "more", "delete",
        )
        ToolbarSelectionKind.AUDIO -> listOf(
            "clear_sel", "split_audio", "audition", "volume", "mute_audio", "speed", "from_here", "till_here", "delete",
        )
        ToolbarSelectionKind.OVERLAY -> listOf(
            "clear_sel", "ov_pos", "animate", "mask", "ov_dup", "ov_reset", "more", "delete",
        )
        ToolbarSelectionKind.TEXT -> listOf(
            "clear_sel", "edit_text", "txt_pos", "animate", "txt_dup", "txt_reset", "more", "delete",
        )
        ToolbarSelectionKind.CAPTIONS -> listOf(
            "clear_sel", "edit_captions", "reset_xform", "delete_captions",
        )
        ToolbarSelectionKind.NEWS -> listOf(
            "clear_sel", "edit_news", "reset_xform", "delete_news",
        )
    }

    fun hasMoreMenu(kind: ToolbarSelectionKind): Boolean =
        kind == ToolbarSelectionKind.VIDEO ||
            kind == ToolbarSelectionKind.VIDEO_STILL ||
            kind == ToolbarSelectionKind.OVERLAY ||
            kind == ToolbarSelectionKind.TEXT
}

private enum class VideoToolCategory(val label: String) {
    CUT("Cut"),
    FX("FX"),
    FRAME("Frame"),
    AUDIO("Audio"),
    STUDIO("Studio"),
}

private data class ToolbarActionItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val tint: Color? = null,
    val onClick: () -> Unit,
)

/**
 * Contextual bottom action strip for the editor.
 *
 * - Reads `playheadProvider()` inside click lambdas so 60 Hz playback never recomposes the toolbar.
 * - Includes a leading `"Done"` chip whenever a clip is selected so `+ Video / + Audio / + Overlay /
 *   + Text / Voiceover / Canvas` are always 1 tap away.
 * - Wires `"From Here"` to [EditorEvent.TrimLeftToPlayhead] and `"Till Here"` to
 *   [EditorEvent.TrimRightToPlayhead] across all track types.
 * - Gates `Chroma Key` and `Speed` on `OVERLAY` tracks to video PiP clips (`isVideo == true`).
 */
@Composable
fun EditorBottomToolbar(
    loaded: EditorUiState.Loaded,
    playheadProvider: () -> Long,
    onEvent: (EditorEvent) -> Unit,
    onPickVideo: () -> Unit,
    onPickAudio: () -> Unit,
    onPickOverlay: () -> Unit,
    onReplaceClip: () -> Unit,
) {
    val selected = loaded.selectedLocation()
    val isVideoSelected = selected?.trackType == TrackType.VIDEO
    val isStillVideoClip = isVideoSelected && selected?.clip?.isStillImage == true
    val videoCategories = remember(isStillVideoClip) {
        if (isStillVideoClip) {
            listOf(VideoToolCategory.CUT, VideoToolCategory.FX, VideoToolCategory.FRAME, VideoToolCategory.STUDIO)
        } else {
            VideoToolCategory.entries
        }
    }
    var activeCategory by remember(selected?.clip?.id) { mutableStateOf(VideoToolCategory.CUT) }
    var showMoreTools by remember(selected?.clip?.id) { mutableStateOf(false) }
    val resolvedCategory = if (activeCategory in videoCategories) activeCategory else VideoToolCategory.CUT

    val actions = remember(
        selected?.clip?.id,
        selected?.clip?.isVideo,
        selected?.clip?.isMorphShape,
        selected?.clip?.isBrushStroke,
        selected?.clip?.isStillImage,
        selected?.clip?.muted,
        selected?.trackType,
        loaded.selectedNewsOverlayId,
        loaded.isCaptionsSelected,
        resolvedCategory,
        showMoreTools,
        loaded.isBusy,
    ) {
        buildList {
            if (selected == null && loaded.isCaptionsSelected) {
                add(ToolbarActionItem("clear_sel", "Done", Icons.Rounded.Close, Color(0xFFCBD5E1)) { onEvent(EditorEvent.ClearSelection) })
                add(ToolbarActionItem("edit_captions", "Edit", Icons.Rounded.Subtitles, Color(0xFFF472B6)) { onEvent(EditorEvent.OpenCaptions) })
                add(ToolbarActionItem("reset_xform", "Reset", Icons.Rounded.Refresh) { onEvent(EditorEvent.ResetSelectedTransform) })
                add(ToolbarActionItem("delete_captions", "Delete", Icons.Rounded.Delete, Color(0xFFFB7185)) { onEvent(EditorEvent.ClearCaptions) })
            } else if (selected == null && loaded.selectedNewsOverlayId != null) {
                val newsId = loaded.selectedNewsOverlayId
                add(ToolbarActionItem("clear_sel", "Done", Icons.Rounded.Close, Color(0xFFCBD5E1)) { onEvent(EditorEvent.ClearSelection) })
                add(ToolbarActionItem("edit_news", "Edit", Icons.Rounded.Newspaper, Color(0xFFEF4444)) { onEvent(EditorEvent.OpenNewsStudio) })
                add(ToolbarActionItem("reset_xform", "Reset", Icons.Rounded.Refresh) { onEvent(EditorEvent.ResetSelectedTransform) })
                add(ToolbarActionItem("delete_news", "Delete", Icons.Rounded.Delete, Color(0xFFFB7185)) { onEvent(EditorEvent.RemoveNewsOverlay(newsId)) })
            } else if (selected == null) {
                add(ToolbarActionItem("add_video", "+ Media", Icons.Rounded.Videocam, Color(0xFF38BDF8), onPickVideo))
                add(ToolbarActionItem("add_audio", "+ Audio", Icons.Rounded.MusicNote, Color(0xFF34D399), onPickAudio))
                add(ToolbarActionItem("add_overlay", "+ Overlay", Icons.Rounded.AddPhotoAlternate, Color(0xFF818CF8), onPickOverlay))
                add(ToolbarActionItem("add_text", "+ Text", Icons.Rounded.Title, Color(0xFFFACC15)) { onEvent(EditorEvent.OpenAddText) })
                add(ToolbarActionItem("add_shape", "+ Shape", Icons.Rounded.Category, Color(0xFFF472B6)) { onEvent(EditorEvent.OpenAddMorphShape) })
                add(ToolbarActionItem("add_draw", "+ Draw", Icons.Rounded.Edit, Color(0xFF38BDF8)) { onEvent(EditorEvent.OpenAddBrushStroke) })
                add(ToolbarActionItem("beats", "Beats", Icons.Rounded.GraphicEq, Color(0xFFFACC15)) { onEvent(EditorEvent.OpenBeats) })
                add(ToolbarActionItem("captions", "Captions", Icons.Rounded.Subtitles, Color(0xFFF472B6)) { onEvent(EditorEvent.OpenCaptions) })
                add(ToolbarActionItem("news", "News", Icons.Rounded.Newspaper, Color(0xFFEF4444)) { onEvent(EditorEvent.OpenNewsStudio) })
                add(ToolbarActionItem("voiceover", "Voiceover", Icons.Rounded.Mic, Color(0xFF34D399)) { onEvent(EditorEvent.OpenVoiceover) })
                add(ToolbarActionItem("canvas", "Canvas", Icons.Rounded.AspectRatio) { onEvent(EditorEvent.OpenCanvas) })
            } else if (selected.trackType == TrackType.VIDEO && !showMoreTools) {
                add(ToolbarActionItem("clear_sel", "Done", Icons.Rounded.Close, Color(0xFFCBD5E1)) { onEvent(EditorEvent.ClearSelection) })
                if (isStillVideoClip) {
                    add(ToolbarActionItem("duration", "Duration", Icons.Rounded.Schedule, Color(0xFF38BDF8)) { onEvent(EditorEvent.OpenTrim) })
                } else {
                    add(ToolbarActionItem("split", "Split", Icons.Rounded.ContentCut, Color(0xFF38BDF8)) { onEvent(EditorEvent.SplitAtPlayhead(playheadProvider())) })
                    add(ToolbarActionItem("speed", "Speed", Icons.Rounded.Speed) { onEvent(EditorEvent.OpenSpeed) })
                }
                add(ToolbarActionItem("animate", "Animate", Icons.Rounded.AutoAwesome, Color(0xFFA78BFA)) { onEvent(EditorEvent.OpenClipAnimation) })
                add(ToolbarActionItem("mask", "Mask", Icons.Rounded.CropFree, Color(0xFF38BDF8)) { onEvent(EditorEvent.OpenClipMask) })
                add(ToolbarActionItem("effects", "Effects", Icons.Rounded.AutoFixHigh, Color(0xFF818CF8)) { onEvent(EditorEvent.OpenClipEffects) })
                add(ToolbarActionItem("more", "More", Icons.Rounded.MoreHoriz, Color(0xFFCBD5E1)) { showMoreTools = true })
                add(
                    ToolbarActionItem("delete", "Delete", Icons.Rounded.Delete, Color(0xFFFB7185)) {
                        onEvent(EditorEvent.RequestRemoveClip(selected.clip.id))
                    },
                )
            } else if (selected.trackType == TrackType.VIDEO) {
                when (resolvedCategory) {
                    VideoToolCategory.CUT -> {
                        if (isStillVideoClip) {
                            add(ToolbarActionItem("duration", "Duration", Icons.Rounded.Schedule, Color(0xFF38BDF8)) { onEvent(EditorEvent.OpenTrim) })
                            add(ToolbarActionItem("copy", "Copy", Icons.Rounded.ContentCopy, Color(0xFF38BDF8)) { onEvent(EditorEvent.DuplicateSelected) })
                        } else {
                            add(ToolbarActionItem("split", "Split", Icons.Rounded.ContentCut, Color(0xFF38BDF8)) { onEvent(EditorEvent.SplitAtPlayhead(playheadProvider())) })
                            add(ToolbarActionItem("trim", "Trim", Icons.Rounded.Tune) { onEvent(EditorEvent.OpenTrim) })
                            add(ToolbarActionItem("from_here", "From Here", Icons.Rounded.FirstPage, Color(0xFF38BDF8)) { onEvent(EditorEvent.TrimLeftToPlayhead(playheadProvider())) })
                            add(ToolbarActionItem("till_here", "Till Here", Icons.Rounded.LastPage, Color(0xFF38BDF8)) { onEvent(EditorEvent.TrimRightToPlayhead(playheadProvider())) })
                            add(ToolbarActionItem("copy", "Copy", Icons.Rounded.ContentCopy, Color(0xFF38BDF8)) { onEvent(EditorEvent.DuplicateSelected) })
                            add(ToolbarActionItem("copy_from", "Copy From", Icons.Rounded.ContentCopy) { onEvent(EditorEvent.CopyFromHere(playheadProvider())) })
                            add(ToolbarActionItem("copy_till", "Copy Till", Icons.Rounded.ContentCopy) { onEvent(EditorEvent.CopyTillHere(playheadProvider())) })
                            add(ToolbarActionItem("silence", "Silence Cut", Icons.Rounded.GraphicEq) { onEvent(EditorEvent.OpenSilenceCut) })
                        }
                        add(
                            ToolbarActionItem("delete", "Delete", Icons.Rounded.Delete, Color(0xFFFB7185)) {
                                onEvent(EditorEvent.RequestRemoveClip(selected.clip.id))
                            },
                        )
                    }
                    VideoToolCategory.FX -> {
                        add(ToolbarActionItem("effects", "Effects", Icons.Rounded.AutoFixHigh, Color(0xFF818CF8)) { onEvent(EditorEvent.OpenClipEffects) })
                        add(ToolbarActionItem("animate", "Animate", Icons.Rounded.AutoAwesome, Color(0xFFA78BFA)) { onEvent(EditorEvent.OpenClipAnimation) })
                        add(ToolbarActionItem("mask", "Mask", Icons.Rounded.CropFree, Color(0xFF38BDF8)) { onEvent(EditorEvent.OpenClipMask) })
                        if (!isStillVideoClip) {
                            add(ToolbarActionItem("speed", "Speed", Icons.Rounded.Speed) { onEvent(EditorEvent.OpenSpeed) })
                            add(ToolbarActionItem("freeze", "Freeze", Icons.Rounded.AcUnit) { onEvent(EditorEvent.OpenFreezeFrame) })
                        }
                    }
                    VideoToolCategory.FRAME -> {
                        add(ToolbarActionItem("transform", "Transform", Icons.Rounded.Transform) { onEvent(EditorEvent.OpenTransform) })
                        add(ToolbarActionItem("crop", "Crop", Icons.Rounded.Crop) { onEvent(EditorEvent.OpenCrop) })
                        add(ToolbarActionItem("earlier", "Earlier", Icons.AutoMirrored.Rounded.ArrowBack) { onEvent(EditorEvent.MoveSelected(-1)) })
                        add(ToolbarActionItem("later", "Later", Icons.AutoMirrored.Rounded.ArrowForward) { onEvent(EditorEvent.MoveSelected(1)) })
                        add(ToolbarActionItem("replace", "Replace", Icons.Rounded.SwapHoriz, onClick = onReplaceClip))
                        add(ToolbarActionItem("snapshot", "Snapshot", Icons.Rounded.CameraAlt) { onEvent(EditorEvent.SaveFrameSnapshot(playheadProvider())) })
                    }
                    VideoToolCategory.AUDIO -> {
                        add(ToolbarActionItem("volume", "Audio", Icons.AutoMirrored.Rounded.VolumeUp, Color(0xFF34D399)) { onEvent(EditorEvent.OpenVolume) })
                        add(
                            ToolbarActionItem(
                                id = "mute",
                                label = if (selected.clip.muted) "Unmute" else "Mute",
                                icon = if (selected.clip.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                            ) { onEvent(EditorEvent.ToggleSelectedMute) },
                        )
                        add(ToolbarActionItem("extract_audio", "Extract", Icons.Rounded.AudioFile, Color(0xFF34D399)) { onEvent(EditorEvent.ExtractAudioFromSelected) })
                        add(ToolbarActionItem("beats", "Beats", Icons.Rounded.GraphicEq, Color(0xFFFACC15)) { onEvent(EditorEvent.OpenBeats) })
                    }
                    VideoToolCategory.STUDIO -> {
                        add(ToolbarActionItem("captions", "Captions", Icons.Rounded.Subtitles, Color(0xFFF472B6)) { onEvent(EditorEvent.OpenCaptions) })
                        add(ToolbarActionItem("news", "News", Icons.Rounded.Newspaper, Color(0xFFEF4444)) { onEvent(EditorEvent.OpenNewsStudio) })
                        add(ToolbarActionItem("beats_studio", "Beats", Icons.Rounded.GraphicEq, Color(0xFFFACC15)) { onEvent(EditorEvent.OpenBeats) })
                    }
                }
            } else {
                add(
                    ToolbarActionItem("clear_sel", "Done", Icons.Rounded.Close, Color(0xFFCBD5E1)) {
                        onEvent(EditorEvent.ClearSelection)
                    },
                )
                if (selected.trackType == TrackType.AUDIO) {
                    add(ToolbarActionItem("split_audio", "Split", Icons.Rounded.ContentCut) { onEvent(EditorEvent.SplitSelectedAudioAtPlayhead(playheadProvider())) })
                    add(ToolbarActionItem("audition", "Audition", Icons.Rounded.Headphones, Color(0xFF34D399)) { onEvent(EditorEvent.AuditionSelectedAudioClip) })
                    add(ToolbarActionItem("volume", "Audio Mix", Icons.AutoMirrored.Rounded.VolumeUp, Color(0xFF34D399)) { onEvent(EditorEvent.OpenVolume) })
                    add(
                        ToolbarActionItem(
                            id = "mute_audio",
                            label = if (selected.clip.muted) "Unmute" else "Mute",
                            icon = if (selected.clip.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        ) { onEvent(EditorEvent.ToggleSelectedMute) },
                    )
                    add(ToolbarActionItem("speed", "Speed", Icons.Rounded.Speed) { onEvent(EditorEvent.OpenSpeed) })
                    add(ToolbarActionItem("from_here", "From Here", Icons.Rounded.FirstPage, Color(0xFF38BDF8)) { onEvent(EditorEvent.TrimLeftToPlayhead(playheadProvider())) })
                    add(ToolbarActionItem("till_here", "Till Here", Icons.Rounded.LastPage, Color(0xFF38BDF8)) { onEvent(EditorEvent.TrimRightToPlayhead(playheadProvider())) })
                } else if (selected.trackType == TrackType.OVERLAY) {
                    if (selected.clip.isMorphShape) {
                        add(ToolbarActionItem("edit_shape", "Edit Shape", Icons.Rounded.Category, Color(0xFFF472B6)) { onEvent(EditorEvent.OpenEditMorphShape) })
                    }
                    if (selected.clip.isBrushStroke) {
                        add(ToolbarActionItem("edit_draw", "Edit Draw", Icons.Rounded.Edit, Color(0xFF38BDF8)) { onEvent(EditorEvent.OpenEditBrushStroke) })
                    }
                    add(ToolbarActionItem("ov_pos", "Position", Icons.Rounded.Tune) { onEvent(EditorEvent.OpenOverlayPosition) })
                    add(ToolbarActionItem("animate", "Animate", Icons.Rounded.AutoAwesome, Color(0xFFA78BFA)) { onEvent(EditorEvent.OpenClipAnimation) })
                    add(ToolbarActionItem("mask", "Mask", Icons.Rounded.CropFree, Color(0xFF38BDF8)) { onEvent(EditorEvent.OpenClipMask) })
                    add(ToolbarActionItem("ov_dup", "Duplicate", Icons.Rounded.ContentCopy, Color(0xFF38BDF8)) { onEvent(EditorEvent.DuplicateSelected) })
                    add(ToolbarActionItem("ov_reset", "Reset", Icons.Rounded.Refresh) { onEvent(EditorEvent.ResetSelectedTransform) })
                    if (showMoreTools) {
                        if (selected.clip.isVideo) {
                            add(ToolbarActionItem("chroma", "Chroma Key", Icons.Rounded.Key, Color(0xFF34D399)) { onEvent(EditorEvent.OpenChromaKey) })
                            add(ToolbarActionItem("speed", "Speed", Icons.Rounded.Speed) { onEvent(EditorEvent.OpenSpeed) })
                        }
                        add(ToolbarActionItem("ov_timing", "Timing", Icons.Rounded.Schedule) { onEvent(EditorEvent.OpenOverlayTiming) })
                        add(ToolbarActionItem("keyframes", "Keyframes", Icons.Rounded.AutoFixHigh) { onEvent(EditorEvent.OpenKeyframes) })
                        add(ToolbarActionItem("from_here", "From Here", Icons.Rounded.FirstPage, Color(0xFF38BDF8)) { onEvent(EditorEvent.TrimLeftToPlayhead(playheadProvider())) })
                        add(ToolbarActionItem("till_here", "Till Here", Icons.Rounded.LastPage, Color(0xFF38BDF8)) { onEvent(EditorEvent.TrimRightToPlayhead(playheadProvider())) })
                        add(ToolbarActionItem("less", "Less", Icons.Rounded.Close, Color(0xFFCBD5E1)) { showMoreTools = false })
                    } else {
                        add(ToolbarActionItem("more", "More", Icons.Rounded.MoreHoriz, Color(0xFFCBD5E1)) { showMoreTools = true })
                    }
                } else if (selected.trackType == TrackType.TEXT) {
                    add(ToolbarActionItem("edit_text", "Edit Text", Icons.Rounded.Title, Color(0xFFFACC15)) { onEvent(EditorEvent.OpenEditText) })
                    add(ToolbarActionItem("txt_pos", "Position", Icons.Rounded.Tune) { onEvent(EditorEvent.OpenTextPosition) })
                    add(ToolbarActionItem("animate", "Animate", Icons.Rounded.AutoAwesome, Color(0xFFA78BFA)) { onEvent(EditorEvent.OpenClipAnimation) })
                    add(ToolbarActionItem("txt_dup", "Duplicate", Icons.Rounded.ContentCopy, Color(0xFF38BDF8)) { onEvent(EditorEvent.DuplicateSelected) })
                    add(ToolbarActionItem("txt_reset", "Reset", Icons.Rounded.Refresh) { onEvent(EditorEvent.ResetSelectedTransform) })
                    if (showMoreTools) {
                        add(ToolbarActionItem("txt_timing", "Timing", Icons.Rounded.Schedule) { onEvent(EditorEvent.OpenTextTiming) })
                        add(ToolbarActionItem("keyframes", "Keyframes", Icons.Rounded.AutoFixHigh) { onEvent(EditorEvent.OpenKeyframes) })
                        add(ToolbarActionItem("from_here", "From Here", Icons.Rounded.FirstPage, Color(0xFF38BDF8)) { onEvent(EditorEvent.TrimLeftToPlayhead(playheadProvider())) })
                        add(ToolbarActionItem("till_here", "Till Here", Icons.Rounded.LastPage, Color(0xFF38BDF8)) { onEvent(EditorEvent.TrimRightToPlayhead(playheadProvider())) })
                        add(ToolbarActionItem("less", "Less", Icons.Rounded.Close, Color(0xFFCBD5E1)) { showMoreTools = false })
                    } else {
                        add(ToolbarActionItem("more", "More", Icons.Rounded.MoreHoriz, Color(0xFFCBD5E1)) { showMoreTools = true })
                    }
                }
                add(
                    ToolbarActionItem("delete", "Delete", Icons.Rounded.Delete, Color(0xFFFB7185)) {
                        onEvent(EditorEvent.RequestRemoveClip(selected.clip.id))
                    },
                )
            }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (isVideoSelected && showMoreTools) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = !loaded.isBusy, role = Role.Button) {
                                showMoreTools = false
                            },
                    ) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 40.dp)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Back to quick tools",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "Quick",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    videoCategories.forEach { cat ->
                        val isActive = cat == resolvedCategory
                        Surface(
                            color = if (isActive) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = !loaded.isBusy, role = Role.Tab) {
                                    activeCategory = cat
                                },
                        ) {
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 40.dp)
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = cat.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            key(selected != null, resolvedCategory) {
            val listState = rememberLazyListState()
            val canScrollForward by remember(listState) {
                derivedStateOf { listState.canScrollForward }
            }
            val surfaceColor = MaterialTheme.colorScheme.surface
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
            ) {
                LazyRow(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 8.dp, end = 24.dp, top = 4.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items(
                        items = actions,
                        key = { it.id },
                    ) { item ->
                        Column(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 54.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(
                                    enabled = !loaded.isBusy,
                                    role = Role.Button,
                                    onClick = item.onClick,
                                )
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = null,
                                tint = item.tint ?: MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                AnimatedVisibility(
                    visible = canScrollForward,
                    enter = fadeIn(MediaProMotionSpecs.smoothEnter(MediaProMotionDuration.QuickMs)),
                    exit = fadeOut(MediaProMotionSpecs.quickExit()),
                    modifier = Modifier.align(Alignment.CenterEnd),
                ) {
                    Box(
                        modifier = Modifier
                            .width(28.dp)
                            .fillMaxSize()
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(Color.Transparent, surfaceColor),
                                ),
                            ),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = "Scroll for more tools",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            }
        }
    }
}

@Composable
fun MissingMediaBanner(
    missingCount: Int,
    onRemoveMissing: () -> Unit,
) {
    Surface(
        color = Color(0xFF3F1D2B),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = Color(0xFFFB7185),
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.editor_missing_media_banner, missingCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            TextButton(onClick = onRemoveMissing) {
                Text(stringResource(R.string.editor_missing_media_cleanup), color = Color(0xFFFB7185))
            }
        }
    }
}

@Composable
fun ConfirmRemoveClipDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    isLastClip: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.editor_delete_clip_title)) },
        text = {
            Text(
                if (isLastClip) {
                    "This is the last clip in the project. Deleting it will empty the timeline, though you can tap Undo to restore it."
                } else {
                    stringResource(R.string.editor_delete_clip_message)
                },
            )
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(stringResource(R.string.home_delete_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.home_cancel))
            }
        },
    )
}

@Composable
fun EditorExportOverlay(
    loaded: EditorUiState.Loaded,
    onCancel: () -> Unit,
    onDismissDone: () -> Unit,
) {
    val scrimInteraction = remember { MutableInteractionSource() }
    var showCancelConfirm by remember { mutableStateOf(false) }
    val isRunning = loaded.export is ExportUiState.Running
    LaunchedEffect(isRunning) {
        if (!isRunning) showCancelConfirm = false
    }
    BackHandler(enabled = isRunning) {
        showCancelConfirm = true
    }
    BackHandler(enabled = loaded.export is ExportUiState.Done) {
        onDismissDone()
    }

    if (showCancelConfirm && isRunning) {
        AlertDialog(
            onDismissRequest = { showCancelConfirm = false },
            title = { Text(stringResource(R.string.editor_export_cancel_title)) },
            text = { Text(stringResource(R.string.editor_export_cancel_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCancelConfirm = false
                        onCancel()
                    },
                ) {
                    Text(stringResource(R.string.editor_export_cancel_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCancelConfirm = false }) {
                    Text(stringResource(R.string.editor_export_keep_exporting))
                }
            },
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE605070B))
            .clickable(interactionSource = scrimInteraction, indication = null) {},
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when (val exportState = loaded.export) {
                    ExportUiState.Idle -> Unit
                    is ExportUiState.Running -> {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.height(16.dp))
                        if (exportState.batchTotal > 1) {
                            val labelSuffix = exportState.currentLabel?.let { " — $it" }.orEmpty()
                            Text(
                                text = "Clip ${exportState.batchIndex + 1}/${exportState.batchTotal}$labelSuffix",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                        }
                        Text(
                            text = stringResource(R.string.editor_exporting, exportState.percent),
                            style = MediaProTimecodeLargeStyle,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { (exportState.percent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.editor_export_stopwatch_elapsed, TimeFormat.standard(loaded.exportElapsedMs)),
                            style = MediaProTimecodeStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        OutlinedButton(onClick = { showCancelConfirm = true }) {
                            Text(stringResource(R.string.editor_export_cancel_confirm))
                        }
                    }
                    is ExportUiState.Done -> {
                        val doneCheckScale = rememberPopInScale(triggerKey = exportState.exportedCount)
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = Color(0xFF34D399),
                            modifier = Modifier
                                .size(48.dp)
                                .graphicsLayer {
                                    val s = doneCheckScale.value
                                    scaleX = s
                                    scaleY = s
                                },
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        val doneTitle = when {
                            exportState.exportedCount > 1 && exportState.failedLabels.isEmpty() && exportState.savedToGallery ->
                                "Saved ${exportState.exportedCount} Clips to Gallery"
                            exportState.exportedCount > 1 && exportState.failedLabels.isEmpty() ->
                                "Saved ${exportState.exportedCount} Clips to App Movies"
                            exportState.failedLabels.isNotEmpty() ->
                                "Saved ${exportState.exportedCount} Clip(s); ${exportState.failedLabels.size} Failed"
                            exportState.savedToGallery ->
                                stringResource(R.string.editor_export_saved_gallery)
                            else ->
                                stringResource(R.string.editor_export_complete_title)
                        }
                        Text(
                            text = doneTitle,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.semantics {
                                heading()
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                        if (exportState.failedLabels.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Failed: ${exportState.failedLabels.joinToString(", ")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.editor_export_finished_in, TimeFormat.standard(loaded.exportElapsedMs)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        Button(onClick = onDismissDone, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.editor_export_done_button))
                        }
                    }
                }
            }
        }
    }
}


/**
 * Dedicated dark-studio full-screen loading overlay for offline Whisper caption generation:
 * blocks accidental edits while showing live stage text, tabular elapsed timer, and a Cancel CTA.
 */
@Composable
fun EditorCaptionLoadingOverlay(
    stage: CaptionProgressStage,
    progressPercent: Int = 0,
    detailMessage: String? = null,
    onCancel: () -> Unit,
) {
    BackHandler(onBack = onCancel)
    var elapsedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val startedAt = SystemClock.elapsedRealtime()
        while (true) {
            elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            delay(250L)
        }
    }
    val stageLabel = detailMessage?.takeIf { it.isNotBlank() } ?: when (stage) {
        CaptionProgressStage.EXTRACTING_AUDIO -> stringResource(R.string.editor_captions_stage_extracting)
        CaptionProgressStage.TRANSCRIBING -> stringResource(R.string.editor_captions_stage_transcribing)
        CaptionProgressStage.SYNCING_TIMELINE -> stringResource(R.string.editor_captions_stage_syncing)
        CaptionProgressStage.IDLE -> stringResource(R.string.editor_captions_stage_preparing)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xD905080F))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .padding(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(44.dp),
                    strokeWidth = 3.5.dp,
                )
                Text(
                    text = stringResource(R.string.editor_captions_generating_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stageLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (stage == CaptionProgressStage.TRANSCRIBING && progressPercent > 0) {
                    LinearProgressIndicator(
                        progress = { (progressPercent.coerceIn(0, 100)) / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = stringResource(R.string.editor_captions_progress_elapsed, progressPercent, TimeFormat.standard(elapsedMs)),
                        style = MediaProTimecodeLargeStyle,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Text(
                        text = TimeFormat.standard(elapsedMs),
                        style = MediaProTimecodeLargeStyle,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.home_cancel))
                }
            }
        }
    }
}


/**
 * Dark-studio loading overlay for video/audio/overlay imports: shows live byte-copy percentage
 * (or indeterminate fallback for unknown-size streams) and elapsed time while blocking accidental edits.
 */
@Composable
fun EditorImportLoadingOverlay(
    importingTrack: TrackType,
    progressPercent: Int?,
) {
    // Prevent accidental back-gesture exits from silently killing an in-flight copy or proxy transcode.
    BackHandler(enabled = true) { /* Keep active import running */ }

    var elapsedMs by remember(importingTrack) { mutableLongStateOf(0L) }
    LaunchedEffect(importingTrack) {
        val startedAt = SystemClock.elapsedRealtime()
        while (true) {
            elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            delay(250L)
        }
    }
    val title = stringResource(
        when (importingTrack) {
            TrackType.VIDEO -> R.string.editor_import_title_video
            TrackType.AUDIO -> R.string.editor_import_title_audio
            TrackType.OVERLAY -> R.string.editor_import_title_overlay
            TrackType.TEXT -> R.string.editor_import_title_media
        },
    )
    val subtitle = stringResource(
        when {
            progressPercent == null -> R.string.editor_import_stage_copying_unknown
            progressPercent >= 96 -> R.string.editor_import_stage_optimizing
            progressPercent >= 92 -> R.string.editor_import_stage_validating
            else -> R.string.editor_import_stage_copying
        },
    )
    val elapsedLabel = TimeFormat.standard(elapsedMs)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(20f),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xE605080F))
                .clearAndSetSemantics {}
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        )
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .padding(16.dp)
                .border(1.dp, Color(0xFF334155), RoundedCornerShape(18.dp)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(44.dp),
                    strokeWidth = 3.5.dp,
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (progressPercent != null) {
                    val clamped = progressPercent.coerceIn(0, 100)
                    val progressCd = stringResource(R.string.cd_editor_import_progress, clamped, elapsedLabel)
                    LinearProgressIndicator(
                        progress = { clamped / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = stringResource(R.string.editor_import_progress_elapsed, clamped, elapsedLabel),
                        style = MediaProTimecodeLargeStyle,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { contentDescription = progressCd },
                    )
                } else {
                    val elapsedCd = stringResource(R.string.cd_editor_import_elapsed, elapsedLabel)
                    Text(
                        text = elapsedLabel,
                        style = MediaProTimecodeLargeStyle,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { contentDescription = elapsedCd },
                    )
                }
            }
        }
    }
}
