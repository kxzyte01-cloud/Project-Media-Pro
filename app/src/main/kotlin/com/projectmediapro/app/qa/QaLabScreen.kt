package com.projectmediapro.app.qa

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.projectmediapro.app.R
import com.projectmediapro.core.designsystem.component.MediaProTopBar
import com.projectmediapro.core.designsystem.component.SectionHeader
import com.projectmediapro.core.designsystem.theme.MediaProShapes
import com.projectmediapro.core.designsystem.theme.MediaProSpacing
import com.projectmediapro.feature.captions.CaptionPreviewOverlay
import com.projectmediapro.feature.captions.CaptionStyleBounds
import com.projectmediapro.feature.captions.CaptionTemplateId
import com.projectmediapro.feature.captions.CaptionTemplateRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Persists QA verdicts and notes across rotation and process death.
 *
 * Only `id / status / note` are saved, as a flat `List<String>` (Bundle-safe). On restore the saved
 * verdicts are re-applied by id onto [QaLabDefaults.defaultChecklist], so adding, removing or
 * rewording checklist entries in a future build degrades gracefully instead of resurrecting stale
 * titles or crashing on a short list.
 */
private val QaChecklistStateSaver: Saver<List<QaChecklistItem>, Any> = listSaver<List<QaChecklistItem>, String>(
    save = { items ->
        buildList {
            add(items.size.toString())
            items.forEach { item ->
                add(item.id)
                add(item.status.name)
                add(item.note)
            }
        }
    },
    restore = { raw ->
        val count = raw.firstOrNull()?.toIntOrNull() ?: return@listSaver null
        if (count < 0 || raw.size < 1 + count * 3) return@listSaver null
        val saved = HashMap<String, Pair<QaFeatureStatus, String>>(count)
        for (index in 0 until count) {
            val base = 1 + index * 3
            val status = QaFeatureStatus.entries.firstOrNull { it.name == raw[base + 1] }
                ?: QaFeatureStatus.UNTESTED
            saved[raw[base]] = status to raw[base + 2]
        }
        QaLabDefaults.defaultChecklist().map { item ->
            val hit = saved[item.id]
            if (hit == null) item else item.copy(status = hit.first, note = hit.second)
        }
    },
)

