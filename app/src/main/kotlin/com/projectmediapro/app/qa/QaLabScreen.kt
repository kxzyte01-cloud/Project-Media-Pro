package com.projectmediapro.app.qa

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.project.ProjectRepository
import com.projectmediapro.core.model.AudioLane
import com.projectmediapro.core.model.BeatEffectKind
import com.projectmediapro.core.model.BeatMarker
import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.core.model.CanvasBackground
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.NewsOverlayItem
import com.projectmediapro.core.model.NewsTemplateId
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.RainGlassConfig
import com.projectmediapro.core.model.Track
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionPresets
import com.projectmediapro.feature.captions.CaptionRepository
import com.projectmediapro.feature.captions.CaptionStyle
import com.projectmediapro.feature.captions.CaptionTemplateId
import com.projectmediapro.feature.captions.CaptionWord
import com.projectmediapro.feature.captions.LyricsPacingEngine
import com.projectmediapro.feature.captions.LyricsPresetRegistry
import com.projectmediapro.feature.captions.SherpaOnnxSpikeHarness
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Debug-only QA Lab builder for 1-tap lyric template demos and multi-track stress projects
 * (including synthetic 16-bit PCM WAV audio and still PNG with Rain Glass FX so playback,
 * shaders, and timeline zoom can be tested immediately without manually picking files).
 */
object QaLabDemoProjectBuilder {

