package com.projectmediapro.app.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Typeface
import android.media.ExifInterface
import android.view.TextureView
import android.view.ViewGroup
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.projectmediapro.app.playback.PlaybackDiagnostic
import com.projectmediapro.app.playback.StudioPlaybackEngine
import com.projectmediapro.core.designsystem.theme.MediaProTimecodeStyle
import com.projectmediapro.core.designsystem.theme.MediaProTransitions
import com.projectmediapro.app.playback.effects.ColorGradeParams
import com.projectmediapro.app.playback.effects.StudioLook
import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.core.model.CanvasBackground
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.ClipCrop
import com.projectmediapro.core.model.ClipTransition
import com.projectmediapro.core.model.ClipTransitionTransform
import com.projectmediapro.core.model.ClipAnimationEvaluator
import com.projectmediapro.core.model.KeyframeInterpolator
import com.projectmediapro.core.model.MainTrackTimeline
import com.projectmediapro.core.model.OverlayBlendMode
import com.projectmediapro.core.model.OverlayVisualStyle
import com.projectmediapro.core.model.TextAlignment
import com.projectmediapro.core.model.TextFontFamily
import com.projectmediapro.core.model.TimeFormat
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.overlayClips
import com.projectmediapro.core.model.textClips
import com.projectmediapro.core.model.videoClips
import com.projectmediapro.feature.captions.CaptionCanvasRenderer
import com.projectmediapro.feature.captions.LiveCaptionPreviewOverlay
import com.projectmediapro.feature.news.LiveNewsPreviewOverlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Live video preview stage using HWUI [TextureView] for both main video and transparent
 * Chroma Key PiP overlays (`isOpaque = false`), eliminating SurfaceView punch-through and
 * ensuring synchronized clipping, beat transforms, and clean premultiplied alpha compositing.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun EditorPreviewStage(
    loaded: EditorUiState.Loaded,
    engine: StudioPlaybackEngine,
    playheadFlow: StateFlow<Long>,
    isPlayingFlow: StateFlow<Boolean>,
    masterMutedFlow: StateFlow<Boolean>,
    diagnosticFlow: StateFlow<PlaybackDiagnostic?>,
    onEvent: (EditorEvent) -> Unit,
) {
    val project = loaded.project
    val stageContext = LocalContext.current
    val captionRenderer = remember(stageContext) { CaptionCanvasRenderer(java.io.File(stageContext.filesDir, "fonts")) }
    DisposableEffect(captionRenderer) {
        onDispose {
            captionRenderer.release()
        }
    }
    LaunchedEffect(loaded.captionDocument, project, project.lyricDanceSettings, project.beatMarkers) {
        captionRenderer.updateSpeedResolver { posMs -> resolveActivePlaybackSpeed(project, posMs) }
        captionRenderer.updateDanceSettings(project.lyricDanceSettings)
        captionRenderer.updateBeatMarkers(project.beatMarkers)
        captionRenderer.updateDocument(loaded.captionDocument)
    }
    val totalMs = remember(project) {
        TimelineSanitizer.latestClipEndMs(project.tracks).coerceAtLeast(project.durationMs)
    }
    val isPlaying by isPlayingFlow.collectAsStateWithLifecycle()
    val masterMuted by masterMutedFlow.collectAsStateWithLifecycle()
    val diagnostic by diagnosticFlow.collectAsStateWithLifecycle()

    val observedVideoRatio by engine.videoAspectRatio.collectAsStateWithLifecycle()
    val bypassedPreviewEffects by engine.bypassedPreviewEffects.collectAsStateWithLifecycle()
    // Swap-aware master player: the engine replaces its video player whenever the required
    // effects set changes (Media3 1.4.1 cannot change effects on an already-prepared player).
    // Collecting the flow recomposes the stage so the preview TextureView rebinds to the fresh
    // player and the first frame renders again instead of a dead black surface.
    val activeVideoPlayer by engine.videoPlayerFlow.collectAsStateWithLifecycle()
    val videoSize = activeVideoPlayer.videoSize
    val originalRatio = observedVideoRatio ?: if (videoSize.width > 0 && videoSize.height > 0) {
        val ratio = (videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
        if (ratio.isFinite() && ratio > 0f) ratio.coerceIn(0.4f, 2.5f) else 16f / 9f
    } else {
        16f / 9f
    }
    val canvasRatio = when (project.canvasAspect) {
        CanvasAspect.ORIGINAL -> originalRatio
        CanvasAspect.RATIO_16_9 -> 16f / 9f
        CanvasAspect.RATIO_9_16 -> 9f / 16f
        CanvasAspect.RATIO_1_1 -> 1f
        CanvasAspect.RATIO_4_5 -> 4f / 5f
    }
    val canvasColor = when (project.canvasBackground) {
        CanvasBackground.BLACK -> Color.Black
        CanvasBackground.WHITE -> Color.White
        CanvasBackground.GREY -> MaterialTheme.colorScheme.surfaceVariant
        CanvasBackground.BLURRED_FILL -> MaterialTheme.colorScheme.background
        CanvasBackground.CUSTOM -> Color(project.canvasBackgroundColorArgb.toInt())
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // Video Canvas Area
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .aspectRatio(canvasRatio, matchHeightConstraintsFirst = true)
                    .clip(RoundedCornerShape(8.dp))
                    .background(canvasColor),
            ) {
                val stageWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                val stageHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
                var liveOverride by remember { mutableStateOf<CanvasLiveOverride?>(null) }
                var activeSnap by remember { mutableStateOf<SnapGuideResult?>(null) }
                LaunchedEffect(project.id) {
                    liveOverride = null
                    activeSnap = null
                }

                // 1. Main Video Surface with leaf-isolated crop/rotate/flip transform (slot avoids 60 Hz TextureView recompose)
                MainVideoTransformLayer(
                    project = project,
                    playheadFlow = playheadFlow,
                    bypassedPreviewEffects = bypassedPreviewEffects,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    MainVideoTextureSurface(
                        player = activeVideoPlayer,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // 1b. Main-Track Still Photo Layer (renders active JPG/PNG/WebP clip above TextureView)
                MainStillImageLayer(
                    project = project,
                    clipFilePaths = loaded.clipFilePaths,
                    engine = engine,
                    playheadFlow = playheadFlow,
                    canvasColor = canvasColor,
                    stageWidthPx = stageWidthPx,
                    stageHeightPx = stageHeightPx,
                    modifier = Modifier.fillMaxSize(),
                )

                // 2. Leaf-isolated Overlays, Text & Beat Flash (collects playheadFlow in leaf scope only)
                PreviewDynamicLayers(
                    loaded = loaded,
                    engine = engine,
                    playheadFlow = playheadFlow,
                    stageMaxWidth = maxWidth,
                    stageWidthPx = stageWidthPx,
                    stageHeightPx = stageHeightPx,
                    liveOverride = liveOverride,
                )

                // 2b. Live Broadcast News Overlays (draw-only leaf composable; 1:1 with export)
                if (project.newsOverlays.isNotEmpty()) {
                    LiveNewsPreviewOverlay(
                        overlays = project.newsOverlays,
                        playheadFlow = playheadFlow,
                        captionsActive = loaded.captionDocument?.lines?.isNotEmpty() == true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // 3. Live Kinetic Captions (GPU RainGlassGlEffect & GlowGlEffect handle video shaders)
                if (loaded.captionDocument != null) {
                    LiveCaptionPreviewOverlay(
                        renderer = captionRenderer,
                        playheadFlow = playheadFlow,
                        beatGlowProvider = { ms -> EditorPlaybackMapper.evaluateBeatFx(project, ms).reactiveGlow },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // 3b. Direct On-Canvas Manipulation Overlay (tap select, drag/pinch/rotate, handles & snap guides)
                CanvasDirectManipulationOverlay(
                    loaded = loaded,
                    engine = engine,
                    playheadFlow = playheadFlow,
                    stageWidthPx = stageWidthPx,
                    stageHeightPx = stageHeightPx,
                    liveOverride = liveOverride,
                    activeSnap = activeSnap,
                    onLiveOverrideChange = { liveOverride = it },
                    onActiveSnapChange = { activeSnap = it },
                    onEvent = onEvent,
                    modifier = Modifier.fillMaxSize(),
                )

                // 4. Playback Diagnostic Pill
                val diagMsg = diagnostic?.message
                if (diagMsg != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.92f),
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                        ) {
                            Text(
                                text = diagMsg,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            IconButton(
                                onClick = { onEvent(EditorEvent.ClearPlaybackDiagnostic) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Dismiss warning",
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 360dp-safe Transport Bar: slim single-line timecode row above >= 48dp touch controls
        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                PreviewTimecodeRow(
                    playheadFlow = playheadFlow,
                    totalMs = totalMs,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        IconButton(onClick = { onEvent(EditorEvent.JumpToStart) }) {
                            Icon(Icons.Rounded.SkipPrevious, contentDescription = "Jump to start")
                        }
                        IconButton(onClick = { onEvent(EditorEvent.StepFrames(-1)) }) {
                            Icon(Icons.Rounded.ChevronLeft, contentDescription = "Previous frame")
                        }
                        Surface(
                            onClick = { onEvent(EditorEvent.TogglePlayPause) },
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                AnimatedContent(
                                    targetState = isPlaying,
                                    transitionSpec = { MediaProTransitions.iconSwapSpec },
                                    label = "play_pause_icon_swap",
                                ) { playing ->
                                    Icon(
                                        imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = if (playing) "Pause" else "Play",
                                        modifier = Modifier.size(26.dp),
                                    )
                                }
                            }
                        }
                        IconButton(onClick = { onEvent(EditorEvent.StepFrames(1)) }) {
                            Icon(Icons.Rounded.ChevronRight, contentDescription = "Next frame")
                        }
                        IconButton(onClick = { onEvent(EditorEvent.JumpToEnd) }) {
                            Icon(Icons.Rounded.SkipNext, contentDescription = "Jump to end")
                        }
                    }

                    IconButton(onClick = { onEvent(EditorEvent.ToggleMasterMute) }) {
                        AnimatedContent(
                            targetState = masterMuted,
                            transitionSpec = { MediaProTransitions.iconSwapSpec },
                            label = "master_mute_icon_swap",
                        ) { muted ->
                            Icon(
                                imageVector = if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = if (muted) "Unmute preview" else "Mute preview",
                                tint = if (muted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewTimecodeRow(
    playheadFlow: StateFlow<Long>,
    totalMs: Long,
) {
    val playheadMs by playheadFlow.collectAsStateWithLifecycle()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(20.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "${TimeFormat.precise(playheadMs)} / ${TimeFormat.standard(totalMs)}",
            style = MediaProTimecodeStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun PreviewDynamicLayers(
    loaded: EditorUiState.Loaded,
    engine: StudioPlaybackEngine,
    playheadFlow: StateFlow<Long>,
    stageMaxWidth: Dp,
    stageWidthPx: Float,
    stageHeightPx: Float,
    liveOverride: CanvasLiveOverride? = null,
) {
    val project = loaded.project
    val playheadMs by playheadFlow.collectAsStateWithLifecycle()
    val pipPoolVersion by engine.pipPoolVersion.collectAsStateWithLifecycle()
    val morphShapeRenderer = remember { MorphShapeCanvasRenderer() }
    val brushStrokeRenderer = remember { BrushStrokeCanvasRenderer() }
    val beatFx = remember(project.beatMarkers, project.soundReactiveEnabled, playheadMs) {
        EditorPlaybackMapper.evaluateBeatFx(project, playheadMs)
    }
    val beatScale = 1f + (beatFx.reactiveGlow * 0.04f).coerceIn(0f, 0.08f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = beatScale
                scaleY = beatScale
            },
    ) {
        val overlayWindows = remember(project) {
            project.overlayClips().mapNotNull { clip ->
                val start = clip.startTimeMs.coerceAtLeast(0L)
                val dur = TimelineSanitizer.effectiveDurationMs(clip)
                val end = start + dur
                if (end > start) PreviewClipWindow(clip, start, end, dur.coerceAtLeast(1L)) else null
            }
        }
        for (window in overlayWindows) {
            if (playheadMs < window.startMs || playheadMs >= window.endMs) continue
            val overlay = window.clip
            key(overlay.id) {
                val startMs = window.startMs
                val durMs = window.durationMs
                val localOffsetMs = (playheadMs - startMs).coerceIn(0L, durMs)
                val baseResolved = KeyframeInterpolator.evaluateAtTime(
                    baseCenterX = overlay.overlayCenterX,
                    baseCenterY = overlay.overlayCenterY,
                    keyframes = overlay.keyframes,
                    elapsedTime = localOffsetMs,
                    totalDuration = durMs,
                )
                val resolved = ClipAnimationEvaluator.combineWithOverlay(
                    base = baseResolved,
                    anim = ClipAnimationEvaluator.evaluate(overlay.animation, localOffsetMs, durMs),
                )
                val activeOverlayOverride = liveOverride?.takeIf {
                    it.target == CanvasTransformTarget.OverlayClip(overlay.id)
                }
                val effCenterX = activeOverlayOverride?.centerX ?: resolved.centerX
                val effCenterY = activeOverlayOverride?.centerY ?: resolved.centerY
                val effWidthFrac = (activeOverlayOverride?.sizeValue ?: overlay.overlayWidthFraction)
                    .coerceIn(Clip.MIN_OVERLAY_WIDTH_FRACTION, Clip.MAX_OVERLAY_WIDTH_FRACTION)
                val effRotation = activeOverlayOverride?.rotationDegrees ?: resolved.rotationDegrees
                val style = overlay.overlayStyle?.sanitized()
                val combinedOpacity = (resolved.opacity * (style?.opacity ?: 1f)).coerceIn(0f, 1f)
                if (combinedOpacity > 0.005f) {
                    val widthFrac = effWidthFrac
                    val boxW = stageMaxWidth * widthFrac
                    val offsetXPx = ((effCenterX - 0.5f) * stageWidthPx).roundToInt()
                    val offsetYPx = ((effCenterY - 0.5f) * stageHeightPx).roundToInt()
                    val isSelected = overlay.id == loaded.selectedClipId
                    val cornerPercent = ((style?.cornerRadiusFraction ?: 0f) * 50f).roundToInt().coerceIn(0, 50)
                    val overlayShape = RoundedCornerShape(percent = cornerPercent)
                    val borderFrac = style?.borderWidthFraction ?: 0f
                    val borderColor = if (style != null) Color(style.borderColorArgb.toInt()) else Color.White

                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .offset { IntOffset(offsetXPx, offsetYPx) }
                            .width(boxW)
                            .graphicsLayer {
                                scaleX = resolved.scale
                                scaleY = resolved.scale
                                rotationZ = effRotation
                                alpha = combinedOpacity
                            }
                            .then(
                                if (isSelected) {
                                    Modifier.border(
                                        width = 1.5.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                        shape = RoundedCornerShape(4.dp),
                                    )
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        val overlayMaskModifier = if (overlay.hasActiveMask) {
                            val maskStack = overlay.mask
                            Modifier
                                .graphicsLayer {
                                    compositingStrategy = CompositingStrategy.Offscreen
                                }
                                .drawWithContent {
                                    drawContent()
                                    val maskImg = ClipMaskBitmapHelper.getOrCreateImageBitmap(
                                        stack = maskStack,
                                        targetWidthPx = size.width,
                                        targetHeightPx = size.height,
                                    )
                                    if (maskImg != null) {
                                        drawImage(
                                            image = maskImg,
                                            dstSize = IntSize(
                                                size.width.roundToInt().coerceAtLeast(1),
                                                size.height.roundToInt().coerceAtLeast(1),
                                            ),
                                            blendMode = BlendMode.DstIn,
                                        )
                                    }
                                }
                        } else {
                            Modifier
                        }
                        Box(modifier = Modifier.fillMaxWidth().then(overlayMaskModifier)) {
                            val morphConfig = overlay.morphShape
                            val brushConfig = overlay.brushStroke
                            if (morphConfig != null) {
                                Canvas(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f),
                                ) {
                                    val diameter = minOf(size.width, size.height)
                                    drawIntoCanvas { canvas ->
                                        morphShapeRenderer.drawMorphShape(
                                            canvas = canvas.nativeCanvas,
                                            config = morphConfig,
                                            centerX = size.width * 0.5f,
                                            centerY = size.height * 0.5f,
                                            diameterPx = diameter,
                                            elapsedMs = localOffsetMs,
                                            durationMs = durMs,
                                            opacity = 1f,
                                            extraRotationDeg = overlay.rotationDegrees.toFloat(),
                                            flipHorizontal = overlay.flipHorizontal,
                                            flipVertical = overlay.flipVertical,
                                        )
                                    }
                                }
                            } else if (brushConfig != null) {
                                val stageAspect = if (stageWidthPx > 1f && stageHeightPx > 1f) {
                                    (stageWidthPx / stageHeightPx).coerceIn(0.25f, 4f)
                                } else {
                                    16f / 9f
                                }
                                Canvas(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(stageAspect),
                                ) {
                                    drawIntoCanvas { canvas ->
                                        val native = canvas.nativeCanvas
                                        native.save()
                                        if (overlay.rotationDegrees != 0) {
                                            native.rotate(overlay.rotationDegrees.toFloat(), size.width * 0.5f, size.height * 0.5f)
                                        }
                                        if (overlay.flipHorizontal || overlay.flipVertical) {
                                            native.scale(
                                                if (overlay.flipHorizontal) -1f else 1f,
                                                if (overlay.flipVertical) -1f else 1f,
                                                size.width * 0.5f,
                                                size.height * 0.5f,
                                            )
                                        }
                                        brushStrokeRenderer.drawBrushConfig(
                                            canvas = native,
                                            config = brushConfig,
                                            widthPx = size.width,
                                            heightPx = size.height,
                                            elapsedMs = localOffsetMs,
                                            durationMs = durMs,
                                            opacity = 1f,
                                        )
                                        native.restore()
                                    }
                                }
                            } else if (overlay.isVideo) {
                                val pipPlayer = remember(overlay.id, pipPoolVersion) { engine.pipPlayer(overlay.id) }
                                val vs = pipPlayer?.videoSize
                                val pipRatio = if (vs != null && vs.width > 0 && vs.height > 0) {
                                    (vs.width.toFloat() / vs.height.toFloat()).coerceIn(0.25f, 4f)
                                } else {
                                    16f / 9f
                                }
                                val minEdgeDp = minOf(boxW, boxW / pipRatio)
                                val pipBorderDp = if (borderFrac > OverlayVisualStyle.MIN_VISIBLE_FRACTION) {
                                    minEdgeDp * borderFrac
                                } else {
                                    0.dp
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(overlayShape)
                                        .then(
                                            if (pipBorderDp > 0.dp) {
                                                Modifier.border(pipBorderDp, borderColor, overlayShape)
                                            } else {
                                                Modifier
                                            },
                                        ),
                                ) {
                                    ChromaTransparentPipTexture(
                                        clipId = overlay.id,
                                        player = pipPlayer,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(pipRatio),
                                    )
                                }
                            } else {
                                val imgPath = loaded.overlayFilePaths[overlay.id]
                                StaticOverlayImage(
                                    path = imgPath,
                                    boxWidth = boxW,
                                    overlayShape = overlayShape,
                                    borderWidthFraction = borderFrac,
                                    borderColor = borderColor,
                                    blendMode = style?.blendMode ?: OverlayBlendMode.NORMAL,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }

        val textWindows = remember(project) {
            project.textClips().mapNotNull { clip ->
                val start = clip.startTimeMs.coerceAtLeast(0L)
                val dur = TimelineSanitizer.effectiveDurationMs(clip)
                val end = start + dur
                if (end > start) PreviewClipWindow(clip, start, end, dur.coerceAtLeast(1L)) else null
            }
        }
        for (window in textWindows) {
            if (playheadMs < window.startMs || playheadMs >= window.endMs) continue
            val textClip = window.clip
            key(textClip.id) {
                val startMs = window.startMs
                val durMs = window.durationMs
                val localOffsetMs = (playheadMs - startMs).coerceIn(0L, durMs)
                val baseResolved = KeyframeInterpolator.evaluateAtTime(
                    baseCenterX = textClip.overlayCenterX,
                    baseCenterY = textClip.overlayCenterY,
                    keyframes = textClip.keyframes,
                    elapsedTime = localOffsetMs,
                    totalDuration = durMs,
                )
                val resolved = ClipAnimationEvaluator.combineWithOverlay(
                    base = baseResolved,
                    anim = ClipAnimationEvaluator.evaluate(textClip.animation, localOffsetMs, durMs),
                )
                if (resolved.opacity > 0.005f) {
                    val activeTextOverride = liveOverride?.takeIf {
                        it.target == CanvasTransformTarget.TextClip(textClip.id)
                    }
                    val density = LocalDensity.current
                    val widthFrac = (activeTextOverride?.sizeValue ?: textClip.overlayWidthFraction).coerceIn(0.25f, 0.95f)
                    val boxW = stageMaxWidth * widthFrac
                    val clampedX = (activeTextOverride?.centerX ?: resolved.centerX).coerceIn(-0.5f, 1.5f)
                    val clampedY = (activeTextOverride?.centerY ?: resolved.centerY).coerceIn(-0.5f, 1.5f)
                    val effTextRotation = activeTextOverride?.rotationDegrees ?: resolved.rotationDegrees
                    val offsetXPx = ((clampedX - 0.5f) * stageWidthPx).roundToInt()
                    val offsetYPx = ((clampedY - 0.5f) * stageHeightPx).roundToInt()
                    val isSelected = textClip.id == loaded.selectedClipId
                    val style = textClip.textStyle?.sanitized()
                    val textColor = if (style != null) Color(style.textColorArgb.toInt()) else Color.White
                    val scaleFactor = stageWidthPx / 360f
                    val textSizePx = ((style?.fontSizeSp ?: 20f).coerceIn(12f, 64f)) * scaleFactor
                    val fontSp = with(density) { textSizePx.toSp() }
                    val isBold = style?.isBold != false
                    val isItalic = style?.isItalic == true
                    val fontWeight = if (isBold) FontWeight.Bold else FontWeight.Normal
                    val fontStyle = if (isItalic) FontStyle.Italic else FontStyle.Normal
                    val typefaceStyle = when {
                        isBold && isItalic -> Typeface.BOLD_ITALIC
                        isBold -> Typeface.BOLD
                        isItalic -> Typeface.ITALIC
                        else -> Typeface.NORMAL
                    }
                    val localContext = LocalContext.current
                    val fontFamily = remember(localContext, style?.fontFamily, style?.customFontPath, typefaceStyle) {
                        val customPath = style?.customFontPath
                        val customTf = if (!customPath.isNullOrBlank()) {
                            runCatching {
                                val fontsRoot = java.io.File(localContext.filesDir, "fonts").canonicalFile.path.let { root ->
                                    if (root.endsWith(java.io.File.separator)) root else "$root${java.io.File.separator}"
                                }
                                val f = java.io.File(customPath).canonicalFile
                                if (f.path.startsWith(fontsRoot) && f.isFile) {
                                    Typeface.create(Typeface.createFromFile(f), typefaceStyle)
                                } else {
                                    null
                                }
                            }.getOrNull()
                        } else {
                            null
                        }
                        if (customTf != null) {
                            FontFamily(customTf)
                        } else {
                            when (style?.fontFamily ?: TextFontFamily.SANS) {
                                TextFontFamily.SANS -> FontFamily.SansSerif
                                TextFontFamily.SERIF -> FontFamily.Serif
                                TextFontFamily.MONOSPACE -> FontFamily.Monospace
                                TextFontFamily.CONDENSED -> FontFamily(Typeface.create("sans-serif-condensed", typefaceStyle))
                            }
                        }
                    }
                    val textAlign = when (style?.alignment ?: TextAlignment.CENTER) {
                        TextAlignment.LEFT -> TextAlign.Start
                        TextAlignment.CENTER -> TextAlign.Center
                        TextAlignment.RIGHT -> TextAlign.End
                    }
                    val shadow = if (style?.hasShadow != false) {
                        val shadowOff = (2f * scaleFactor).coerceAtLeast(1f)
                        Shadow(color = Color.Black.copy(alpha = 0.72f), offset = Offset(shadowOff, shadowOff), blurRadius = 2f)
                    } else {
                        null
                    }
                    val strokePx = (style?.strokeWidthFraction ?: 0f) * textSizePx
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .offset { IntOffset(offsetXPx, offsetYPx) }
                            .width(boxW)
                            .graphicsLayer {
                                scaleX = resolved.scale
                                scaleY = resolved.scale
                                rotationZ = effTextRotation
                                alpha = resolved.opacity
                            }
                            .then(
                                if (style?.hasBackground == true) {
                                    Modifier.background(
                                        color = Color(style.backgroundColorArgb.toInt()),
                                        shape = RoundedCornerShape(6.dp),
                                    )
                                } else {
                                    Modifier
                                },
                            )
                            .then(
                                if (isSelected) {
                                    Modifier.border(1.dp, MaterialTheme.colorScheme.tertiary, RoundedCornerShape(4.dp))
                                } else {
                                    Modifier
                                },
                            )
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        if (strokePx > 0.5f && style != null) {
                            Text(
                                text = textClip.textContent.orEmpty(),
                                color = Color(style.strokeColorArgb.toInt()),
                                fontSize = fontSp,
                                fontWeight = fontWeight,
                                fontStyle = fontStyle,
                                fontFamily = fontFamily,
                                textAlign = textAlign,
                                letterSpacing = (style.letterSpacingEm).em,
                                style = TextStyle(
                                    drawStyle = Stroke(width = strokePx, join = StrokeJoin.Round),
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Text(
                            text = textClip.textContent.orEmpty(),
                            color = textColor,
                            fontSize = fontSp,
                            fontWeight = fontWeight,
                            fontStyle = fontStyle,
                            fontFamily = fontFamily,
                            textAlign = textAlign,
                            letterSpacing = (style?.letterSpacingEm ?: 0f).em,
                            style = TextStyle(shadow = shadow),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        if (beatFx.flashAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.White.copy(alpha = beatFx.flashAlpha.coerceIn(0f, 0.85f))),
            )
        }
    }
}

@Composable
private fun MainVideoTransformLayer(
    project: Project,
    playheadFlow: StateFlow<Long>,
    bypassedPreviewEffects: List<String> = emptyList(),
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val playheadMs by playheadFlow.collectAsStateWithLifecycle()
    val videoWindows = remember(project) { MainTrackTimeline.windows(project.videoClips()) }
    val activeWindow = remember(videoWindows, playheadMs) {
        MainTrackTimeline.activeAt(videoWindows, playheadMs)
    }
    val activeClip = activeWindow?.clip
    // Transitions and clip animations preview in Compose using the same ClipTransitionTransform /
    // ClipAnimationEvaluator math as export, avoiding a GL effect mount or ExoPlayer rebuild for
    // every transition edit. Still clips are rendered above by MainStillImageLayer.
    val stageTrans = if (activeWindow != null && activeClip?.isStillImage != true) {
        val durMs = activeWindow.durationMs.coerceAtLeast(1L)
        val posInClipMs = (playheadMs - activeWindow.startMs).coerceIn(0L, durMs)
        evaluateSafeStageTransition(activeClip, posInClipMs, durMs)
    } else {
        SafeStageTransition.IDENTITY
    }

    val geometryClip = activeClip
    val safeCrop = geometryClip?.crop?.sanitized()?.takeUnless { it.isIdentity }
    val cropScaleX = if (safeCrop != null) (1f / (safeCrop.right - safeCrop.left).coerceAtLeast(0.05f)).coerceIn(1f, 20f) else 1f
    val cropScaleY = if (safeCrop != null) (1f / (safeCrop.bottom - safeCrop.top).coerceAtLeast(0.05f)).coerceIn(1f, 20f) else 1f
    val cropCenterX = if (safeCrop != null) (safeCrop.left + safeCrop.right) * 0.5f else 0.5f
    val cropCenterY = if (safeCrop != null) (safeCrop.top + safeCrop.bottom) * 0.5f else 0.5f
    val flipX = if (geometryClip?.flipHorizontal == true) -1f else 1f
    val flipY = if (geometryClip?.flipVertical == true) -1f else 1f
    val rotDeg = (geometryClip?.rotationDegrees ?: 0).toFloat()

    Box(modifier.clipToBounds()) {
        // Transition motion wraps the clip transform (matching MainStillImageLayer order).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    rotationZ = stageTrans.rotationDegrees
                    scaleX = stageTrans.scale
                    scaleY = stageTrans.scale
                    translationX = stageTrans.translationXFraction * size.width
                    translationY = -stageTrans.translationYFraction * size.height
                },
        ) {
            // Outer layer applies rotation/flip; inner layer applies normalized crop first (matches Media3VideoExporter).
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        rotationZ = rotDeg
                        scaleX = flipX
                        scaleY = flipY
                    },
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = cropScaleX
                            scaleY = cropScaleY
                            translationX = (0.5f - cropCenterX) * size.width * cropScaleX
                            translationY = (0.5f - cropCenterY) * size.height * cropScaleY
                        },
                ) {
                    content()
                }
            }
        }
        if (stageTrans.lumaBurn > 0.001f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFFFA640).copy(alpha = (stageTrans.lumaBurn * 0.45f).coerceIn(0f, 0.55f))),
            )
        }
        if (stageTrans.scrimAlpha > 0.001f) {
            val scrimColor = if (stageTrans.scrimIsWhite) Color.White else Color.Black
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrimColor.copy(alpha = stageTrans.scrimAlpha)),
            )
        }
        val activeFx = activeClip?.visualEffects
        val hasShaderOnlyTransition = activeClip?.isStillImage != true && activeFx != null && (
            (activeFx.transitionIn !in VIDEO_LIVE_PREVIEWED_TRANSITIONS && activeFx.fadeInMs > 0L) ||
                (activeFx.transitionOut !in VIDEO_LIVE_PREVIEWED_TRANSITIONS && activeFx.fadeOutMs > 0L)
            )
        if (hasShaderOnlyTransition || bypassedPreviewEffects.isNotEmpty()) {
            Surface(
                color = Color(0xCC0F172A),
                contentColor = Color(0xFFBAE6FD),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp),
            ) {
                Text(
                    text = "GL FX on export",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun MainVideoTextureSurface(
    player: ExoPlayer,
    modifier: Modifier = Modifier,
) {
    // Key on `player` so every swapVideoPlayer() creates a brand-new TextureView + SurfaceTexture.
    // Reusing the same TextureView across an ExoPlayer release/create with Media3 GL VideoEffects
    // collides with the dying player's async EGLSurface teardown (EGL_BAD_NATIVE_WINDOW -> black screen).
    key(player) {
        val textureRef = remember { arrayOfNulls<TextureView>(1) }

        DisposableEffect(player) {
            onDispose {
                textureRef[0]?.let { tv -> runCatching { player.clearVideoTextureView(tv) } }
                textureRef[0] = null
            }
        }

        AndroidView(
            modifier = modifier,
            factory = { ctx ->
                TextureView(ctx).apply {
                    isOpaque = false
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    textureRef[0] = this
                    player.setVideoTextureView(this)
                }
            },
            update = { tv ->
                tv.isOpaque = false
                textureRef[0] = tv
            },
        )
    }
}

/**
 * Renders a pooled PiP ExoPlayer into a transparent [TextureView] (`isOpaque = false`) so
 * [ChromaKeyGlEffect]'s premultiplied alpha keys out green/blue backgrounds cleanly on device.
 * Deduplicates `setVideoTextureView` calls so 60 Hz playhead ticks never re-attach the surface.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun ChromaTransparentPipTexture(
    clipId: String,
    player: ExoPlayer?,
    modifier: Modifier = Modifier,
) {
    val textureRef = remember(clipId) { arrayOfNulls<TextureView>(1) }
    val boundPlayerRef = remember(clipId) { arrayOfNulls<ExoPlayer>(1) }

    DisposableEffect(clipId, player) {
        val captured = player
        val existingTv = textureRef[0]
        if (existingTv != null && boundPlayerRef[0] !== captured) {
            boundPlayerRef[0]?.clearVideoTextureView(existingTv)
            if (captured != null) captured.setVideoTextureView(existingTv)
            boundPlayerRef[0] = captured
        }
        onDispose {
            val tv = textureRef[0]
            if (tv != null && boundPlayerRef[0] === captured) {
                captured?.clearVideoTextureView(tv)
                boundPlayerRef[0] = null
            }
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = false
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                textureRef[0] = this
                if (player != null) {
                    player.setVideoTextureView(this)
                    boundPlayerRef[0] = player
                }
            }
        },
        update = { tv ->
            tv.isOpaque = false
            textureRef[0] = tv
            if (boundPlayerRef[0] !== player) {
                boundPlayerRef[0]?.clearVideoTextureView(tv)
                if (player != null) {
                    player.setVideoTextureView(tv)
                }
                boundPlayerRef[0] = player
            }
        },
    )
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun MainStillImageLayer(
    project: com.projectmediapro.core.model.Project,
    clipFilePaths: Map<String, String>,
    engine: StudioPlaybackEngine,
    playheadFlow: StateFlow<Long>,
    canvasColor: Color,
    stageWidthPx: Float,
    stageHeightPx: Float,
    modifier: Modifier = Modifier,
) {
    val playheadMs by playheadFlow.collectAsStateWithLifecycle()
    val videoWindows = remember(project) { MainTrackTimeline.windows(project.videoClips()) }
    val activeWindow = remember(videoWindows, playheadMs) {
        MainTrackTimeline.activeAt(videoWindows, playheadMs)
    }
    if (activeWindow?.clip?.isStillImage != true) return
    val activeClip = activeWindow.clip
    val imagePath = clipFilePaths[activeClip.id] ?: engine.stillImagePathFor(activeClip.id)
    val activeCrop = remember(activeClip.crop) {
        activeClip.crop?.sanitized()?.takeUnless { it.isIdentity }
    }
    val clipStartMs = activeWindow.startMs
    val clipDurMs = activeWindow.durationMs.coerceAtLeast(1L)
    val posInClipMs = (playheadMs - clipStartMs).coerceIn(0L, clipDurMs)
    val stageTrans = evaluateSafeStageTransition(activeClip, posInClipMs, clipDurMs)
    val gradeParams = remember(activeClip.visualEffects) {
        EditorPlaybackMapper.toColorGradeParams(activeClip.visualEffects)
    }
    val colorFilter = remember(gradeParams) {
        buildStillColorFilter(gradeParams)
    }
    val hasGlOnlyFx = remember(gradeParams, activeClip.visualEffects) {
        val fx = activeClip.visualEffects
        val hasGpuTransition = fx != null && (
            (fx.transitionIn !in COMPOSE_PREVIEWED_TRANSITIONS && fx.fadeInMs > 0L) ||
                (fx.transitionOut !in COMPOSE_PREVIEWED_TRANSITIONS && fx.fadeOutMs > 0L)
            )
        (gradeParams.look != StudioLook.NONE && gradeParams.lookIntensity > 0.001f) ||
            gradeParams.highlights != 0f ||
            gradeParams.shadows != 0f ||
            gradeParams.vignette > 0f ||
            gradeParams.sharpen > 0f ||
            gradeParams.filmGrain > 0f ||
            gradeParams.halation > 0f ||
            gradeParams.halftone > 0f ||
            gradeParams.flowWarp > 0f ||
            gradeParams.flowAura > 0f ||
            gradeParams.selectiveHueStrength > 0f ||
            gradeParams.crtRetro > 0f ||
            gradeParams.slitScan > 0f ||
            gradeParams.motionBlurIntensity > 0f ||
            fx?.rainGlass?.enabled == true ||
            fx?.hasGlow == true ||
            fx?.hasCustomLut == true ||
            fx?.hasCornerPin == true ||
            hasGpuTransition
    }
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = imagePath, key2 = activeCrop) {
        value = if (imagePath.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                decodeSampledBitmap(imagePath, maxDimPx = 1440, crop = activeCrop)
            }
        }
    }
    Box(
        modifier = modifier.background(canvasColor),
        contentAlignment = Alignment.Center,
    ) {
        val img = bitmap
        if (img != null) {
            val rotated90 = (activeClip.rotationDegrees % 180) != 0
            val displayW = (if (rotated90) img.height else img.width).toFloat().coerceAtLeast(1f)
            val displayH = (if (rotated90) img.width else img.height).toFloat().coerceAtLeast(1f)
            val stillMaskBitmap = remember(activeClip.mask, displayW, displayH) {
                if (activeClip.hasActiveMask) {
                    ClipMaskBitmapHelper.getOrCreateImageBitmap(
                        stack = activeClip.mask,
                        targetWidthPx = displayW,
                        targetHeightPx = displayH,
                    )
                } else {
                    null
                }
            }
            val stillMaskModifier = if (stillMaskBitmap != null) {
                Modifier
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                    .drawWithContent {
                        drawContent()
                        val imgAspect = displayW / displayH
                        val boxAspect = size.width / size.height.coerceAtLeast(1f)
                        val drawW: Float
                        val drawH: Float
                        if (imgAspect >= boxAspect) {
                            drawW = size.width
                            drawH = size.width / imgAspect
                        } else {
                            drawH = size.height
                            drawW = size.height * imgAspect
                        }
                        val left = ((size.width - drawW) * 0.5f).toInt().coerceAtLeast(0)
                        val top = ((size.height - drawH) * 0.5f).toInt().coerceAtLeast(0)
                        val right = (left + drawW.roundToInt()).coerceAtMost(size.width.roundToInt())
                        val bottom = (top + drawH.roundToInt()).coerceAtMost(size.height.roundToInt())
                        val dstW = (right - left).coerceAtLeast(1)
                        val dstH = (bottom - top).coerceAtLeast(1)
                        // Clear any 1px subpixel border outside dst so DstIn masks cleanly
                        if (top > 0) drawRect(Color.Transparent, size = androidx.compose.ui.geometry.Size(size.width, top.toFloat()), blendMode = BlendMode.Clear)
                        if (bottom < size.height) drawRect(Color.Transparent, topLeft = Offset(0f, bottom.toFloat()), size = androidx.compose.ui.geometry.Size(size.width, size.height - bottom), blendMode = BlendMode.Clear)
                        if (left > 0) drawRect(Color.Transparent, size = androidx.compose.ui.geometry.Size(left.toFloat(), size.height), blendMode = BlendMode.Clear)
                        if (right < size.width) drawRect(Color.Transparent, topLeft = Offset(right.toFloat(), 0f), size = androidx.compose.ui.geometry.Size(size.width - right, size.height), blendMode = BlendMode.Clear)
                        drawImage(
                            image = stillMaskBitmap,
                            dstOffset = IntOffset(left, top),
                            dstSize = IntSize(dstW, dstH),
                            blendMode = BlendMode.DstIn,
                        )
                    }
            } else {
                Modifier
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        rotationZ = stageTrans.rotationDegrees
                        scaleX = stageTrans.scale
                        scaleY = stageTrans.scale
                        translationX = stageTrans.translationXFraction * stageWidthPx
                        translationY = -stageTrans.translationYFraction * stageHeightPx
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(stillMaskModifier),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = img,
                        contentDescription = "Photo clip preview",
                        contentScale = ContentScale.Fit,
                        colorFilter = colorFilter,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                rotationZ = activeClip.rotationDegrees.toFloat()
                                scaleX = if (activeClip.flipHorizontal) -1f else 1f
                                scaleY = if (activeClip.flipVertical) -1f else 1f
                            },
                    )
                }
            }
        }
        if (stageTrans.lumaBurn > 0.001f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFFFA640).copy(alpha = (stageTrans.lumaBurn * 0.45f).coerceIn(0f, 0.55f))),
            )
        }
        if (stageTrans.scrimAlpha > 0.001f) {
            val scrimColor = if (stageTrans.scrimIsWhite) Color.White else Color.Black
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrimColor.copy(alpha = stageTrans.scrimAlpha)),
            )
        }
        if (hasGlOnlyFx) {
            Surface(
                color = Color(0xCC0F172A),
                contentColor = Color(0xFFBAE6FD),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp),
            ) {
                Text(
                    text = "GL FX on export",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
    }
}

private fun buildStillColorFilter(params: ColorGradeParams): ColorFilter? {
    if (params.brightness == 0f && params.contrast == 0f && params.saturation == 0f &&
        params.warmth == 0f && params.tint == 0f
    ) {
        return null
    }
    val satMatrix = ColorMatrix().apply {
        setToSaturation((1f + params.saturation).coerceIn(0f, 2f))
    }
    val contrastScale = (1f + params.contrast).coerceIn(0.2f, 2.2f)
    val baseTranslate = (1f - contrastScale) * 127.5f + params.brightness * 0.35f * 255f * contrastScale
    val redTranslate = baseTranslate + (params.warmth * 0.08f + params.tint * 0.04f) * 255f
    val greenTranslate = baseTranslate - (params.tint * 0.08f) * 255f
    val blueTranslate = baseTranslate + (-params.warmth * 0.08f + params.tint * 0.04f) * 255f
    val toneMatrix = ColorMatrix(
        floatArrayOf(
            contrastScale, 0f, 0f, 0f, redTranslate,
            0f, contrastScale, 0f, 0f, greenTranslate,
            0f, 0f, contrastScale, 0f, blueTranslate,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
    toneMatrix.timesAssign(satMatrix)
    return ColorFilter.colorMatrix(toneMatrix)
}

@Composable
private fun StaticOverlayImage(
    path: String?,
    boxWidth: Dp,
    overlayShape: RoundedCornerShape,
    borderWidthFraction: Float,
    borderColor: Color,
    blendMode: OverlayBlendMode = OverlayBlendMode.NORMAL,
    modifier: Modifier = Modifier,
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = path, key2 = blendMode) {
        value = if (path.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                decodeSampledBitmap(path, maxDimPx = 1024, blendMode = blendMode)
            }
        }
    }
    val img = bitmap
    if (img != null) {
        val ratio = (img.width.toFloat() / img.height.toFloat().coerceAtLeast(1f)).coerceIn(0.25f, 4f)
        val minEdgeDp = minOf(boxWidth, boxWidth / ratio)
        val borderDp = if (borderWidthFraction > OverlayVisualStyle.MIN_VISIBLE_FRACTION) {
            minEdgeDp * borderWidthFraction
        } else {
            0.dp
        }
        Box(
            modifier = modifier
                .aspectRatio(ratio)
                .clip(overlayShape)
                .then(
                    if (borderDp > 0.dp) {
                        Modifier.border(borderDp, borderColor, overlayShape)
                    } else {
                        Modifier
                    },
                ),
        ) {
            Image(
                bitmap = img,
                contentDescription = "Overlay image",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun decodeSampledBitmap(
    path: String,
    maxDimPx: Int,
    crop: ClipCrop? = null,
    blendMode: OverlayBlendMode = OverlayBlendMode.NORMAL,
): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sampleSize = 1
    while (bounds.outWidth / sampleSize > maxDimPx || bounds.outHeight / sampleSize > maxDimPx) {
        sampleSize *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    val raw = BitmapFactory.decodeFile(path, opts) ?: return null
    val oriented = applyExifOrientation(path, raw)
    val cropped = if (crop != null) applyNormalizedCrop(oriented, crop) else oriented
    val finalBitmap = if (blendMode != OverlayBlendMode.NORMAL) {
        applyOverlayBlendMode(cropped, blendMode).also {
            if (it !== cropped && !cropped.isRecycled) cropped.recycle()
        }
    } else {
        cropped
    }
    return finalBitmap.asImageBitmap()
}

private fun applyOverlayBlendMode(src: Bitmap, mode: OverlayBlendMode): Bitmap {
    if (mode == OverlayBlendMode.NORMAL) return src
    return try {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            pixels[i] = OverlayVisualStyle.transformPixel(pixels[i], mode)
        }
        val out = if (src.isMutable && src.config == Bitmap.Config.ARGB_8888) {
            src
        } else {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        out
    } catch (_: OutOfMemoryError) {
        src
    }
}

private fun applyNormalizedCrop(bitmap: Bitmap, crop: ClipCrop): Bitmap {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 1 || h <= 1) return bitmap
    val safeLeft = crop.left.coerceIn(0f, 0.95f)
    val safeTop = crop.top.coerceIn(0f, 0.95f)
    val left = (safeLeft * w).roundToInt().coerceIn(0, w - 1)
    val top = (safeTop * h).roundToInt().coerceIn(0, h - 1)
    val right = (crop.right.coerceIn(safeLeft + 0.05f, 1f) * w).roundToInt().coerceIn(left + 1, w)
    val bottom = (crop.bottom.coerceIn(safeTop + 0.05f, 1f) * h).roundToInt().coerceIn(top + 1, h)
    val cropW = (right - left).coerceAtLeast(1)
    val cropH = (bottom - top).coerceAtLeast(1)
    if (left == 0 && top == 0 && cropW == w && cropH == h) return bitmap
    return runCatching {
        val cropped = Bitmap.createBitmap(bitmap, left, top, cropW, cropH)
        if (cropped !== bitmap) bitmap.recycle()
        cropped
    }.getOrDefault(bitmap)
}

private fun applyExifOrientation(path: String, bitmap: Bitmap): Bitmap {
    val orientation = runCatching {
        ExifInterface(path).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.postRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.postRotate(270f)
            matrix.postScale(-1f, 1f)
        }
        else -> return bitmap
    }
    return runCatching {
        val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (transformed !== bitmap) bitmap.recycle()
        transformed
    }.getOrDefault(bitmap)
}

// Transitions whose primary motion/scrim/flash preview in Compose (export adds directional/radial
// blur and edge mirroring where applicable).
private val COMPOSE_PREVIEWED_TRANSITIONS: Set<ClipTransition> = setOf(
    ClipTransition.NONE,
    ClipTransition.FADE_BLACK,
    ClipTransition.FADE_WHITE,
    ClipTransition.ZOOM_IN,
    ClipTransition.ZOOM_OUT,
    ClipTransition.WHIP_LEFT,
    ClipTransition.WHIP_RIGHT,
    ClipTransition.SLIDE_UP,
    ClipTransition.SLIDE_DOWN,
    ClipTransition.SPIN_CW,
    ClipTransition.SPIN_CCW,
    ClipTransition.FLASH_ZOOM,
    ClipTransition.LUMA_BURN,
)

// Video clips also preview MORPH_CUT live via MorphCutGlEffect unless bypassed in bypassedPreviewEffects.
private val VIDEO_LIVE_PREVIEWED_TRANSITIONS: Set<ClipTransition> =
    COMPOSE_PREVIEWED_TRANSITIONS + ClipTransition.MORPH_CUT

private data class SafeStageTransition(
    val scale: Float = 1f,
    val rotationDegrees: Float = 0f,
    val translationXFraction: Float = 0f,
    val translationYFraction: Float = 0f,
    val scrimAlpha: Float = 0f,
    val scrimIsWhite: Boolean = false,
    val lumaBurn: Float = 0f,
) {
    companion object {
        val IDENTITY = SafeStageTransition()
    }
}

private fun evaluateSafeStageTransition(
    clip: Clip?,
    posInClipMs: Long,
    durMs: Long,
): SafeStageTransition {
    if (clip == null) return SafeStageTransition.IDENTITY
    val fx = clip.visualEffects
    val base = if (fx?.hasGradeTransitions == true) {
        fx.transitionTransformAt(posInClipMs, durMs)
    } else {
        ClipTransitionTransform.IDENTITY
    }
    val animTrans = clip.animation?.takeIf { !it.isIdentity }?.let {
        ClipAnimationEvaluator.toVideoTransitionTransform(
            ClipAnimationEvaluator.evaluate(it, posInClipMs, durMs),
        )
    } ?: ClipTransitionTransform.IDENTITY
    val combined = base.combine(animTrans)
    return SafeStageTransition(
        scale = safeFinite(combined.scale, 1f).coerceIn(0.05f, 10f),
        rotationDegrees = safeFinite(combined.rotationDegrees, 0f),
        translationXFraction = safeFinite(combined.translationXFraction, 0f).coerceIn(-4f, 4f),
        translationYFraction = safeFinite(combined.translationYFraction, 0f).coerceIn(-4f, 4f),
        scrimAlpha = safeFinite(combined.scrimAlpha, 0f).coerceIn(0f, 1f),
        scrimIsWhite = combined.scrimIsWhite,
        lumaBurn = safeFinite(combined.lumaBurn, 0f).coerceIn(0f, 1f),
    )
}

private fun safeFinite(value: Float, fallback: Float = 0f): Float =
    if (value.isFinite()) value else fallback

private data class PreviewClipWindow(
    val clip: Clip,
    val startMs: Long,
    val endMs: Long,
    val durationMs: Long,
)