@Composable
fun QaLabScreen(
    appVersionName: String,
    onCreateDemoProject: suspend (CaptionTemplateId, Boolean, Float) -> String,
    onOpenEditor: (String) -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val templates = CaptionTemplateRegistry.all
    var selectedTemplateIndex by rememberSaveable {
        mutableIntStateOf(templates.lastIndex.coerceAtLeast(0))
    }
    var transparentBackground by rememberSaveable { mutableStateOf(false) }
    var fontScale by rememberSaveable { mutableFloatStateOf(1.0f) }
    // Playback is transient: it must not resume on its own after process death.
    var isPlaying by remember { mutableStateOf(true) }
    var playbackUs by rememberSaveable { mutableLongStateOf(500_000L) }
    var checklist by rememberSaveable(stateSaver = QaChecklistStateSaver) {
        mutableStateOf(QaLabDefaults.defaultChecklist())
    }
    var isLaunchingDemo by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboardManager = LocalClipboardManager.current
    val coroutineScope = rememberCoroutineScope()
    val activeTemplate = templates[selectedTemplateIndex.coerceIn(0, templates.lastIndex)]
    val demoDocument = remember(activeTemplate.id, transparentBackground, fontScale) {
        QaLabDefaults.buildDemoCaptionDocument(
            projectId = "qa_lab_preview",
            templateId = activeTemplate.id,
            transparentBackground = transparentBackground,
            fontScale = fontScale,
        )
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        isPlaying = false
    }
    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            delay(33L)
            playbackUs = (playbackUs + 33_000L) % QaLabDefaults.DEMO_DURATION_US
        }
    }
    val copiedMessage = stringResource(R.string.qa_lab_report_copied)
    val demoErrorMessage = stringResource(R.string.qa_lab_demo_project_error)
    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            MediaProTopBar(
                title = stringResource(R.string.qa_lab_title),
                navigationIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_arrow_back),
                        contentDescription = stringResource(R.string.cd_navigate_back),
                    )
                },
                onNavigationClick = onNavigateBack,
            )
        },
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = MediaProSpacing.Medium,
                end = MediaProSpacing.Medium,
                top = innerPadding.calculateTopPadding() + MediaProSpacing.Small,
                bottom = innerPadding.calculateBottomPadding() + MediaProSpacing.ExtraLarge,
            ),
            verticalArrangement = Arrangement.spacedBy(MediaProSpacing.Medium),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "debug_banner") {
                Surface(
                    shape = MediaProShapes.Medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.qa_lab_debug_only_banner),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(MediaProSpacing.Medium),
                    )
                }
            }
            item(key = "lyric_stage_header") {
                SectionHeader(
                    title = stringResource(
                        R.string.qa_lab_section_stage,
                        selectedTemplateIndex + 1,
                        templates.size,
                    ),
                )
            }
            item(key = "lyric_stage") {
                Surface(
                    shape = MediaProShapes.Medium,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(MediaProSpacing.Small),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MediaProSpacing.Medium),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f)
                                .clip(MediaProShapes.Small)
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            Color(0xFF1E3A5F),
                                            Color(0xFF312E81),
                                            Color(0xFF1F2937),
                                        ),
                                    ),
                                ),
                        ) {
                            CaptionPreviewOverlay(
                                document = demoDocument,
                                currentPositionUs = playbackUs,
                                videoWidth = 1920,
                                videoHeight = 1080,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = activeTemplate.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${QaLabDefaults.formatTimecode(playbackUs)} / " +
                                    QaLabDefaults.formatTimecode(QaLabDefaults.DEMO_DURATION_US),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFeatureSettings = "tnum",
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Slider(
                            value = playbackUs.toFloat(),
                            onValueChange = { value ->
                                isPlaying = false
                                playbackUs = value.toLong().coerceIn(0L, QaLabDefaults.DEMO_DURATION_US - 1L)
                            },
                            valueRange = 0f..(QaLabDefaults.DEMO_DURATION_US - 1L).toFloat(),
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(MediaProSpacing.Small),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    selectedTemplateIndex = if (selectedTemplateIndex == 0) {
                                        templates.lastIndex
                                    } else {
                                        selectedTemplateIndex - 1
                                    }
                                },
                                shape = MediaProShapes.Small,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = MediaProSpacing.MinTouchTarget),
                            ) {
                                Text(text = stringResource(R.string.qa_lab_prev))
                            }
                            Button(
                                onClick = { isPlaying = !isPlaying },
                                shape = MediaProShapes.Small,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = MediaProSpacing.MinTouchTarget),
                            ) {
                                Text(
                                    text = stringResource(
                                        if (isPlaying) R.string.qa_lab_pause else R.string.qa_lab_play,
                                    ),
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    selectedTemplateIndex = (selectedTemplateIndex + 1) % templates.size
                                },
                                shape = MediaProShapes.Small,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = MediaProSpacing.MinTouchTarget),
                            ) {
                                Text(text = stringResource(R.string.qa_lab_next))
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = MediaProSpacing.MinTouchTarget),
                        ) {
                            Text(
                                text = stringResource(R.string.qa_lab_transparent_bg),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Switch(
                                checked = transparentBackground,
                                onCheckedChange = { transparentBackground = it },
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(R.string.qa_lab_font_scale),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "${(fontScale * 100f).toInt()}%",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFeatureSettings = "tnum",
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Slider(
                            value = fontScale,
                            onValueChange = { fontScale = it },
                            valueRange = CaptionStyleBounds.FONT_SCALE_RANGE,
                        )
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(MediaProSpacing.Small),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            items(
                                items = templates,
                                key = { it.id.name },
                            ) { template ->
                                val isSelected = template.id == activeTemplate.id
                                QaSelectablePill(
                                    label = template.displayName,
                                    isSelected = isSelected,
                                    onClick = {
                                        val idx = templates.indexOfFirst { it.id == template.id }
                                        if (idx >= 0) selectedTemplateIndex = idx
                                    },
                                )
                            }
                        }
                    }
                }
            }
            item(key = "demo_launcher") {
                Button(
                    onClick = {
                        if (!isLaunchingDemo) {
                            isLaunchingDemo = true
                            coroutineScope.launch {
                                try {
                                    val projectId = onCreateDemoProject(
                                        activeTemplate.id,
                                        transparentBackground,
                                        fontScale,
                                    )
                                    onOpenEditor(projectId)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Exception) {
                                    snackbarHostState.showSnackbar(demoErrorMessage)
                                } finally {
                                    isLaunchingDemo = false
                                }
                            }
                        }
                    },
                    enabled = !isLaunchingDemo,
                    shape = MediaProShapes.Small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = MediaProSpacing.MinTouchTarget),
                ) {
                    if (isLaunchingDemo) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text(text = stringResource(R.string.qa_lab_launch_demo_project))
                    }
                }
            }
            item(key = "checklist_header") {
                SectionHeader(title = stringResource(R.string.qa_lab_section_checklist))
            }
            items(
                items = checklist,
                key = { it.id },
            ) { item ->
                QaChecklistCard(
                    item = item,
                    onStatusSelected = { newStatus ->
                        checklist = checklist.map { current ->
                            if (current.id == item.id) current.copy(status = newStatus) else current
                        }
                    },
                    onNoteChanged = { newNote ->
                        checklist = checklist.map { current ->
                            if (current.id == item.id) current.copy(note = newNote) else current
                        }
                    },
                )
            }
            item(key = "copy_report") {
                Button(
                    onClick = {
                        val report = QaLabDefaults.formatFeedbackReport(
                            appVersion = appVersionName,
                            items = checklist,
                            activeTemplate = activeTemplate.id,
                            transparentBg = transparentBackground,
                        )
                        clipboardManager.setText(AnnotatedString(report))
                        coroutineScope.launch {
                            snackbarHostState.showSnackbar(copiedMessage)
                        }
                    },
                    shape = MediaProShapes.Small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = MediaProSpacing.MinTouchTarget),
                ) {
                    Text(text = stringResource(R.string.qa_lab_copy_report))
                }
            }
        }
    }
}

