package com.projectmediapro.app.editor

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.projectmediapro.app.R
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipAnimationConfig
import com.projectmediapro.core.model.ClipAnimationEvaluator
import com.projectmediapro.core.model.ClipInAnimation
import com.projectmediapro.core.model.ClipLoopAnimation
import com.projectmediapro.core.model.ClipOutAnimation
import com.projectmediapro.core.model.TimelineSanitizer
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.delay

/**
 * Dark-studio sheet for configuring In / Out / Loop clip animation presets with
 * a live 60 FPS mini-preview stage powered by [ClipAnimationEvaluator].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ClipAnimationSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val clipDurationMs = TimelineSanitizer.effectiveDurationMs(clip).coerceAtLeast(200L)
    val initial = remember(clip.id, clip.animation) {
        (clip.animation ?: ClipAnimationConfig()).sanitized(clipDurationMs)
    }

    var activeTab by remember(clip.id) { mutableIntStateOf(0) } // 0 = In, 1 = Out, 2 = Loop
    var inPreset by remember(clip.id, clip.animation) { mutableStateOf(initial.inPreset) }
    var inDurationMs by remember(clip.id, clip.animation) { mutableFloatStateOf(initial.inDurationMs.toFloat()) }
    var outPreset by remember(clip.id, clip.animation) { mutableStateOf(initial.outPreset) }
    var outDurationMs by remember(clip.id, clip.animation) { mutableFloatStateOf(initial.outDurationMs.toFloat()) }
    var loopPreset by remember(clip.id, clip.animation) { mutableStateOf(initial.loopPreset) }
    var loopSpeed by remember(clip.id, clip.animation) { mutableFloatStateOf(initial.loopSpeed) }
    var loopIntensity by remember(clip.id, clip.animation) { mutableFloatStateOf(initial.loopIntensity) }

    val draftConfig = ClipAnimationConfig(
        inPreset = inPreset,
        inDurationMs = inDurationMs.roundToLong(),
        outPreset = outPreset,
        outDurationMs = outDurationMs.roundToLong(),
        loopPreset = loopPreset,
        loopSpeed = loopSpeed,
        loopIntensity = loopIntensity,
    ).sanitized(clipDurationMs)

    val previewCycleMs = clipDurationMs.coerceIn(1_400L, 2_800L)
    var previewPosMs by remember(clip.id) { mutableLongStateOf(0L) }
    val hasAnyPreset = !draftConfig.isIdentity
    LaunchedEffect(inPreset, outPreset, loopPreset, hasAnyPreset) {
        if (!hasAnyPreset) {
            previewPosMs = 0L
            return@LaunchedEffect
        }
        val startedAt = SystemClock.elapsedRealtime()
        while (true) {
            val elapsed = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            previewPosMs = elapsed % previewCycleMs
            delay(16L)
        }
    }

    val previewTf = ClipAnimationEvaluator.evaluate(
        config = draftConfig,
        positionInClipMs = previewPosMs,
        clipDurationMs = previewCycleMs,
    )
    val maxSingleDurationMs = clipDurationMs.coerceIn(ClipAnimationConfig.MIN_IN_OUT_MS, ClipAnimationConfig.MAX_IN_OUT_MS)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SheetHeaderRow(
            title = stringResource(R.string.editor_animation_title),
            onDismiss = onDismiss,
        )

        // Live 60 FPS animated mini-preview card
        val previewShiftXPx = with(LocalDensity.current) { 72.dp.toPx() }
        val previewShiftYPx = with(LocalDensity.current) { 38.dp.toPx() }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(108.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF0B1120), Color(0xFF151E32), Color(0xFF090D16)),
                    ),
                )
                .border(1.dp, Color(0xFF283548), RoundedCornerShape(14.dp))
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                color = Color(0xFF1E293B),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .size(width = 128.dp, height = 56.dp)
                    .graphicsLayer {
                        scaleX = previewTf.scale
                        scaleY = previewTf.scale
                        translationX = previewTf.translationXFraction * previewShiftXPx
                        translationY = previewTf.translationYFraction * previewShiftYPx
                        rotationZ = previewTf.rotationDegrees
                        alpha = previewTf.opacity
                    }
                    .border(1.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = clip.textContent.takeIf { it.isNotBlank() }?.take(12)
                            ?: stringResource(R.string.editor_animation_preview_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFF8FAFC),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 3-tab selector: In / Out / Loop
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val tabs = listOf(
                Triple(0, stringResource(R.string.editor_animation_tab_in), inPreset != ClipInAnimation.NONE),
                Triple(1, stringResource(R.string.editor_animation_tab_out), outPreset != ClipOutAnimation.NONE),
                Triple(2, stringResource(R.string.editor_animation_tab_loop), loopPreset != ClipLoopAnimation.NONE),
            )
            val activeStateText = stringResource(R.string.editor_animation_tab_active)
            for ((index, label, isActive) in tabs) {
                FilterChip(
                    selected = activeTab == index,
                    onClick = { activeTab = index },
                    label = {
                        Text(
                            text = label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .semantics {
                            if (isActive) stateDescription = activeStateText
                        },
                )
            }
        }

        when (activeTab) {
            0 -> {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (preset in ClipInAnimation.entries) {
                        FilterChip(
                            selected = inPreset == preset,
                            onClick = { inPreset = preset },
                            label = { Text(inPresetLabel(preset), maxLines = 1) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
                if (inPreset != ClipInAnimation.NONE) {
                    LabeledSlider(
                        label = stringResource(R.string.editor_animation_in_duration),
                        valueText = String.format(Locale.US, "%.2fs", draftConfig.inDurationMs / 1_000f),
                        value = draftConfig.inDurationMs.toFloat().coerceIn(
                            ClipAnimationConfig.MIN_IN_OUT_MS.toFloat(),
                            maxSingleDurationMs.toFloat(),
                        ),
                        range = ClipAnimationConfig.MIN_IN_OUT_MS.toFloat()..maxSingleDurationMs.toFloat(),
                        onValueChange = { inDurationMs = it },
                    )
                }
            }

            1 -> {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (preset in ClipOutAnimation.entries) {
                        FilterChip(
                            selected = outPreset == preset,
                            onClick = { outPreset = preset },
                            label = { Text(outPresetLabel(preset), maxLines = 1) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
                if (outPreset != ClipOutAnimation.NONE) {
                    LabeledSlider(
                        label = stringResource(R.string.editor_animation_out_duration),
                        valueText = String.format(Locale.US, "%.2fs", draftConfig.outDurationMs / 1_000f),
                        value = draftConfig.outDurationMs.toFloat().coerceIn(
                            ClipAnimationConfig.MIN_IN_OUT_MS.toFloat(),
                            maxSingleDurationMs.toFloat(),
                        ),
                        range = ClipAnimationConfig.MIN_IN_OUT_MS.toFloat()..maxSingleDurationMs.toFloat(),
                        onValueChange = { outDurationMs = it },
                    )
                }
            }

            else -> {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (preset in ClipLoopAnimation.entries) {
                        FilterChip(
                            selected = loopPreset == preset,
                            onClick = { loopPreset = preset },
                            label = { Text(loopPresetLabel(preset), maxLines = 1) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
                if (loopPreset != ClipLoopAnimation.NONE) {
                    if (loopPreset != ClipLoopAnimation.KEN_BURNS) {
                        LabeledSlider(
                            label = stringResource(R.string.editor_animation_loop_speed),
                            valueText = String.format(Locale.US, "%.2fx", loopSpeed),
                            value = loopSpeed,
                            range = ClipAnimationConfig.MIN_LOOP_SPEED..ClipAnimationConfig.MAX_LOOP_SPEED,
                            onValueChange = { loopSpeed = it },
                        )
                    }
                    LabeledSlider(
                        label = stringResource(R.string.editor_animation_loop_intensity),
                        valueText = "${(loopIntensity * 100f).roundToInt()}%",
                        value = loopIntensity,
                        range = ClipAnimationConfig.MIN_LOOP_INTENSITY..ClipAnimationConfig.MAX_LOOP_INTENSITY,
                        onValueChange = { loopIntensity = it },
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = {
                    inPreset = ClipInAnimation.NONE
                    outPreset = ClipOutAnimation.NONE
                    loopPreset = ClipLoopAnimation.NONE
                    onEvent(EditorEvent.ApplyClipAnimation(null))
                    onDismiss()
                },
                enabled = !draftConfig.isIdentity || clip.hasActiveAnimation,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.editor_animation_clear), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Button(
                onClick = {
                    onEvent(EditorEvent.ApplyClipAnimation(draftConfig.takeUnless { it.isIdentity }))
                    onDismiss()
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.editor_animation_apply), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun inPresetLabel(preset: ClipInAnimation): String = stringResource(
    when (preset) {
        ClipInAnimation.NONE -> R.string.editor_anim_none
        ClipInAnimation.FADE_IN -> R.string.editor_anim_in_fade
        ClipInAnimation.POP_IN -> R.string.editor_anim_in_pop
        ClipInAnimation.SLIDE_UP -> R.string.editor_anim_in_slide_up
        ClipInAnimation.SLIDE_LEFT -> R.string.editor_anim_in_slide_left
        ClipInAnimation.ZOOM_IN -> R.string.editor_anim_in_zoom
        ClipInAnimation.SWING_IN -> R.string.editor_anim_in_swing
        ClipInAnimation.SPRING_POP -> R.string.editor_anim_in_spring_pop
        ClipInAnimation.ELASTIC_DROP -> R.string.editor_anim_in_elastic_drop
        ClipInAnimation.WHIP_SPRING -> R.string.editor_anim_in_whip_spring
    },
)

@Composable
private fun outPresetLabel(preset: ClipOutAnimation): String = stringResource(
    when (preset) {
        ClipOutAnimation.NONE -> R.string.editor_anim_none
        ClipOutAnimation.FADE_OUT -> R.string.editor_anim_out_fade
        ClipOutAnimation.POP_OUT -> R.string.editor_anim_out_pop
        ClipOutAnimation.SLIDE_DOWN -> R.string.editor_anim_out_slide_down
        ClipOutAnimation.SLIDE_RIGHT -> R.string.editor_anim_out_slide_right
        ClipOutAnimation.ZOOM_OUT -> R.string.editor_anim_out_zoom
        ClipOutAnimation.SWING_OUT -> R.string.editor_anim_out_swing
        ClipOutAnimation.SPRING_OUT -> R.string.editor_anim_out_spring_out
        ClipOutAnimation.ELASTIC_DROP_OUT -> R.string.editor_anim_out_elastic_drop
        ClipOutAnimation.WHIP_SPRING_OUT -> R.string.editor_anim_out_whip_spring
    },
)

@Composable
private fun loopPresetLabel(preset: ClipLoopAnimation): String = stringResource(
    when (preset) {
        ClipLoopAnimation.NONE -> R.string.editor_anim_none
        ClipLoopAnimation.FLOAT -> R.string.editor_anim_loop_float
        ClipLoopAnimation.PULSE -> R.string.editor_anim_loop_pulse
        ClipLoopAnimation.SWAY -> R.string.editor_anim_loop_sway
        ClipLoopAnimation.SHAKE -> R.string.editor_anim_loop_shake
        ClipLoopAnimation.BOUNCE -> R.string.editor_anim_loop_bounce
        ClipLoopAnimation.KEN_BURNS -> R.string.editor_anim_loop_ken_burns
        ClipLoopAnimation.HEARTBEAT -> R.string.editor_anim_loop_heartbeat
        ClipLoopAnimation.ORBIT -> R.string.editor_anim_loop_orbit
    },
)
