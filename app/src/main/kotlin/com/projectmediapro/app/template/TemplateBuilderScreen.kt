package com.projectmediapro.app.template

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.projectmediapro.app.data.media.AudioImporter
import com.projectmediapro.app.data.media.OverlayImporter
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.media.VideoImporter
import com.projectmediapro.app.data.template.TemplateRepository
import com.projectmediapro.core.model.AudioLane
import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.core.model.Slot
import com.projectmediapro.core.model.SlotRole
import com.projectmediapro.core.model.Template
import com.projectmediapro.core.model.TimeFormat
import com.projectmediapro.core.model.TrackType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

sealed interface TemplateBuilderEvent {
    data class UpdateMeta(val name: String, val description: String, val aspect: CanvasAspect) : TemplateBuilderEvent
    data class AddSlot(val trackType: TrackType) : TemplateBuilderEvent
    data class RemoveSlot(val slotId: String) : TemplateBuilderEvent
    data object DismissError : TemplateBuilderEvent
}

data class TemplateBuilderUiState(
    val template: Template? = null,
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
)

class TemplateBuilderViewModel(
    private val templateId: String,
    private val repository: TemplateRepository,
    @Suppress("UNUSED_PARAMETER") private val mediaStorage: ProjectMediaStorage,
    @Suppress("UNUSED_PARAMETER") private val videoImporter: VideoImporter,
    @Suppress("UNUSED_PARAMETER") private val audioImporter: AudioImporter,
    @Suppress("UNUSED_PARAMETER") private val overlayImporter: OverlayImporter,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idProvider: () -> String = { UUID.randomUUID().toString().take(8) },
) : ViewModel() {

    private val _uiState = MutableStateFlow(TemplateBuilderUiState())
    val uiState: StateFlow<TemplateBuilderUiState> = _uiState.asStateFlow()

    private val saveMutex = Mutex()
    private var activeSaves = 0

    init {
        viewModelScope.launch {
            try {
                val loaded = withContext(ioDispatcher) { repository.getTemplate(templateId) }
                _uiState.update {
                    it.copy(
                        template = loaded,
                        isLoading = false,
                        errorMessage = if (loaded == null) "Template not found." else null,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ignored: Exception) {
                _uiState.update { it.copy(isLoading = false, errorMessage = "Could not load template.") }
            }
        }
    }

    fun onEvent(event: TemplateBuilderEvent) {
        when (event) {
            is TemplateBuilderEvent.UpdateMeta -> persist { t ->
                t.copy(
                    name = event.name.trim().ifBlank { t.name },
                    description = event.description.trim(),
                    canvasAspect = event.aspect,
                )
            }
            is TemplateBuilderEvent.AddSlot -> persist { t ->
                val count = t.slots.count { it.requiredType == event.trackType } + 1
                val newSlot = when (event.trackType) {
                    TrackType.VIDEO -> Slot(
                        id = "slot_v_${idProvider()}",
                        label = "Video $count",
                        requiredType = TrackType.VIDEO,
                        durationMs = 4_000L,
                    )
                    TrackType.AUDIO -> Slot(
                        id = "slot_a_${idProvider()}",
                        label = "Audio $count",
                        requiredType = TrackType.AUDIO,
                        role = SlotRole.AUDIO,
                        audioLane = AudioLane.MUSIC,
                    )
                    TrackType.OVERLAY -> Slot(
                        id = "slot_ov_${idProvider()}",
                        label = "Overlay $count",
                        requiredType = TrackType.OVERLAY,
                        role = SlotRole.OVERLAY,
                        durationMs = 3_000L,
                    )
                    TrackType.TEXT -> Slot(
                        id = "slot_txt_${idProvider()}",
                        label = "Text $count",
                        requiredType = TrackType.TEXT,
                        durationMs = 3_000L,
                    )
                }
                t.copy(slots = t.slots + newSlot)
            }
            is TemplateBuilderEvent.RemoveSlot -> persist { t ->
                t.copy(slots = t.slots.filterNot { it.id == event.slotId })
            }
            TemplateBuilderEvent.DismissError -> _uiState.update { it.copy(errorMessage = null) }
        }
    }

    private fun persist(transform: (Template) -> Template) {
        viewModelScope.launch {
            activeSaves++
            _uiState.update { it.copy(isSaving = true) }
            try {
                saveMutex.withLock {
                    val current = _uiState.value.template ?: return@withLock
                    val updated = transform(current)
                    if (updated == current) return@withLock
                    withContext(ioDispatcher) { repository.saveTemplate(updated) }
                    _uiState.update { it.copy(template = updated, errorMessage = null) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ignored: Exception) {
                _uiState.update { it.copy(errorMessage = "Could not save template.") }
            } finally {
                activeSaves = (activeSaves - 1).coerceAtLeast(0)
                if (activeSaves == 0) {
                    _uiState.update { it.copy(isSaving = false) }
                }
            }
        }
    }

    companion object {
        fun provideFactory(
            templateId: String,
            repository: TemplateRepository,
            mediaStorage: ProjectMediaStorage,
            videoImporter: VideoImporter,
            audioImporter: AudioImporter,
            overlayImporter: OverlayImporter,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                TemplateBuilderViewModel(
                    templateId = templateId,
                    repository = repository,
                    mediaStorage = mediaStorage,
                    videoImporter = videoImporter,
                    audioImporter = audioImporter,
                    overlayImporter = overlayImporter,
                    ioDispatcher = ioDispatcher,
                ) as T
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TemplateBuilderScreen(
    uiState: TemplateBuilderUiState,
    onEvent: (TemplateBuilderEvent) -> Unit,
    onNavigateBack: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(uiState.errorMessage) {
        val msg = uiState.errorMessage
        if (msg != null) {
            try {
                snackbarHostState.showSnackbar(msg)
            } finally {
                onEvent(TemplateBuilderEvent.DismissError)
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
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
                title = { Text("Template Builder") },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            val template = uiState.template
            if (uiState.isLoading) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            } else if (template == null) {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("Template not found.")
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(onClick = onNavigateBack) { Text("Back") }
                }
            } else {
                var name by rememberSaveable(template.id) { mutableStateOf(template.name) }
                var desc by rememberSaveable(template.id) { mutableStateOf(template.description) }
                var aspect by rememberSaveable(template.id, template.canvasAspect) {
                    mutableStateOf(template.canvasAspect)
                }
                val compactPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "meta_form") {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = name,
                                onValueChange = { name = it },
                                label = { Text("Template Name") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = desc,
                                onValueChange = { desc = it },
                                label = { Text("Description") },
                                maxLines = 2,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(items = CanvasAspect.entries, key = { it.name }) { item ->
                                    FilterChip(
                                        selected = aspect == item,
                                        onClick = { aspect = item },
                                        label = { Text(item.displayLabel) },
                                    )
                                }
                            }
                            Button(
                                enabled = !uiState.isSaving && name.isNotBlank(),
                                onClick = { onEvent(TemplateBuilderEvent.UpdateMeta(name, desc, aspect)) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(if (uiState.isSaving) "Saving..." else "Save Details")
                            }
                        }
                    }

                    item(key = "add_slots") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Add Media Slot", style = MaterialTheme.typography.titleSmall)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    enabled = !uiState.isSaving,
                                    contentPadding = compactPadding,
                                    onClick = { onEvent(TemplateBuilderEvent.AddSlot(TrackType.VIDEO)) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = null)
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Video", maxLines = 1, softWrap = false)
                                }
                                OutlinedButton(
                                    enabled = !uiState.isSaving,
                                    contentPadding = compactPadding,
                                    onClick = { onEvent(TemplateBuilderEvent.AddSlot(TrackType.AUDIO)) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = null)
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Audio", maxLines = 1, softWrap = false)
                                }
                                OutlinedButton(
                                    enabled = !uiState.isSaving,
                                    contentPadding = compactPadding,
                                    onClick = { onEvent(TemplateBuilderEvent.AddSlot(TrackType.OVERLAY)) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = null)
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Overlay", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }

                    item(key = "slots_header") {
                        Text(
                            text = "Slots (${template.slots.size})",
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }

                    items(items = template.slots, key = { it.id }) { slot ->
                        val durLabel = if (slot.durationMs > 0L) {
                            TimeFormat.standard(slot.durationMs)
                        } else {
                            "Full length"
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(12.dp),
                            tonalElevation = 2.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(slot.label, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        text = "${slot.requiredType.name} · $durLabel",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    enabled = !uiState.isSaving,
                                    onClick = { onEvent(TemplateBuilderEvent.RemoveSlot(slot.id)) },
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = "Remove slot",
                                        tint = MaterialTheme.colorScheme.error,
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