@Composable
private fun QaSelectablePill(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MediaProShapes.Small,
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (isSelected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
        modifier = modifier
            .defaultMinSize(minHeight = MediaProSpacing.MinTouchTarget)
            .clip(MediaProShapes.Small)
            .semantics { selected = isSelected }
            .clickable(role = Role.RadioButton, onClick = onClick),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isSelected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
        }
    }
}

@Composable
private fun QaChecklistCard(
    item: QaChecklistItem,
    onStatusSelected: (QaFeatureStatus) -> Unit,
    onNoteChanged: (String) -> Unit,
) {
    Surface(
        shape = MediaProShapes.Medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MediaProSpacing.Small),
            modifier = Modifier
                .fillMaxWidth()
                .padding(MediaProSpacing.Medium),
        ) {
            Text(
                text = item.category,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(MediaProSpacing.Small),
                modifier = Modifier.fillMaxWidth(),
            ) {
                QaFeatureStatus.entries.forEach { status ->
                    QaSelectablePill(
                        label = status.label,
                        isSelected = item.status == status,
                        onClick = { onStatusSelected(status) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (item.status != QaFeatureStatus.UNTESTED || item.note.isNotEmpty()) {
                OutlinedTextField(
                    value = item.note,
                    onValueChange = onNoteChanged,
                    placeholder = {
                        Text(text = stringResource(R.string.qa_lab_note_placeholder))
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