    suspend fun buildAndSave(
        projectRepository: ProjectRepository,
        captionRepository: CaptionRepository,
        mediaStorage: ProjectMediaStorage,
        templateId: CaptionTemplateId,
        transparentBackground: Boolean,
        fontScale: Float,
    ): String = withContext(Dispatchers.IO) {
        val projectId = "qa_${UUID.randomUUID().toString().take(8)}"
        val now = System.currentTimeMillis()
        val sampleTrack = Track(
            id = "qa-text-track",
            type = TrackType.TEXT,
            clips = listOf(
                Clip(
                    id = "qa-title",
                    mediaUri = "",
                    startTimeMs = 0L,
                    durationMs = 8_000L,
                    textContent = "QA · ${templateId.name}",
                ),
            ),
        )
        val project = Project(
            id = projectId,
            title = "QA Demo · ${templateId.name}",
            durationMs = 8_000L,
            tracks = listOf(sampleTrack),
            createdAt = now,
            updatedAt = now,
            canvasAspect = CanvasAspect.RATIO_9_16,
            canvasBackground = if (transparentBackground) CanvasBackground.GREY else CanvasBackground.BLACK,
        )
        try {
            projectRepository.saveProject(project)
            saveSampleCaptions(captionRepository, projectId, templateId, fontScale)
            File(mediaStorage.rootDirectory(), projectId).mkdirs()
            projectId
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                runCatching { projectRepository.deleteProject(projectId) }
                runCatching { captionRepository.deleteCaptions(projectId) }
                runCatching { mediaStorage.deleteProjectMedia(projectId) }
            }
            throw t
        }
    }

    suspend fun buildStressProject(
        projectRepository: ProjectRepository,
        captionRepository: CaptionRepository,
        mediaStorage: ProjectMediaStorage,
        preset: QaStressPreset,
    ): String = withContext(Dispatchers.IO) {
        val projectId = "qa_stress_${UUID.randomUUID().toString().take(6)}"
        val now = System.currentTimeMillis()
        try {
            val audioClipId = "qa_audio_${UUID.randomUUID().toString().take(6)}"
            val audioRelPath = mediaStorage.clipRelativePath(projectId, audioClipId, "wav")
            val audioFile = mediaStorage.resolve(audioRelPath)
                ?: throw IllegalStateException("Could not allocate QA media storage path.")
            val audioDurationMs = 6_000L
            QaSyntheticMediaGenerator.writeToneWav(
                outFile = audioFile,
                durationMs = audioDurationMs,
                sampleRateHz = 16_000,
                freqHz = if (preset == QaStressPreset.LONG_TIMELINE_10M_AUDIO) 330.0 else 440.0,
            )

            val totalMs = when (preset) {
                QaStressPreset.LONG_TIMELINE_10M_AUDIO -> 600_000L
                QaStressPreset.FX_RAIN_CAPTIONS_12S -> 12_000L
            }
            val audioStartMs = if (preset == QaStressPreset.LONG_TIMELINE_10M_AUDIO) 1_000L else 0L

            val tracks = buildList {
                if (preset == QaStressPreset.FX_RAIN_CAPTIONS_12S) {
                    val imgRelPath = mediaStorage.clipRelativePath(projectId, "qa_fx_still", "png")
                    val imgFile = mediaStorage.resolve(imgRelPath)
                        ?: throw IllegalStateException("Could not allocate QA still image path.")
                    QaLabSuiteRunner.writeSyntheticTestPng(imgFile, width = 360, height = 640)
                    add(
                        Track(
                            id = "qa-stress-video",
                            type = TrackType.VIDEO,
                            clips = listOf(
                                Clip(
                                    id = "qa-stress-still",
                                    mediaUri = imgRelPath,
                                    startTimeMs = 0L,
                                    durationMs = totalMs,
                                    trimStartMs = 0L,
                                    trimEndMs = totalMs,
                                    sourceDurationMs = totalMs,
                                    isStillImage = true,
                                    visualEffects = ClipVisualEffects(
                                        rainGlass = RainGlassConfig(enabled = true),
                                    ),
                                ),
                            ),
                        ),
                    )
                }
                add(
                    Track(
                        id = "qa-stress-audio",
                        type = TrackType.AUDIO,
                        audioLane = AudioLane.MUSIC,
                        clips = listOf(
                            Clip(
                                id = audioClipId,
                                mediaUri = audioRelPath,
                                startTimeMs = audioStartMs,
                                durationMs = audioDurationMs,
                                trimStartMs = 0L,
                                trimEndMs = audioDurationMs,
                                sourceDurationMs = audioDurationMs,
                            ),
                        ),
                    ),
                )
                add(
                    Track(
                        id = "qa-stress-text",
                        type = TrackType.TEXT,
                        clips = listOf(
                            Clip(
                                id = "qa-stress-title",
                                mediaUri = "",
                                startTimeMs = 0L,
                                durationMs = totalMs,
                                textContent = preset.title,
                            ),
                        ),
                    ),
                )
            }
            val beats = listOf(
                BeatMarker(id = "b1", timeMs = 1_500L, strength = 0.9f, effect = BeatEffectKind.FLASH),
                BeatMarker(id = "b2", timeMs = 3_000L, strength = 0.85f, effect = BeatEffectKind.ZOOM_PULSE),
                BeatMarker(id = "b3", timeMs = 4_500L, strength = 0.95f, effect = BeatEffectKind.GLITCH),
            )
            val news = if (preset == QaStressPreset.FX_RAIN_CAPTIONS_12S) {
                listOf(
                    NewsOverlayItem(
                        id = "n1",
                        templateId = NewsTemplateId.entries.first(),
                        badgeLabel = "QA LIVE",
                        headline = "Multi-track stress test active",
                        subline = "Rain Glass + Audio + Beats + Captions",
                        startTimeMs = 500L,
                        durationMs = 8_000L,
                    ),
                )
            } else {
                emptyList()
            }

            val project = Project(
                id = projectId,
                title = "QA · ${preset.title}",
                durationMs = totalMs,
                tracks = tracks,
                beatMarkers = beats,
                soundReactiveEnabled = true,
                newsOverlays = news,
                createdAt = now,
                updatedAt = now,
                canvasAspect = CanvasAspect.RATIO_9_16,
                canvasBackground = CanvasBackground.BLACK,
            )
            projectRepository.saveProject(project)
            saveSampleCaptions(
                captionRepository = captionRepository,
                projectId = projectId,
                templateId = CaptionTemplateId.entries.first(),
                fontScale = 1.0f,
            )
            projectId
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                runCatching { projectRepository.deleteProject(projectId) }
                runCatching { captionRepository.deleteCaptions(projectId) }
                runCatching { mediaStorage.deleteProjectMedia(projectId) }
            }
            throw t
        }
    }

    private suspend fun saveSampleCaptions(
        captionRepository: CaptionRepository,
        projectId: String,
        templateId: CaptionTemplateId,
        fontScale: Float,
    ) {
        val words = listOf(
            CaptionWord(id = "w1", text = "Midnight", startUs = 300_000L, endUs = 1_100_000L),
            CaptionWord(id = "w2", text = "highway", startUs = 1_150_000L, endUs = 2_000_000L),
            CaptionWord(id = "w3", text = "neon", startUs = 2_200_000L, endUs = 3_100_000L),
            CaptionWord(id = "w4", text = "lights", startUs = 3_150_000L, endUs = 4_200_000L),
        )
        val lines = LyricsPacingEngine.buildLines(
            words = words,
            preset = LyricsPresetRegistry.byId(LyricsPresetRegistry.SPEECH_ID),
        )
        val baseStyle = CaptionPresets.styleForId(templateId.name)
            ?: CaptionStyle(templateId = templateId)
        val doc = CaptionDocument(
            projectId = projectId,
            rawWords = words,
            lines = lines,
            style = baseStyle.copy(
                templateId = templateId,
                fontSizeScale = fontScale.coerceIn(0.6f, 2.0f),
            ),
        )
        captionRepository.saveCaptions(doc)
    }
}

