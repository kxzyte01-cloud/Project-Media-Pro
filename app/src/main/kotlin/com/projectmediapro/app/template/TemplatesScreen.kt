package com.projectmediapro.app.template

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DashboardCustomize
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewModelScope
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.template.TemplatePackCodec
import com.projectmediapro.app.data.template.TemplateRepository
import com.projectmediapro.core.model.StarterTemplates
import com.projectmediapro.core.model.Template
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface TemplatesEffect {
    data class OpenTemplate(val templateId: String) : TemplatesEffect
}

sealed interface TemplatesEvent {
    data class CreateTemplate(val name: String) : TemplatesEvent
    data class DeleteTemplate(val templateId: String) : TemplatesEvent
    data class ImportTemplatePack(val sourceUri: String) : TemplatesEvent
    data class ExportTemplatePack(val templateId: String, val destinationUri: String) : TemplatesEvent
    data object Refresh : TemplatesEvent
    data object DismissError : TemplatesEvent
    data object DismissStatus : TemplatesEvent
}

data class TemplatesUiState(
    val starterTemplates: List<Template> = emptyList(),
    val userTemplates: List<Template> = emptyList(),
    val isLoading: Boolean = true,
    val isTransferringPack: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

class TemplatesViewModel(
    private val templateRepository: TemplateRepository,
    private val templateMediaStorage: ProjectMediaStorage,
    private val openInputStream: (String) -> InputStream? = { null },
    private val openOutputStream: (String) -> OutputStream? = { null },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _uiState = MutableStateFlow(TemplatesUiState())
    val uiState: StateFlow<TemplatesUiState> = _uiState.asStateFlow()

    private val _effects = Channel<TemplatesEffect>(Channel.BUFFERED)
    val effects: Flow<TemplatesEffect> = _effects.receiveAsFlow()

    private var refreshJob: Job? = null

    init {
        refresh()
    }

    fun onEvent(event: TemplatesEvent) {
        when (event) {
            is TemplatesEvent.CreateTemplate -> createTemplate(event.name)
            is TemplatesEvent.DeleteTemplate -> deleteTemplate(event.templateId)
            is TemplatesEvent.ImportTemplatePack -> importTemplatePack(event.sourceUri)
            is TemplatesEvent.ExportTemplatePack -> exportTemplatePack(event.templateId, event.destinationUri)
            TemplatesEvent.Refresh -> refresh()
            TemplatesEvent.DismissError -> _uiState.update { it.copy(errorMessage = null) }
            TemplatesEvent.DismissStatus -> _uiState.update { it.copy(statusMessage = null) }
        }
    }

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch { refreshInternal() }
    }

    private suspend fun refreshInternal() {
        try {
            val saved = withContext(ioDispatcher) { templateRepository.listTemplates() }
            val starters = StarterTemplates.all()
            _uiState.update {
                it.copy(
                    starterTemplates = starters,
                    userTemplates = saved,
                    isLoading = false,
                    errorMessage = null,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ignored: Exception) {
            _uiState.update { it.copy(isLoading = false, errorMessage = "Could not load templates.") }
        }
    }

    private fun createTemplate(rawName: String) {
        viewModelScope.launch {
            val clean = rawName.trim().ifBlank { "Custom Template" }
            try {
                val created = withContext(ioDispatcher) { templateRepository.createTemplate(clean) }
                refreshJob?.cancel()
                refreshInternal()
                _effects.send(TemplatesEffect.OpenTemplate(created.id))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ignored: Exception) {
                _uiState.update { it.copy(errorMessage = "Could not create template.") }
            }
        }
    }

    private fun deleteTemplate(templateId: String) {
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) { templateRepository.deleteTemplate(templateId) }
                refreshJob?.cancel()
                refreshInternal()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ignored: Exception) {
                refreshJob?.cancel()
                refreshInternal()
                _uiState.update { it.copy(errorMessage = "Could not delete template.") }
            }
        }
    }

    private fun importTemplatePack(sourceUri: String) {
        if (_uiState.value.isTransferringPack) return
        viewModelScope.launch {
            _uiState.update { it.copy(isTransferringPack = true, errorMessage = null) }
            try {
                val imported = withContext(ioDispatcher) {
                    val input = openInputStream(sourceUri)
                        ?: throw IOException("Could not open selected template pack.")
                    input.use { stream ->
                        val template = TemplatePackCodec.importTemplatePack(
                            inputStream = stream,
                            mediaStorage = templateMediaStorage,
                        )
                        try {
                            templateRepository.saveTemplate(template)
                        } catch (t: Throwable) {
                            runCatching { templateMediaStorage.deleteProjectMedia(template.id) }
                            throw t
                        }
                        template
                    }
                }
                refreshJob?.cancel()
                refreshInternal()
                _uiState.update { it.copy(statusMessage = "Imported \"${imported.name}\"") }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(errorMessage = "Could not import template pack. Select a valid .pmptemplate.zip file.")
                }
            } finally {
                _uiState.update { it.copy(isTransferringPack = false) }
            }
        }
    }

    private fun exportTemplatePack(templateId: String, destinationUri: String) {
        if (_uiState.value.isTransferringPack) return
        viewModelScope.launch {
            _uiState.update { it.copy(isTransferringPack = true, errorMessage = null) }
            try {
                val exportedName = withContext(ioDispatcher) {
                    val template = templateRepository.getTemplate(templateId)
                        ?: StarterTemplates.all().firstOrNull { it.id == templateId }
                        ?: throw IOException("Template not found.")
                    val output = openOutputStream(destinationUri)
                        ?: throw IOException("Could not open destination file.")
                    output.use { stream ->
                        TemplatePackCodec.exportTemplatePack(
                            template = template,
                            mediaStorage = templateMediaStorage,
                            outputStream = stream,
                        )
                    }
                    template.name
                }
                _uiState.update { it.copy(statusMessage = "Exported \"$exportedName\"") }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(errorMessage = "Could not export template pack.") }
            } finally {
                _uiState.update { it.copy(isTransferringPack = false) }
            }
        }
    }

    override fun onCleared() {
        refreshJob?.cancel()
        _effects.close()
        super.onCleared()
    }

    companion object {
        fun provideFactory(
            templateRepository: TemplateRepository,
            templateMediaStorage: ProjectMediaStorage,
            openInputStream: (String) -> InputStream? = { null },
            openOutputStream: (String) -> OutputStream? = { null },
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                TemplatesViewModel(
                    templateRepository = templateRepository,
                    templateMediaStorage = templateMediaStorage,
                    openInputStream = openInputStream,
                    openOutputStream = openOutputStream,
                    ioDispatcher = ioDispatcher,
                ) as T
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TemplatesScreen(
    uiState: TemplatesUiState,
    onEvent: (TemplatesEvent) -> Unit,
    onOpenTemplate: (String) -> Unit,
    onUseTemplate: (String) -> Unit,
    onNavigateBack: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var deleteTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingExportTemplateId by rememberSaveable { mutableStateOf<String?>(null) }
    val deleteTarget = deleteTargetId?.let { id -> uiState.userTemplates.firstOrNull { it.id == id } }

    val importPackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            onEvent(TemplatesEvent.ImportTemplatePack(uri.toString()))
        }
    }
    val exportPackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? ->
        val targetId = pendingExportTemplateId
        pendingExportTemplateId = null
        if (uri != null && targetId != null) {
            onEvent(TemplatesEvent.ExportTemplatePack(targetId, uri.toString()))
        }
    }

    // Refresh when returning from TemplateBuilderScreen so edited metadata & slots appear immediately.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        onEvent(TemplatesEvent.Refresh)
    }

    LaunchedEffect(uiState.errorMessage) {
        val msg = uiState.errorMessage
        if (msg != null) {
            try {
                snackbarHostState.showSnackbar(msg)
            } finally {
                onEvent(TemplatesEvent.DismissError)
            }
        }
    }

    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage
        if (msg != null) {
            try {
                snackbarHostState.showSnackbar(msg)
            } finally {
                onEvent(TemplatesEvent.DismissStatus)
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
                title = { Text("Project Templates") },
                actions = {
                    IconButton(
                        onClick = {
                            importPackLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                        },
                        enabled = !uiState.isTransferringPack,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FileDownload,
                            contentDescription = "Import template pack",
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showCreateDialog = true },
                icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                text = { Text("New Template") },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (uiState.isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 92.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (uiState.starterTemplates.isNotEmpty()) {
                        item(key = "hdr_starters") {
                            Text(
                                text = "Studio Starter Templates",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        items(items = uiState.starterTemplates, key = { "starter_${it.id}" }) { template ->
                            TemplateCard(
                                template = template,
                                editable = false,
                                exportEnabled = !uiState.isTransferringPack,
                                onUse = { onUseTemplate(template.id) },
                                onEdit = {},
                                onExport = {
                                    pendingExportTemplateId = template.id
                                    exportPackLauncher.launch("${sanitizeTemplateFilename(template.name)}.pmptemplate.zip")
                                },
                                onDelete = {},
                            )
                        }
                    }

                    item(key = "hdr_user") {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "My Templates (${uiState.userTemplates.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (uiState.userTemplates.isEmpty()) {
                        item(key = "empty_user") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(vertical = 12.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DashboardCustomize,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Tap + New Template to design your own reusable slot layout.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        items(items = uiState.userTemplates, key = { "user_${it.id}" }) { template ->
                            TemplateCard(
                                template = template,
                                editable = true,
                                exportEnabled = !uiState.isTransferringPack,
                                onUse = { onUseTemplate(template.id) },
                                onEdit = { onOpenTemplate(template.id) },
                                onExport = {
                                    pendingExportTemplateId = template.id
                                    exportPackLauncher.launch("${sanitizeTemplateFilename(template.name)}.pmptemplate.zip")
                                },
                                onDelete = { deleteTargetId = template.id },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        var nameDraft by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("New Template") },
            text = {
                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { nameDraft = it },
                    label = { Text("Template name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCreateDialog = false
                        onEvent(TemplatesEvent.CreateTemplate(nameDraft))
                    },
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { deleteTargetId = null },
            title = { Text("Delete \"${deleteTarget.name}\"?") },
            text = { Text("This removes the custom template permanently.") },
            confirmButton = {
                Button(
                    onClick = {
                        onEvent(TemplatesEvent.DeleteTemplate(deleteTarget.id))
                        deleteTargetId = null
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTargetId = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

private fun sanitizeTemplateFilename(name: String): String =
    name.trim()
        .replace(Regex("[^A-Za-z0-9._-]+"), "_")
        .trim('_')
        .ifBlank { "template" }
        .take(40)

@Composable
private fun TemplateCard(
    template: Template,
    editable: Boolean,
    exportEnabled: Boolean,
    onUse: () -> Unit,
    onEdit: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onUse),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = template.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (template.description.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = template.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "${template.slots.size} slot(s) · ${template.canvasAspect.displayLabel}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (editable) {
                IconButton(onClick = onEdit) {
                    Icon(Icons.Rounded.Edit, contentDescription = "Edit template")
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = "Delete template",
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
            IconButton(onClick = onExport, enabled = exportEnabled) {
                Icon(
                    imageVector = Icons.Rounded.FileUpload,
                    contentDescription = "Export template pack",
                )
            }
            IconButton(onClick = onUse) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "Use template",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
