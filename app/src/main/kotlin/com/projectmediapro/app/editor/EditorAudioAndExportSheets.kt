package com.projectmediapro.app.editor

import java.util.Locale
import com.projectmediapro.app.playback.dsp.NeuralVoiceDenoiserRegistry

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectmediapro.app.data.media.DubSegment
import com.projectmediapro.app.data.media.OfflineVoiceDubEngine
import com.projectmediapro.app.data.media.OfflineVoiceDubMath
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.media.VoiceDubPreset
import com.projectmediapro.app.data.media.VoiceoverRecorder
import com.projectmediapro.core.designsystem.theme.MediaProTimecodeLargeStyle
import com.projectmediapro.core.model.AudioEnhanceConfig
import com.projectmediapro.core.model.AudioEqPreset
import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.core.model.CanvasBackground
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.SilenceDetectionConfig
import com.projectmediapro.core.model.SilenceDetectionMode
import com.projectmediapro.core.model.ExportBitrate
import com.projectmediapro.core.model.ExportFrameRate
import com.projectmediapro.core.model.ExportQuality
import com.projectmediapro.core.model.MuffledSweepConfig
import com.projectmediapro.core.model.MuffledSweepMode
import com.projectmediapro.core.model.TimeFormat
import com.projectmediapro.core.model.TimelineRangeSlicer
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.timelineDurationMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Audio Studio sheet: Volume 0–100%, Boost 1x–4x (soft-knee limiter protected),
 * Fade In/Out, EQ Presets, Noise Gate, Auto-Duck Music, and Muffled Audio Sweep
 * (OFF / INTRO / MIDDLE / FULL / CUSTOM window + Float cutoffHz).
 */