private enum class SpikeBadgeState {
    NONE,
    PASS,
    WARN,
    FAIL,
}

private fun decodeVisualVerdicts(serialized: String): List<QaVisualCheckItem> {
    val parsed = serialized
        .split(';')
        .mapNotNull { entry ->
            val parts = entry.split('=', limit = 2)
            if (parts.size != 2) return@mapNotNull null
            val verdict = runCatching { QaVisualVerdict.valueOf(parts[1]) }.getOrNull() ?: return@mapNotNull null
            parts[0] to verdict
        }
        .toMap()
    return QaVisualCheckDefaults.initialItems().map { item ->
        item.copy(verdict = parsed[item.id] ?: QaVisualVerdict.UNCHECKED)
    }
}

private fun encodeVisualVerdicts(items: List<QaVisualCheckItem>): String =
    items.joinToString(";") { "${it.id}=${it.verdict.name}" }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QaLabScreen(
    appVersionName: String,
    onCreateDemoProject: suspend (CaptionTemplateId, Boolean, Float) -> String,
    onOpenEditor: (String) -> Unit,
    onNavigateBack: () -> Unit,
    onRunAllProbes: (suspend ((Int, Int, QaProbeResult) -> Unit) -> List<QaProbeResult>)? = null,
    onRunExportSmokeTest: (suspend () -> QaProbeResult)? = null,
    onCreateStressProject: (suspend (QaStressPreset) -> String)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current

    val deviceSummary = remember {
        "${Build.MANUFACTURER} ${Build.MODEL} · Android API ${Build.VERSION.SDK_INT}"
    }

    // 1. Crash Black Box state
    var lastCrashText by remember { mutableStateOf<String?>(null) }
    var copiedCrash by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        lastCrashText = withContext(Dispatchers.IO) { QaCrashBlackBox.readLastCrash(context) }
    }

    // 2. Automated 9-Probe Engine Bench + Optional 1s Real Export Smoke Test state
    var isRunningSuite by remember { mutableStateOf(false) }
    var isRunningExportSmoke by remember { mutableStateOf(false) }
    var suiteCompleted by remember { mutableIntStateOf(0) }
    var suiteTotal by remember { mutableIntStateOf(QaLabSuiteRunner.CORE_PROBE_COUNT) }
    var probeResults by remember { mutableStateOf<List<QaProbeResult>>(emptyList()) }
    var copiedFullReport by remember { mutableStateOf(false) }

    // 3. Human Visual & Audio Sign-Off Tally state (persisted across rotation)
    var serializedVerdicts by rememberSaveable { mutableStateOf("") }
    val visualChecks = remember(serializedVerdicts) { decodeVisualVerdicts(serializedVerdicts) }
    var testerNotes by rememberSaveable { mutableStateOf("") }

    // 4. Stress & Lyric Demo Project state (persisted across rotation)
    var selectedTemplate by rememberSaveable { mutableStateOf(CaptionTemplateId.entries.first()) }
    var transparentBg by rememberSaveable { mutableStateOf(false) }
    var fontScale by rememberSaveable { mutableFloatStateOf(1.0f) }
    var isBuilding by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    // 5. Sherpa-ONNX 60s Spike state
    var isRunningSpike by remember { mutableStateOf(false) }
    var spikeReportText by rememberSaveable { mutableStateOf<String?>(null) }
    var spikeBadge by rememberSaveable { mutableStateOf(SpikeBadgeState.NONE) }
    var spikeBadgeLabel by rememberSaveable { mutableStateOf("") }
    var copiedSpike by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("QA Flight Recorder ($appVersionName)", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // SECTION 1: Crash Black Box (auto-appears when a previous session crashed)
            val crash = lastCrashText
            if (crash != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(20.dp))
                            Text(
                                text = "Last Crash Captured (Black Box)",
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = crash.lineSequence().take(8).joinToString("\n"),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                            ),
                            maxLines = 8,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(crash))
                                    copiedCrash = true
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    imageVector = if (copiedCrash) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (copiedCrash) "Stack Copied" else "Copy Crash Stack",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { QaCrashBlackBox.clearLastCrash(context) }
                                        lastCrashText = null
                                        copiedCrash = false
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear crash log", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }

            // SECTION 2: 1-Tap Automated 9-Probe Engine Bench + Optional 1s Export Smoke Test
            if (onRunAllProbes != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(Icons.Rounded.Science, contentDescription = null, modifier = Modifier.size(20.dp))
                                Text(
                                    text = "Automated Engine Bench",
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (probeResults.isNotEmpty()) {
                                val pass = probeResults.count { it.status == QaProbeStatus.PASS }
                                val warn = probeResults.count { it.status == QaProbeStatus.WARN }
                                val fail = probeResults.count { it.status == QaProbeStatus.FAIL }
                                Text(
                                    text = "$pass P · $warn W · $fail F",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                    color = if (fail > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                )
                            }
                        }
                        Text(
                            text = "Tests Storage, Persistence, Templates Pack, 10-Min Clock, Audio Lane Playback, PCM/Vocal DSP, Captions/Canvas, AI Models/Caps, and Export Planner in one isolated sweep.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (isRunningSuite) {
                            LinearProgressIndicator(
                                progress = { (suiteCompleted.toFloat() / suiteTotal.coerceAtLeast(1)).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                enabled = !isRunningSuite && !isRunningExportSmoke,
                                onClick = {
                                    isRunningSuite = true
                                    copiedFullReport = false
                                    suiteCompleted = 0
                                    probeResults = probeResults.filter { it.id == QaLabSuiteRunner.EXPORT_SMOKE_PROBE_ID }
                                    scope.launch {
                                        try {
                                            val preservedSmoke = probeResults.firstOrNull {
                                                it.id == QaLabSuiteRunner.EXPORT_SMOKE_PROBE_ID
                                            }
                                            val finalResults = onRunAllProbes { done, total, latest ->
                                                suiteCompleted = done
                                                suiteTotal = total
                                                val withoutOld = probeResults.filterNot { it.id == latest.id }
                                                probeResults = withoutOld + latest
                                            }
                                            probeResults = if (preservedSmoke != null) {
                                                finalResults + preservedSmoke
                                            } else {
                                                finalResults
                                            }
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } finally {
                                            isRunningSuite = false
                                        }
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            ) {
                                if (isRunningSuite) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Running $suiteCompleted/$suiteTotal",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                } else {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Run ${QaLabSuiteRunner.CORE_PROBE_COUNT} Probes",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    val report = QaLabReportFormatter.formatMarkdown(
                                        appVersionName = appVersionName,
                                        deviceSummary = deviceSummary,
                                        probes = probeResults,
                                        visualChecks = visualChecks,
                                        userNotes = testerNotes,
                                        lastCrash = lastCrashText,
                                    )
                                    clipboardManager.setText(AnnotatedString(report))
                                    copiedFullReport = true
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    imageVector = if (copiedFullReport) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (copiedFullReport) "Copied" else "Copy",
                                    maxLines = 1,
                                )
                            }
                        }

                        if (onRunExportSmokeTest != null) {
                            OutlinedButton(
                                enabled = !isRunningSuite && !isRunningExportSmoke,
                                onClick = {
                                    isRunningExportSmoke = true
                                    copiedFullReport = false
                                    scope.launch {
                                        try {
                                            val smokeResult = onRunExportSmokeTest()
                                            probeResults = probeResults.filterNot {
                                                it.id == QaLabSuiteRunner.EXPORT_SMOKE_PROBE_ID
                                            } + smokeResult
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } finally {
                                            isRunningExportSmoke = false
                                        }
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                if (isRunningExportSmoke) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Exporting 1s Smoke MP4...", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                } else {
                                    Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Run 1s Real Export Smoke Test", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }

                        if (probeResults.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (probe in probeResults) {
                                    QaProbeRow(probe)
                                }
                            }
                        }
                    }
                }
            }

            // SECTION 3: On-Device Visual & Audio Sign-Off Tally (appends into Copy Report)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Visual & Audio Sign-Off (tap to cycle: Untested / Pass / Bug)", style = MaterialTheme.typography.titleSmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(items = visualChecks, key = { it.id }) { item ->
                        val icon = when (item.verdict) {
                            QaVisualVerdict.UNCHECKED -> Icons.Rounded.RadioButtonUnchecked
                            QaVisualVerdict.PASS -> Icons.Rounded.CheckCircle
                            QaVisualVerdict.BUG -> Icons.Rounded.ErrorOutline
                        }
                        FilterChip(
                            selected = item.verdict != QaVisualVerdict.UNCHECKED,
                            onClick = {
                                copiedFullReport = false
                                val updated = visualChecks.map {
                                    if (it.id == item.id) it.copy(verdict = it.verdict.next()) else it
                                }
                                serializedVerdicts = encodeVisualVerdicts(updated)
                            },
                            leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("${item.label} · ${item.verdict.name}") },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
                OutlinedTextField(
                    value = testerNotes,
                    onValueChange = {
                        testerNotes = it
                        copiedFullReport = false
                    },
                    label = { Text("Quick bug notes (included in Copy Report)") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 2,
                )
            }

            // SECTION 4: 1-Tap Stress Projects (stacked full-width for 360dp readability)
            if (onCreateStressProject != null) {
                HorizontalDivider()
                Text("1-Tap Stress Projects", style = MaterialTheme.typography.titleSmall)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (preset in QaStressPreset.entries) {
                        OutlinedButton(
                            enabled = !isBuilding,
                            onClick = {
                                isBuilding = true
                                errorMessage = null
                                QaCrashBlackBox.recordBreadcrumb("qa_stress:${preset.name}")
                                scope.launch {
                                    try {
                                        val projectId = onCreateStressProject(preset)
                                        onOpenEditor(projectId)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (e: Exception) {
                                        errorMessage = e.message ?: "Failed to create stress project."
                                    } finally {
                                        isBuilding = false
                                    }
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = preset.title,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = preset.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider()

            // SECTION 5: Lyric Template Demo Project Builder (preserved)
            Text("Select Lyric Template to Test", style = MaterialTheme.typography.titleSmall)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(items = CaptionTemplateId.entries, key = { it.name }) { id ->
                    FilterChip(
                        selected = selectedTemplate == id,
                        onClick = { selectedTemplate = id },
                        label = { Text(id.name.replace('_', ' ')) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Grey Preview Canvas", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = transparentBg, onCheckedChange = { transparentBg = it })
            }

            Column {
                Text(
                    text = "Font Scale: ${String.format(Locale.US, "%.2fx", fontScale)}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                )
                Slider(
                    value = fontScale,
                    onValueChange = { fontScale = it },
                    valueRange = 0.6f..1.8f,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            val err = errorMessage
            if (err != null) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Button(
                enabled = !isBuilding,
                onClick = {
                    isBuilding = true
                    errorMessage = null
                    QaCrashBlackBox.recordBreadcrumb("qa_demo:${selectedTemplate.name}")
                    scope.launch {
                        try {
                            val projectId = onCreateDemoProject(selectedTemplate, transparentBg, fontScale)
                            onOpenEditor(projectId)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (e: Exception) {
                            errorMessage = e.message ?: "Failed to create QA demo project."
                        } finally {
                            isBuilding = false
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(if (isBuilding) "Creating Demo..." else "Create & Open Lyric Demo Project")
            }

            HorizontalDivider()

            // SECTION 6: Sherpa-ONNX 60s Spike (preserved)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Sherpa-ONNX 60s Memory & RTF Spike",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (spikeBadge != SpikeBadgeState.NONE) {
                    val containerColor = when (spikeBadge) {
                        SpikeBadgeState.PASS -> MaterialTheme.colorScheme.primaryContainer
                        SpikeBadgeState.WARN -> MaterialTheme.colorScheme.secondaryContainer
                        SpikeBadgeState.FAIL -> MaterialTheme.colorScheme.errorContainer
                        SpikeBadgeState.NONE -> MaterialTheme.colorScheme.surfaceVariant
                    }
                    val contentColor = when (spikeBadge) {
                        SpikeBadgeState.PASS -> MaterialTheme.colorScheme.onPrimaryContainer
                        SpikeBadgeState.WARN -> MaterialTheme.colorScheme.onSecondaryContainer
                        SpikeBadgeState.FAIL -> MaterialTheme.colorScheme.onErrorContainer
                        SpikeBadgeState.NONE -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(
                        color = containerColor,
                        contentColor = contentColor,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            text = spikeBadgeLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            Text(
                text = "Probes native sherpa-onnx-jni loading, JNI/Kotlin API classes, and 60s stereo 44.1 kHz RTF + Peak VmHWM RSS.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    enabled = !isRunningSpike,
                    onClick = {
                        isRunningSpike = true
                        copiedSpike = false
                        QaCrashBlackBox.recordBreadcrumb("qa_sherpa_spike")
                        scope.launch {
                            try {
                                val report = SherpaOnnxSpikeHarness.runHeadlessSpike()
                                spikeReportText = report.formatReport()
                                val failReason = if (!report.runtimeProbe.nativeLibraryLoaded) {
                                    "JNI FAILED"
                                } else {
                                    "RSS EXCEEDED"
                                }
                                spikeBadge = when {
                                    !report.runtimeProbe.nativeLibraryLoaded -> SpikeBadgeState.FAIL
                                    report.memoryAfter.vmHwmKb <= 0L -> SpikeBadgeState.WARN
                                    report.withinRssGuardrail -> SpikeBadgeState.PASS
                                    else -> SpikeBadgeState.FAIL
                                }
                                spikeBadgeLabel = when (spikeBadge) {
                                    SpikeBadgeState.PASS -> String.format(
                                        Locale.US,
                                        "PASS · %.0f MB",
                                        report.memoryAfter.vmHwmMb,
                                    )
                                    SpikeBadgeState.WARN -> "LOADED · RSS N/A"
                                    SpikeBadgeState.FAIL -> failReason
                                    SpikeBadgeState.NONE -> ""
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (e: Exception) {
                                spikeReportText = "Spike failed: ${e.message ?: e.javaClass.simpleName}"
                                spikeBadge = SpikeBadgeState.FAIL
                                spikeBadgeLabel = "ERROR"
                            } finally {
                                isRunningSpike = false
                            }
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    if (isRunningSpike) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Running Spike...", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Speed,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Run 60s Spike", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                val currentReport = spikeReportText
                if (currentReport != null) {
                    OutlinedButton(
                        onClick = {
                            clipboardManager.setText(AnnotatedString(currentReport))
                            copiedSpike = true
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            imageVector = if (copiedSpike) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (copiedSpike) "Copied" else "Copy", maxLines = 1)
                    }
                }
            }

            val report = spikeReportText
            if (report != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = report,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun QaProbeRow(probe: QaProbeResult) {
    val icon = when (probe.status) {
        QaProbeStatus.PASS -> Icons.Rounded.CheckCircle
        QaProbeStatus.WARN -> Icons.Rounded.WarningAmber
        QaProbeStatus.FAIL -> Icons.Rounded.ErrorOutline
    }
    val tint = when (probe.status) {
        QaProbeStatus.PASS -> MaterialTheme.colorScheme.primary
        QaProbeStatus.WARN -> MaterialTheme.colorScheme.tertiary
        QaProbeStatus.FAIL -> MaterialTheme.colorScheme.error
    }
    Surface(
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = probe.status.name,
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = probe.title,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${probe.durationMs} ms",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = probe.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
