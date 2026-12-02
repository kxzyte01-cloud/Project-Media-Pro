package com.projectmediapro.app.qa

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.project.ProjectRepository
import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.core.model.CanvasBackground
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.Track
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionRepository
import com.projectmediapro.feature.captions.CaptionStyle
import com.projectmediapro.feature.captions.CaptionTemplateId
import com.projectmediapro.feature.captions.CaptionWord
import com.projectmediapro.feature.captions.LyricsPacingEngine
import com.projectmediapro.feature.captions.LyricsPresetRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Debug-only QA Lab helper that creates a ready-to-edit 8-second demo project with timed
 * sample captions built via [LyricsPacingEngine] for testing any [CaptionTemplateId].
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
        // Include an 8s text clip so FileProjectRepository.saveProject preserves 8_000L timeline duration.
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
        projectRepository.saveProject(project)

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
        val doc = CaptionDocument(
            projectId = projectId,
            rawWords = words,
            lines = lines,
            style = CaptionStyle(
                templateId = templateId,
                fontSizeScale = fontScale.coerceIn(0.6f, 2.0f),
            ),
        )
        captionRepository.saveCaptions(doc)
        File(mediaStorage.rootDirectory(), projectId).mkdirs()
        projectId
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QaLabScreen(
    appVersionName: String,
    onCreateDemoProject: suspend (CaptionTemplateId, Boolean, Float) -> String,
    onOpenEditor: (String) -> Unit,
    onNavigateBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var selectedTemplate by remember { mutableStateOf(CaptionTemplateId.entries.first()) }
    var transparentBg by rememberSaveable { mutableStateOf(false) }
    var fontScale by rememberSaveable { mutableFloatStateOf(1.0f) }
    var isBuilding by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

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
                title = { Text("Debug QA Lab ($appVersionName)") },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Select Lyric Template to Test", style = MaterialTheme.typography.titleSmall)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(items = CaptionTemplateId.entries, key = { it.name }) { id ->
                    FilterChip(
                        selected = selectedTemplate == id,
                        onClick = { selectedTemplate = id },
                        label = { Text(id.name.replace('_', ' ')) },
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
                    style = MaterialTheme.typography.bodySmall,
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

            Spacer(modifier = Modifier.height(6.dp))
            Button(
                enabled = !isBuilding,
                onClick = {
                    isBuilding = true
                    errorMessage = null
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
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (isBuilding) "Creating Demo..." else "Create & Open QA Demo Project")
            }
        }
    }
}