@Composable
internal fun VolumeSheet(
    clip: Clip,
    isAudioTrack: Boolean = true,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val initEnhance = clip.audioEnhance ?: AudioEnhanceConfig()
    val initSweep = initEnhance.muffledSweep ?: MuffledSweepConfig()
    val clipDurMs = TimelineSanitizer.effectiveDurationMs(clip).coerceAtLeast(1_000L)

    var volume by remember(clip.id) { mutableFloatStateOf(clip.volume) }
    var audioBoost by remember(clip.id) { mutableFloatStateOf(clip.audioBoost) }
    var fadeInMs by remember(clip.id) { mutableLongStateOf(clip.audioFadeInMs) }
    var fadeOutMs by remember(clip.id) { mutableLongStateOf(clip.audioFadeOutMs) }
    var eqPreset by remember(clip.id) { mutableStateOf(initEnhance.eqPreset) }
    var voiceDenoise by remember(clip.id) { mutableFloatStateOf(initEnhance.sanitized().voiceDenoiseStrength) }
    var pitchSemitones by remember(clip.id) { mutableFloatStateOf(initEnhance.sanitized().pitchSemitones) }
    var formantPreserve by remember(clip.id) { mutableStateOf(initEnhance.formantPreserve) }
    var noiseGate by remember(clip.id) { mutableStateOf(initEnhance.noiseGateEnabled) }
    var autoDuck by remember(clip.id) { mutableStateOf(initEnhance.autoDuckMusicEnabled) }
    var sweepMode by remember(clip.id) { mutableStateOf(initSweep.mode) }
    var sweepStartMs by remember(clip.id) {
        mutableLongStateOf(initSweep.startMs.coerceIn(0L, clipDurMs))
    }
    var sweepEndMs by remember(clip.id) {
        mutableLongStateOf(initSweep.endMs.coerceIn(initSweep.startMs.coerceIn(0L, clipDurMs), clipDurMs))
    }
    var sweepCutoffHz by remember(clip.id) { mutableFloatStateOf(initSweep.cutoffHz) }
    var eqBandsDb by remember(clip.id) {
        val initBands = initEnhance.safeEqBandsDb
        mutableStateOf(
            if (initBands.size == AudioEnhanceConfig.GRAPHIC_EQ_BAND_COUNT) {
                initBands
            } else {
                List(AudioEnhanceConfig.GRAPHIC_EQ_BAND_COUNT) { 0f }
            },
        )
    }
    var compressorStrength by remember(clip.id) { mutableFloatStateOf(initEnhance.safeCompressorStrength) }
    var loudnessNormalize by remember(clip.id) { mutableStateOf(initEnhance.loudnessNormalizeEnabled) }
    var stereoWidth by remember(clip.id) { mutableFloatStateOf(initEnhance.safeStereoWidth) }
    var showProDsp by remember(clip.id) {
        mutableStateOf(
            initEnhance.hasActiveGraphicEq ||
                initEnhance.safeCompressorStrength > 0.001f ||
                initEnhance.loudnessNormalizeEnabled ||
                kotlin.math.abs(initEnhance.safeStereoWidth - 1f) > 0.01f,
        )
    }

    fun buildEnhance(): AudioEnhanceConfig {
        val clampedStart = sweepStartMs.coerceIn(0L, clipDurMs)
        val clampedEnd = sweepEndMs.coerceIn(clampedStart, clipDurMs)
        val activeEq = if (eqBandsDb.any { kotlin.math.abs(it) > 0.05f }) eqBandsDb else emptyList()
        return AudioEnhanceConfig(
            eqPreset = eqPreset,
            noiseGateEnabled = noiseGate,
            autoDuckMusicEnabled = autoDuck,
            voiceDenoiseStrength = voiceDenoise,
            pitchSemitones = pitchSemitones,
            formantPreserve = formantPreserve,
            eqBandsDb = activeEq,
            compressorStrength = compressorStrength,
            loudnessNormalizeEnabled = loudnessNormalize,
            stereoWidth = stereoWidth,
            muffledSweep = MuffledSweepConfig(
                mode = sweepMode,
                startMs = clampedStart,
                endMs = clampedEnd,
                cutoffHz = sweepCutoffHz.roundToInt().toFloat(),
                transitionMs = initSweep.transitionMs,
            ),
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
        SheetHeaderRow(title = "Audio Studio", onDismiss = onDismiss)

        LabeledSlider(
            label = "Volume",
            valueText = "${(volume * 100f).roundToInt()}%",
            value = volume,
            range = 0f..1f,
            onValueChange = {
                volume = it
                if (it < 1f) audioBoost = 1f
            },
        )
        LabeledSlider(
            label = "Loudness Boost (Soft-Knee Limiter)",
            valueText = "${(audioBoost * 100f).roundToInt()}%",
            value = audioBoost,
            range = 1f..4f,
            onValueChange = {
                audioBoost = it
                if (it > 1f) volume = 1f
            },
        )
        LabeledSlider(
            label = "Fade In",
            valueText = TimeFormat.standard(fadeInMs),
            value = fadeInMs.toFloat(),
            range = 0f..5_000f,
            onValueChange = { fadeInMs = it.toLong() },
        )
        LabeledSlider(
            label = "Fade Out",
            valueText = TimeFormat.standard(fadeOutMs),
            value = fadeOutMs.toFloat(),
            range = 0f..5_000f,
            onValueChange = { fadeOutMs = it.toLong() },
        )

        Text("EQ Preset", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = AudioEqPreset.entries, key = { it.name }) { preset ->
                FilterChip(
                    selected = eqPreset == preset,
                    onClick = { eqPreset = preset },
                    label = { Text(preset.name.replace('_', ' ')) },
                )
            }
        }

        Text("Offline Voice Denoise", style = MaterialTheme.typography.labelMedium)
        val neuralDenoiseReady by NeuralVoiceDenoiserRegistry.modelAvailable.collectAsStateWithLifecycle()
        Text(
            text = if (neuralDenoiseReady) {
                "Engine: GTCRN Neural ONNX (0.5 MB) · 1:1 Preview & Export"
            } else {
                "Engine: C++17 Spectral · Install GTCRN (0.5 MB) in Settings for Neural AI"
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (neuralDenoiseReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val denoisePresets = remember {
            listOf(
                "Off" to 0f,
                "Light" to 0.35f,
                "Studio" to 0.70f,
                "Heavy" to 0.95f,
            )
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = denoisePresets, key = { it.first }) { (label, level) ->
                FilterChip(
                    selected = kotlin.math.abs(voiceDenoise - level) < 0.04f,
                    onClick = { voiceDenoise = level },
                    label = { Text(label) },
                )
            }
        }
        LabeledSlider(
            label = "Denoise Strength",
            valueText = "${(voiceDenoise * 100f).roundToInt()}%",
            value = voiceDenoise,
            range = 0f..1f,
            onValueChange = { voiceDenoise = it },
        )

        Text("Pitch & Formant Shift", style = MaterialTheme.typography.labelMedium)
        val pitchPresets = remember {
            listOf(
                "-5 st" to -5f,
                "-2 st" to -2f,
                "0 st" to 0f,
                "+2 st" to 2f,
                "+5 st" to 5f,
                "+7 st" to 7f,
            )
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = pitchPresets, key = { it.first }) { (label, semi) ->
                FilterChip(
                    selected = kotlin.math.abs(pitchSemitones - semi) < 0.25f,
                    onClick = { pitchSemitones = semi },
                    label = { Text(label) },
                )
            }
        }
        LabeledSlider(
            label = "Pitch Shift",
            valueText = String.format(Locale.US, "%+.1f st", pitchSemitones),
            value = pitchSemitones,
            range = -12f..12f,
            onValueChange = { pitchSemitones = (it * 2f).roundToInt() / 2f },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Preserve Voice Formants", style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = "Prevents chipmunk or monster voice tone when shifting pitch",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = formantPreserve, onCheckedChange = { formantPreserve = it })
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Noise Gate", style = MaterialTheme.typography.bodyMedium)
            Switch(checked = noiseGate, onCheckedChange = { noiseGate = it })
        }
        if (isAudioTrack) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Auto-Duck Music Under Speech", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = autoDuck, onCheckedChange = { autoDuck = it })
            }
        }

        Text("Muffled Audio Sweep", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = MuffledSweepMode.entries, key = { it.name }) { mode ->
                FilterChip(
                    selected = sweepMode == mode,
                    onClick = { sweepMode = mode },
                    label = { Text(mode.name) },
                )
            }
        }

        if (sweepMode != MuffledSweepMode.OFF) {
            LabeledSlider(
                label = "Low-Pass Cutoff",
                valueText = "${sweepCutoffHz.roundToInt()} Hz",
                value = sweepCutoffHz,
                range = 250f..1_600f,
                onValueChange = { sweepCutoffHz = it },
            )
        }
        if (sweepMode == MuffledSweepMode.CUSTOM) {
            LabeledSlider(
                label = "Custom Window Start",
                valueText = TimeFormat.standard(sweepStartMs),
                value = sweepStartMs.toFloat(),
                range = 0f..clipDurMs.toFloat(),
                onValueChange = {
                    sweepStartMs = it.toLong().coerceIn(0L, clipDurMs)
                    if (sweepEndMs < sweepStartMs) sweepEndMs = sweepStartMs
                },
            )
            LabeledSlider(
                label = "Custom Window End",
                valueText = TimeFormat.standard(sweepEndMs),
                value = sweepEndMs.toFloat(),
                range = 0f..clipDurMs.toFloat(),
                onValueChange = {
                    sweepEndMs = it.toLong().coerceIn(sweepStartMs, clipDurMs)
                },
            )
        }

        HorizontalDivider()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Pro Mastering DSP", style = MaterialTheme.typography.labelMedium)
                Text(
                    text = "10-Band EQ, Compressor, Loudness Normalizer & Stereo Width",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { showProDsp = !showProDsp }) {
                Text(if (showProDsp) "Hide" else "Show")
            }
        }
        if (showProDsp) {
            LabeledSlider(
                label = "Dynamic Compressor",
                valueText = "${(compressorStrength * 100f).roundToInt()}%",
                value = compressorStrength,
                range = 0f..1f,
                onValueChange = { compressorStrength = it },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Loudness Normalizer (-14 LUFS)", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "Auto-levels quiet and loud dialogue without pumping silence",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = loudnessNormalize, onCheckedChange = { loudnessNormalize = it })
            }
            LabeledSlider(
                label = "Stereo Width",
                valueText = "${(stereoWidth * 100f).roundToInt()}%",
                value = stereoWidth,
                range = 0f..AudioEnhanceConfig.MAX_STEREO_WIDTH,
                onValueChange = { stereoWidth = (it * 20f).roundToInt() / 20f },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("10-Band Graphic EQ", style = MaterialTheme.typography.labelMedium)
                TextButton(
                    onClick = { eqBandsDb = List(AudioEnhanceConfig.GRAPHIC_EQ_BAND_COUNT) { 0f } },
                ) {
                    Text("Flat Reset")
                }
            }
            AudioEnhanceConfig.GRAPHIC_EQ_LABELS.forEachIndexed { idx, freqLabel ->
                val bandDb = eqBandsDb.getOrElse(idx) { 0f }
                LabeledSlider(
                    label = "$freqLabel Hz",
                    valueText = String.format(Locale.US, "%+.1f dB", bandDb),
                    value = bandDb,
                    range = -AudioEnhanceConfig.MAX_EQ_BAND_DB..AudioEnhanceConfig.MAX_EQ_BAND_DB,
                    onValueChange = { raw ->
                        val snapped = (raw * 2f).roundToInt() / 2f
                        eqBandsDb = eqBandsDb.toMutableList().also { list ->
                            if (idx < list.size) list[idx] = snapped
                        }
                    },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onEvent(EditorEvent.ToggleSelectedMute) },
                modifier = Modifier.weight(1f),
            ) {
                Text(if (clip.muted) "Unmute" else "Mute")
            }
            OutlinedButton(
                onClick = {
                    onEvent(
                        EditorEvent.ApplyVolumeToAll(
                            volume = volume,
                            audioBoost = audioBoost,
                            fadeInMs = fadeInMs,
                            fadeOutMs = fadeOutMs,
                            audioEnhance = buildEnhance(),
                        ),
                    )
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Apply All")
            }
            Button(
                onClick = {
                    onEvent(
                        EditorEvent.ApplyVolume(
                            volume = volume,
                            audioBoost = audioBoost,
                            fadeInMs = fadeInMs,
                            fadeOutMs = fadeOutMs,
                            audioEnhance = buildEnhance(),
                        ),
                    )
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Apply")
            }
        }
    }
}

/**
 * Interactive offline Silence Cut sheet.
 * Buffers threshold & min-silence sliders locally and triggers PCM re-segmentation only on
 * `onValueChangeFinished` so dragging stays 60 FPS smooth on the main thread.
 */
@Composable
internal fun SilenceCutSheet(
    loaded: EditorUiState.Loaded,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val scan = loaded.silenceScan
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(title = "Auto-Cut Silences", onDismiss = onDismiss)

        if (scan == null || scan.isScanning) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(vertical = 16.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                Text("Scanning audio waveform offline...")
            }
        } else {
            var localThreshold by remember(scan.clipId, scan.thresholdDb) { mutableFloatStateOf(scan.thresholdDb) }
            var localMinMs by remember(scan.clipId, scan.minSilenceMs) { mutableLongStateOf(scan.minSilenceMs) }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = scan.detectionMode == SilenceDetectionMode.SMART_SPEECH,
                    onClick = { onEvent(EditorEvent.UpdateSilenceDetectionMode(SilenceDetectionMode.SMART_SPEECH)) },
                    label = { Text("Smart Speech") },
                )
                FilterChip(
                    selected = scan.detectionMode == SilenceDetectionMode.MANUAL_DB,
                    onClick = { onEvent(EditorEvent.UpdateSilenceDetectionMode(SilenceDetectionMode.MANUAL_DB)) },
                    label = { Text("Manual dB") },
                )
            }
            if (scan.detectionMode == SilenceDetectionMode.SMART_SPEECH) {
                val statusText = if (scan.usedSileroVad) {
                    "AI Speech VAD active — ignores fan, AC, and background noise"
                } else {
                    val autoDb = (scan.detectedNoiseFloorDb ?: scan.thresholdDb).roundToInt()
                    "Auto Gate ($autoDb dB) — adapts to room tone automatically"
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LabeledSlider(
                    label = "Silence Threshold",
                    valueText = "${localThreshold.roundToInt()} dB",
                    value = localThreshold,
                    range = -50f..-18f,
                    onValueChange = { localThreshold = it },
                    onValueChangeFinished = { onEvent(EditorEvent.UpdateSilenceThreshold(localThreshold)) },
                )
            }
            LabeledSlider(
                label = "Minimum Silence Length",
                valueText = "$localMinMs ms",
                value = localMinMs.toFloat(),
                range = SilenceDetectionConfig.MIN_SILENCE_MS_FLOOR.toFloat()..2_500f,
                onValueChange = { localMinMs = it.toLong() },
                onValueChangeFinished = { onEvent(EditorEvent.UpdateMinSilenceMs(localMinMs)) },
            )
            Text(
                text = "Found ${scan.segments.size} silent gap(s) — tap to toggle removal",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items = scan.segments, key = { it.id }) { seg ->
                    FilterChip(
                        selected = seg.selected,
                        onClick = { onEvent(EditorEvent.ToggleSilenceSegment(seg.id)) },
                        label = { Text("${TimeFormat.standard(seg.startMs)}–${TimeFormat.standard(seg.endMs)}") },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Seamless Morph Cut",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "Blend jump cuts with optical-flow morph + smooth audio seam",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = scan.applyMorphCut,
                    onCheckedChange = { onEvent(EditorEvent.ToggleSilenceMorphCut(it)) },
                )
            }
            if (scan.applyMorphCut) {
                var draftMorphMs by remember {
                    mutableFloatStateOf(scan.morphCutDurationMs.toFloat())
                }
                LaunchedEffect(scan.morphCutDurationMs) {
                    val currentSnapped = ((draftMorphMs / 10f).roundToInt() * 10L)
                        .coerceIn(ClipVisualEffects.MIN_MORPH_CUT_MS, ClipVisualEffects.MAX_MORPH_CUT_MS)
                    if (currentSnapped != scan.morphCutDurationMs) {
                        draftMorphMs = scan.morphCutDurationMs.toFloat()
                    }
                }
                LabeledSlider(
                    label = "Morph Cut Duration",
                    valueText = "${draftMorphMs.roundToInt()} ms",
                    value = draftMorphMs,
                    range = ClipVisualEffects.MIN_MORPH_CUT_MS.toFloat()..ClipVisualEffects.MAX_MORPH_CUT_MS.toFloat(),
                    onValueChange = {
                        draftMorphMs = it
                        val snapped = ((it / 10f).roundToInt() * 10L)
                            .coerceIn(ClipVisualEffects.MIN_MORPH_CUT_MS, ClipVisualEffects.MAX_MORPH_CUT_MS)
                        if (snapped != scan.morphCutDurationMs) {
                            onEvent(EditorEvent.UpdateSilenceMorphCutMs(snapped))
                        }
                    },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        onEvent(EditorEvent.CancelSilenceScan)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = { onEvent(EditorEvent.ApplySilenceCut) },
                    enabled = scan.segments.any { it.selected },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = if (scan.applyMorphCut) "Morph Cut" else "Cut Silences",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Full offline Voiceover recorder sheet with `RECORD_AUDIO` runtime permission request,
 * live elapsed timer, and direct insertion onto the positioned Voiceover lane at [playheadFlow].
 */
@Composable
internal fun VoiceoverSheet(
    projectId: String,
    playheadFlow: StateFlow<Long>,
    mediaStorage: ProjectMediaStorage,
    newVoiceoverRecorder: ((String) -> VoiceoverRecorder)?,
    captionDocument: CaptionDocument? = null,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
    onDismissLockedChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playheadMs by playheadFlow.collectAsStateWithLifecycle()
    var isRecording by remember { mutableStateOf(false) }
    var isTransitioning by remember { mutableStateOf(false) }
    var recordStartTimelineMs by remember { mutableLongStateOf(playheadMs) }
    var elapsedMs by remember { mutableLongStateOf(0L) }
    var permissionDenied by remember { mutableStateOf(false) }
    var recorderError by remember { mutableStateOf<String?>(null) }
    var activeRecorder by remember { mutableStateOf<VoiceoverRecorder?>(null) }
    var dubMode by remember { mutableStateOf(false) }
    var dubRate by remember { mutableFloatStateOf(VoiceDubPreset.NATURAL.speechRate) }
    var dubPitch by remember { mutableFloatStateOf(VoiceDubPreset.NATURAL.pitch) }
    var customScript by remember { mutableStateOf("") }
    var isSynthesizingDub by remember { mutableStateOf(false) }
    var dubJob by remember { mutableStateOf<Job?>(null) }
    var dubProgressText by remember { mutableStateOf<String?>(null) }
    var dubError by remember { mutableStateOf<String?>(null) }
    val captionLines = remember(captionDocument) {
        val offsetUs = captionDocument?.globalOffsetUs ?: 0L
        captionDocument?.lines
            ?.filter { it.text.isNotBlank() && (it.endTimeUs + offsetUs) > 0L }
            .orEmpty()
    }

    fun runOfflineDub(segments: List<DubSegment>, insertStartMs: Long) {
        if (isSynthesizingDub || isRecording || isTransitioning) return
        isSynthesizingDub = true
        dubError = null
        dubProgressText = "Initializing offline voice..."
        dubJob = scope.launch {
            try {
                val engine = OfflineVoiceDubEngine(context.applicationContext, mediaStorage)
                val result = engine.synthesizeDub(
                    projectId = projectId,
                    segments = segments,
                    speechRate = dubRate,
                    pitch = dubPitch,
                    onProgress = { done, total ->
                        scope.launch(Dispatchers.Main.immediate) {
                            if (isSynthesizingDub) {
                                dubProgressText = "Synthesizing $done / $total..."
                            }
                        }
                    },
                )
                result.onSuccess { dub ->
                    onEvent(
                        EditorEvent.InsertVoiceover(
                            relativePath = dub.relativePath,
                            durationMs = dub.durationMs,
                            startTimeMs = insertStartMs,
                        ),
                    )
                    onDismiss()
                }.onFailure { err ->
                    dubError = err.message ?: "Offline voice synthesis failed."
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                isSynthesizingDub = false
                dubJob = null
                dubProgressText = null
            }
        }
    }

    fun startRecording() {
        if (isRecording || isTransitioning || activeRecorder != null) return
        val recorder = newVoiceoverRecorder?.invoke(projectId)
            ?: VoiceoverRecorder(context.applicationContext, mediaStorage, projectId)
        activeRecorder = recorder
        isTransitioning = true
        recorderError = null
        recordStartTimelineMs = playheadMs
        elapsedMs = 0L
        scope.launch {
            val startResult = recorder.start()
            if (startResult.isSuccess && activeRecorder === recorder) {
                isRecording = true
                permissionDenied = false
            } else {
                if (activeRecorder === recorder) activeRecorder = null
                runCatching { recorder.release() }
                recorderError = startResult.exceptionOrNull()?.message
                    ?: "Could not start voiceover recording."
            }
            isTransitioning = false
        }
    }

    fun stopAndInsert(dismissAfterStop: Boolean = false) {
        if (isTransitioning) return
        val recorder = activeRecorder
        activeRecorder = null
        isRecording = false
        if (recorder != null) {
            isTransitioning = true
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    withContext(NonCancellable) {
                        val result = try {
                            recorder.stop().getOrNull()
                        } finally {
                            runCatching { recorder.release() }
                        }
                        if (result != null && result.durationMs > 0L) {
                            onEvent(
                                EditorEvent.InsertVoiceover(
                                    relativePath = result.relativePath,
                                    durationMs = result.durationMs,
                                    startTimeMs = recordStartTimelineMs,
                                ),
                            )
                        }
                    }
                } finally {
                    isTransitioning = false
                }
                if (dismissAfterStop) onDismiss()
            }
        } else if (dismissAfterStop) {
            onDismiss()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startRecording()
        } else {
            permissionDenied = true
        }
    }

    LaunchedEffect(isRecording) {
        if (isRecording) {
            val startedAt = System.currentTimeMillis()
            while (isRecording) {
                elapsedMs = System.currentTimeMillis() - startedAt
                delay(100L)
            }
        }
    }

    LaunchedEffect(isRecording, isTransitioning) {
        onDismissLockedChange(isRecording || isTransitioning)
    }

    BackHandler(enabled = isRecording || isTransitioning) {
        if (isRecording && !isTransitioning) {
            stopAndInsert(dismissAfterStop = true)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            onDismissLockedChange(false)
            val rec = activeRecorder
            activeRecorder = null
            if (rec != null) {
                runCatching { rec.release() }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SheetHeaderRow(title = "Voiceover & Offline Dub", onDismiss = {
            if (isTransitioning) return@SheetHeaderRow
            if (isSynthesizingDub) {
                dubJob?.cancel()
                onDismiss()
                return@SheetHeaderRow
            }
            if (isRecording) stopAndInsert(dismissAfterStop = true) else onDismiss()
        })

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            FilterChip(
                selected = !dubMode,
                enabled = !isRecording && !isTransitioning && !isSynthesizingDub,
                onClick = { dubMode = false },
                label = { Text("Record Mic") },
            )
            FilterChip(
                selected = dubMode,
                enabled = !isRecording && !isTransitioning && !isSynthesizingDub,
                onClick = { dubMode = true },
                label = { Text("Offline Dub") },
            )
        }

        if (!dubMode) {
            Text(
                text = if (isRecording) {
                    "Recording at ${TimeFormat.precise(recordStartTimelineMs)}"
                } else {
                    "Starts on positioned Voiceover lane at ${TimeFormat.precise(playheadMs)}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text(
                text = TimeFormat.precise(elapsedMs),
                style = MediaProTimecodeLargeStyle,
                color = if (isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )

            if (permissionDenied) {
                Text(
                    text = "Microphone permission is required to record voiceover.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else if (recorderError != null) {
                Text(
                    text = recorderError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Button(
                enabled = !isTransitioning,
                onClick = {
                    if (isRecording) {
                        stopAndInsert()
                    } else {
                        val hasMic = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO,
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasMic) {
                            startRecording()
                        } else {
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                },
                colors = if (isRecording) {
                    ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.buttonColors()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = if (isRecording) Icons.Rounded.Stop else Icons.Rounded.Mic,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (isRecording) "Stop & Insert Voiceover" else "Start Recording")
            }
        } else {
            Text(
                text = "100% offline Android on-device voice synthesis (zero internet)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(items = VoiceDubPreset.entries, key = { it.name }) { preset ->
                    val matchesPreset = abs(dubRate - preset.speechRate) < 0.01f &&
                        abs(dubPitch - preset.pitch) < 0.01f
                    FilterChip(
                        selected = matchesPreset,
                        enabled = !isSynthesizingDub,
                        onClick = {
                            dubRate = preset.speechRate
                            dubPitch = preset.pitch
                        },
                        label = { Text(preset.label) },
                    )
                }
            }
            LabeledSlider(
                label = "Speech Rate",
                valueText = String.format(Locale.US, "%.2fx", dubRate),
                value = dubRate,
                range = 0.6f..1.6f,
                onValueChange = { if (!isSynthesizingDub) dubRate = (it * 20f).roundToInt() / 20f },
            )
            LabeledSlider(
                label = "Voice Pitch",
                valueText = String.format(Locale.US, "%.2fx", dubPitch),
                value = dubPitch,
                range = 0.7f..1.4f,
                onValueChange = { if (!isSynthesizingDub) dubPitch = (it * 20f).roundToInt() / 20f },
            )
            if (captionLines.isNotEmpty()) {
                Button(
                    enabled = !isSynthesizingDub,
                    onClick = {
                        val offsetUs = captionDocument?.globalOffsetUs ?: 0L
                        val segments = captionLines.map { line ->
                            val startMs = ((line.startTimeUs + offsetUs) / 1_000L).coerceAtLeast(0L)
                            val endMs = ((line.endTimeUs + offsetUs) / 1_000L).coerceAtLeast(startMs + 200L)
                            DubSegment(startMs = startMs, endMs = endMs, text = line.text)
                        }
                        runOfflineDub(segments = segments, insertStartMs = 0L)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val cappedCount = captionLines.size.coerceAtMost(OfflineVoiceDubMath.MAX_SEGMENT_COUNT)
                    val buttonLabel = if (captionLines.size > OfflineVoiceDubMath.MAX_SEGMENT_COUNT) {
                        "Dub First $cappedCount of ${captionLines.size} Captions"
                    } else {
                        "Dub All Captions (${captionLines.size} lines)"
                    }
                    Text(buttonLabel)
                }
            }
            OutlinedTextField(
                value = customScript,
                onValueChange = { customScript = it },
                enabled = !isSynthesizingDub,
                label = { Text("Custom Narration Script") },
                placeholder = { Text("Type text to voice at ${TimeFormat.standard(playheadMs)}...") },
                minLines = 3,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
            if (isSynthesizingDub) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = dubProgressText ?: "Synthesizing offline voice...",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    TextButton(onClick = { dubJob?.cancel() }) {
                        Text("Cancel")
                    }
                }
            } else if (dubError != null) {
                Text(
                    text = dubError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            OutlinedButton(
                enabled = !isSynthesizingDub && customScript.isNotBlank(),
                onClick = {
                    val text = customScript.trim()
                    if (text.isNotEmpty()) {
                        runOfflineDub(
                            segments = listOf(DubSegment(startMs = 0L, endMs = 0L, text = text)),
                            insertStartMs = playheadMs,
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Generate Voiceover at ${TimeFormat.standard(playheadMs)}")
            }
        }
    }
}

@Composable
internal fun ExportQualitySheet(
    loaded: EditorUiState.Loaded,
    playheadFlow: StateFlow<Long>,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val project = loaded.project
    val playheadMs by playheadFlow.collectAsStateWithLifecycle()
    val totalMs = project.timelineDurationMs()
    val minDurMs = TimelineRangeSlicer.MIN_RANGE_DURATION_MS
    val canBatch = totalMs >= minDurMs

    var quality by remember(project.exportQuality) { mutableStateOf(project.exportQuality) }
    var frameRate by remember(project.exportFrameRate) { mutableStateOf(project.exportFrameRate) }
    var bitrate by remember(project.exportBitrate) { mutableStateOf(project.exportBitrate) }

    var rangeStartMs by remember(project.id, totalMs) { mutableLongStateOf(0L) }
    var rangeEndMs by remember(project.id, totalMs) {
        mutableLongStateOf(totalMs.coerceAtLeast(minDurMs))
    }
    val nextDefaultLabel = remember(loaded.batchExportRanges) {
        val existing = loaded.batchExportRanges.map { it.label }.toSet()
        var n = loaded.batchExportRanges.size + 1
        while ("Clip $n" in existing) n++
        "Clip $n"
    }
    var rangeLabel by remember(nextDefaultLabel) {
        mutableStateOf(nextDefaultLabel)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SheetHeaderRow(title = "Export Video", onDismiss = onDismiss)

        Text("Resolution", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = ExportQuality.entries, key = { it.name }) { q ->
                FilterChip(
                    selected = quality == q,
                    onClick = { quality = q },
                    label = { Text(q.name.replace('_', ' ')) },
                )
            }
        }

        Text("Frame Rate", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = ExportFrameRate.entries, key = { it.name }) { fps ->
                FilterChip(
                    selected = frameRate == fps,
                    onClick = { frameRate = fps },
                    label = { Text(fps.name.replace('_', ' ')) },
                )
            }
        }

        Text("Bitrate", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = ExportBitrate.entries, key = { it.name }) { br ->
                FilterChip(
                    selected = bitrate == br,
                    onClick = { bitrate = br },
                    label = { Text(br.name.replace('_', ' ')) },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = {
                    onEvent(
                        EditorEvent.SelectExportQuality(
                            quality = quality,
                            frameRate = frameRate,
                            bitrate = bitrate,
                        ),
                    )
                    onDismiss()
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Save Preset")
            }
            Spacer(modifier = Modifier.width(4.dp))
            Button(
                onClick = {
                    onEvent(
                        EditorEvent.StartExport(
                            quality = quality,
                            frameRate = frameRate,
                            bitrate = bitrate,
                        ),
                    )
                },
                enabled = !loaded.isBusy,
                modifier = Modifier.weight(1f),
            ) {
                Text("Export Now")
            }
        }

        if (canBatch) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Multi-Range Batch Export",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = "Playhead ${TimeFormat.precise(playheadMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            OutlinedTextField(
                value = rangeLabel,
                onValueChange = { rangeLabel = it.take(32) },
                label = { Text("Clip label") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            LabeledSlider(
                label = "Range Start",
                valueText = TimeFormat.precise(rangeStartMs),
                value = rangeStartMs.toFloat().coerceIn(0f, totalMs.toFloat()),
                range = 0f..totalMs.toFloat(),
            ) { raw ->
                val maxStart = (totalMs - minDurMs).coerceAtLeast(0L)
                val nextStart = raw.roundToLong().coerceIn(0L, maxStart)
                rangeStartMs = nextStart
                if (rangeEndMs < nextStart + minDurMs) {
                    rangeEndMs = (nextStart + minDurMs).coerceAtMost(totalMs)
                }
            }

            LabeledSlider(
                label = "Range End",
                valueText = TimeFormat.precise(rangeEndMs),
                value = rangeEndMs.toFloat().coerceIn(0f, totalMs.toFloat()),
                range = 0f..totalMs.toFloat(),
            ) { raw ->
                val minEnd = minDurMs.coerceAtMost(totalMs)
                val nextEnd = raw.roundToLong().coerceIn(minEnd, totalMs)
                rangeEndMs = nextEnd
                if (rangeStartMs > nextEnd - minDurMs) {
                    rangeStartMs = (nextEnd - minDurMs).coerceAtLeast(0L)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val maxStart = (totalMs - minDurMs).coerceAtLeast(0L)
                        val clampedIn = playheadMs.coerceIn(0L, maxStart)
                        rangeStartMs = clampedIn
                        if (rangeEndMs < clampedIn + minDurMs) {
                            rangeEndMs = (clampedIn + minDurMs).coerceAtMost(totalMs)
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("In = Playhead", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = {
                        val minEnd = minDurMs.coerceAtMost(totalMs)
                        val clampedOut = playheadMs.coerceIn(minEnd, totalMs)
                        rangeEndMs = clampedOut
                        if (rangeStartMs > clampedOut - minDurMs) {
                            rangeStartMs = (clampedOut - minDurMs).coerceAtLeast(0L)
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Out = Playhead", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            OutlinedButton(
                onClick = {
                    val label = rangeLabel.trim().ifBlank { "Clip ${loaded.batchExportRanges.size + 1}" }
                    onEvent(
                        EditorEvent.AddBatchExportRange(
                            label = label,
                            startMs = rangeStartMs,
                            endMs = rangeEndMs,
                        ),
                    )
                },
                enabled = !loaded.isBusy && (rangeEndMs - rangeStartMs) >= minDurMs && loaded.batchExportRanges.size < 20,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Add Range (${TimeFormat.standard((rangeEndMs - rangeStartMs).coerceAtLeast(0L))})")
            }

            if (loaded.batchExportRanges.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Queued Ranges (${loaded.batchExportRanges.size}/20)",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    TextButton(
                        onClick = { onEvent(EditorEvent.ClearBatchExportRanges) },
                        enabled = !loaded.isBusy,
                    ) {
                        Text("Clear")
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    loaded.batchExportRanges.forEach { range ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            tonalElevation = 2.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = range.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${TimeFormat.precise(range.startMs)} – ${TimeFormat.precise(range.endMs)} (${TimeFormat.standard(range.durationMs)})",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    onClick = { onEvent(EditorEvent.RemoveBatchExportRange(range.id)) },
                                    enabled = !loaded.isBusy,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = "Remove ${range.label}",
                                    )
                                }
                            }
                        }
                    }
                }

                Button(
                    onClick = {
                        onEvent(
                            EditorEvent.StartBatchExport(
                                quality = quality,
                                frameRate = frameRate,
                                bitrate = bitrate,
                                ),
                        )
                    },
                    enabled = !loaded.isBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Export Batch (${loaded.batchExportRanges.size})")
                }
            }
        }
    }
}

@Composable
internal fun CanvasSheet(
    loaded: EditorUiState.Loaded,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val project = loaded.project
    var aspect by remember(project.canvasAspect) { mutableStateOf(project.canvasAspect) }
    var bg by remember(project.canvasBackground) { mutableStateOf(project.canvasBackground) }
    var customColorArgb by remember(project.canvasBackgroundColorArgb) { mutableLongStateOf(project.canvasBackgroundColorArgb) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SheetHeaderRow(title = "Canvas & Aspect Ratio", onDismiss = onDismiss)

        Text("Aspect Ratio", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = CanvasAspect.entries, key = { it.name }) { item ->
                FilterChip(
                    selected = aspect == item,
                    onClick = { aspect = item },
                    label = { Text(item.displayLabel) },
                )
            }
        }

        Text("Background Fill", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = CanvasBackground.entries, key = { it.name }) { item ->
                FilterChip(
                    selected = bg == item,
                    onClick = { bg = item },
                    label = { Text(item.name.replace('_', ' ')) },
                )
            }
        }

        if (bg == CanvasBackground.CUSTOM) {
            val palette = remember {
                listOf(
                    "Obsidian" to 0xFF0B0F17L,
                    "Slate" to 0xFF1E293BL,
                    "Navy" to 0xFF0F172AL,
                    "Crimson" to 0xFF7F1D1DL,
                    "Emerald" to 0xFF064E3BL,
                    "Cream" to 0xFFF8FAFCL,
                )
            }
            Text("Custom Canvas Color", style = MaterialTheme.typography.labelMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items = palette, key = { it.first }) { (label, argb) ->
                    FilterChip(
                        selected = customColorArgb == argb,
                        onClick = { customColorArgb = argb },
                        label = { Text(label) },
                    )
                }
            }
        }

        Button(
            onClick = { onEvent(EditorEvent.ApplyCanvas(aspect, bg, customColorArgb)) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Apply Canvas")
        }
    }
}
