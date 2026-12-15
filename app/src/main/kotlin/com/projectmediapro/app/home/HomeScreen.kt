package com.projectmediapro.app.home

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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DashboardCustomize
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Settings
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.projectmediapro.app.R
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.project.ProjectRepository
import com.projectmediapro.core.designsystem.theme.MediaProTimecodeStyle
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.TimeFormat
import com.projectmediapro.core.model.TimelineSanitizer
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

sealed interface HomeEffect {
    data class OpenProject(val projectId: String) : HomeEffect
}

sealed interface HomeEvent {
    data class CreateProject(val title: String) : HomeEvent
    data class RenameProject(val projectId: String, val newTitle: String) : HomeEvent
    data class DuplicateProject(val projectId: String) : HomeEvent
    data class DeleteProject(val projectId: String) : HomeEvent
    data class RecoverDraft(val project: Project) : HomeEvent
    data class DiscardDraft(val projectId: String) : HomeEvent
    data object DismissError : HomeEvent
}

data class HomeUiState(
    val projects: List<Project> = emptyList(),
    val unsupportedSchemaCount: Int = 0,
    val recoverableDrafts: List<Project> = emptyList(),
    val isMutatingDraft: Boolean = false,
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
)

class HomeViewModel(
    private val projectRepository: ProjectRepository,
    @Suppress("UNUSED_PARAMETER")
    private val mediaStorage: ProjectMediaStorage,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private val _effects = Channel<HomeEffect>(Channel.BUFFERED)
    val effects: Flow<HomeEffect> = _effects.receiveAsFlow()

    private var refreshJob: Job? = null

    init {
        refresh()
    }

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            refreshInternal()
        }
    }

    private suspend fun refreshInternal() {
        try {
            val (list, unsupportedCount, drafts) = withContext(ioDispatcher) {
                val projects = projectRepository.listProjects().sortedByDescending { it.updatedAt }
                val unsupported = projectRepository.listUnsupportedSchemaVersions().size
                val recoverable = projectRepository.listRecoverableDrafts()
                Triple(projects, unsupported, recoverable)
            }
            _uiState.update {
                it.copy(
                    projects = list,
                    unsupportedSchemaCount = unsupportedCount,
                    recoverableDrafts = drafts,
                    isLoading = false,
                    errorMessage = null,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ignored: Exception) {
            _uiState.update { it.copy(isLoading = false, errorMessage = "Could not load projects.") }
        }
    }

    fun onEvent(event: HomeEvent) {
        when (event) {
            is HomeEvent.CreateProject -> createProject(event.title)
            is HomeEvent.RenameProject -> renameProject(event.projectId, event.newTitle)
            is HomeEvent.DuplicateProject -> duplicateProject(event.projectId)
            is HomeEvent.DeleteProject -> deleteProject(event.projectId)
            is HomeEvent.RecoverDraft -> recoverDraft(event.project)
            is HomeEvent.DiscardDraft -> discardDraft(event.projectId)
            HomeEvent.DismissError -> _uiState.update { it.copy(errorMessage = null) }
        }
    }

    private fun createProject(rawTitle: String) {
        viewModelScope.launch {
            val title = rawTitle.trim().ifBlank { "Untitled Edit" }
            try {
                val created = withContext(ioDispatcher) { projectRepository.createProject(title) }
                refreshInternal()
                _effects.send(HomeEffect.OpenProject(created.id))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ignored: Exception) {
                _uiState.update { it.copy(errorMessage = "Could not create project.") }
            }
        }
    }

    private fun renameProject(projectId: String, rawTitle: String) {
        val clean = rawTitle.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            try {
                val renamed = withContext(ioDispatcher) {
                    projectRepository.renameProject(projectId, clean)
                }
                if (renamed == null) {
                    _uiState.update { it.copy(errorMessage = "Project no longer exists.") }
                }
                refreshInternal()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ignored: Exception) {
                _uiState.update { it.copy(errorMessage = "Could not rename project.") }
            }
        }
    }

    private fun duplicateProject(projectId: String) {
        viewModelScope.launch {
            try {
                val duplicated = withContext(ioDispatcher) {
                    projectRepository.duplicateProject(projectId)
                }
                if (duplicated == null) {
                    _uiState.update { it.copy(errorMessage = "Could not duplicate project.") }
                }
                refreshInternal()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ignored: Exception) {
                _uiState.update { it.copy(errorMessage = "Could not duplicate project.") }
            }
        }
    }

    private fun deleteProject(projectId: String) {
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) {
                    projectRepository.deleteProject(projectId)
                }
                refreshInternal()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ignored: Exception) {
                refreshInternal()
                _uiState.update { it.copy(errorMessage = "Could not delete project.") }
            }
        }
    }

    private fun recoverDraft(draft: Project) {
        if (_uiState.value.isMutatingDraft) return
        refreshJob?.cancel()
        _uiState.update { it.copy(isMutatingDraft = true) }
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) {
                    projectRepository.saveProject(draft)
                    projectRepository.clearDraft(draft.id)
                }
                refreshInternal()
                _effects.send(HomeEffect.OpenProject(draft.id))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ignored: Exception) {
                refreshInternal()
                _uiState.update { it.copy(errorMessage = "Could not recover draft.") }
            } finally {
                _uiState.update { it.copy(isMutatingDraft = false) }
            }
        }
    }

    private fun discardDraft(projectId: String) {
        if (_uiState.value.isMutatingDraft) return
        refreshJob?.cancel()
        _uiState.update { it.copy(isMutatingDraft = true) }
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) {
                    projectRepository.clearDraft(projectId)
                }
                refreshInternal()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ignored: Exception) {
                refreshInternal()
                _uiState.update { it.copy(errorMessage = "Could not discard draft.") }
            } finally {
                _uiState.update { it.copy(isMutatingDraft = false) }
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
            projectRepository: ProjectRepository,
            mediaStorage: ProjectMediaStorage,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                HomeViewModel(
                    projectRepository = projectRepository,
                    mediaStorage = mediaStorage,
                    ioDispatcher = ioDispatcher,
                ) as T
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    uiState: HomeUiState,
    onEvent: (HomeEvent) -> Unit,
    onOpenProject: (String) -> Unit,
    onOpenTemplates: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var renameTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteTargetId by rememberSaveable { mutableStateOf<String?>(null) }

    val renameTarget = renameTargetId?.let { id -> uiState.projects.firstOrNull { it.id == id } }
    val deleteTarget = deleteTargetId?.let { id -> uiState.projects.firstOrNull { it.id == id } }

    LaunchedEffect(uiState.errorMessage) {
        val msg = uiState.errorMessage
        if (msg != null) {
            try {
                snackbarHostState.showSnackbar(msg)
            } finally {
                onEvent(HomeEvent.DismissError)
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
                title = {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                actions = {
                    IconButton(onClick = onOpenTemplates) {
                        Icon(
                            imageVector = Icons.Rounded.DashboardCustomize,
                            contentDescription = stringResource(R.string.cd_open_templates),
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.cd_open_settings),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showCreateDialog = true },
                icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                text = { Text(stringResource(R.string.home_new_project)) },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (!uiState.isLoading && uiState.unsupportedSchemaCount > 0) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.home_unsupported_schema_banner,
                            uiState.unsupportedSchemaCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            val latestDraft = uiState.recoverableDrafts.firstOrNull()
            if (!uiState.isLoading && latestDraft != null) {
                val extraCount = uiState.recoverableDrafts.size - 1
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Restore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics(mergeDescendants = true) {
                                        liveRegion = LiveRegionMode.Polite
                                    },
                            ) {
                                Text(
                                    text = if (extraCount > 0) {
                                        stringResource(R.string.home_draft_found_more, extraCount)
                                    } else {
                                        stringResource(R.string.home_draft_found_single)
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = latestDraft.title,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                enabled = !uiState.isMutatingDraft,
                                onClick = { onEvent(HomeEvent.DiscardDraft(latestDraft.id)) },
                            ) {
                                Text(stringResource(R.string.home_draft_discard))
                            }
                            Button(
                                enabled = !uiState.isMutatingDraft,
                                onClick = { onEvent(HomeEvent.RecoverDraft(latestDraft)) },
                            ) {
                                Text(stringResource(R.string.home_draft_recover))
                            }
                        }
                    }
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
            if (uiState.isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.primary,
                )
            } else if (uiState.projects.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Movie,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(56.dp),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.home_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.home_empty_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { showCreateDialog = true }) {
                            Text(stringResource(R.string.home_empty_create_cta))
                        }
                        TextButton(onClick = onOpenTemplates) {
                            Text(stringResource(R.string.home_empty_templates_cta))
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 92.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(items = uiState.projects, key = { it.id }) { project ->
                        ProjectListCard(
                            project = project,
                            onClick = { onOpenProject(project.id) },
                            onRename = { renameTargetId = project.id },
                            onDuplicate = { onEvent(HomeEvent.DuplicateProject(project.id)) },
                            onDelete = { deleteTargetId = project.id },
                        )
                    }
                }
            }
            }
        }
    }

    if (showCreateDialog) {
        var draftTitle by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text(stringResource(R.string.home_new_project)) },
            text = {
                OutlinedTextField(
                    value = draftTitle,
                    onValueChange = { draftTitle = it },
                    label = { Text(stringResource(R.string.home_project_title_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCreateDialog = false
                        onEvent(HomeEvent.CreateProject(draftTitle))
                    },
                ) {
                    Text(stringResource(R.string.home_create_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) {
                    Text(stringResource(R.string.home_cancel))
                }
            },
        )
    }

    if (renameTarget != null) {
        var nextTitle by rememberSaveable(renameTarget.id) { mutableStateOf(renameTarget.title) }
        AlertDialog(
            onDismissRequest = { renameTargetId = null },
            title = { Text(stringResource(R.string.home_rename_title)) },
            text = {
                OutlinedTextField(
                    value = nextTitle,
                    onValueChange = { nextTitle = it },
                    label = { Text(stringResource(R.string.home_project_title_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = nextTitle.isNotBlank(),
                    onClick = {
                        onEvent(HomeEvent.RenameProject(renameTarget.id, nextTitle))
                        renameTargetId = null
                    },
                ) {
                    Text(stringResource(R.string.home_rename_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTargetId = null }) {
                    Text(stringResource(R.string.home_cancel))
                }
            },
        )
    }

    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { deleteTargetId = null },
            title = { Text(stringResource(R.string.home_delete_title)) },
            text = { Text(stringResource(R.string.home_delete_message, deleteTarget.title)) },
            confirmButton = {
                Button(
                    onClick = {
                        onEvent(HomeEvent.DeleteProject(deleteTarget.id))
                        deleteTargetId = null
                    },
                ) {
                    Text(stringResource(R.string.home_delete_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTargetId = null }) {
                    Text(stringResource(R.string.home_cancel))
                }
            },
        )
    }
}

@Composable
private fun ProjectListCard(
    project: Project,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    val durMs = TimelineSanitizer.latestClipEndMs(project.tracks).coerceAtLeast(project.durationMs)
    val clipsCount = project.tracks.sumOf { it.clips.size }
    val clipsLabel = when (clipsCount) {
        0 -> stringResource(R.string.home_project_clip_count_zero)
        1 -> stringResource(R.string.home_project_clip_count_one)
        else -> stringResource(R.string.home_project_clip_count_many, clipsCount)
    }
    val openProjectLabel = stringResource(R.string.cd_open_project, project.title)
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                role = Role.Button,
                onClickLabel = openProjectLabel,
                onClick = onClick,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = project.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = TimeFormat.standard(durMs),
                        style = MediaProTimecodeStyle,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(R.string.home_project_meta, clipsLabel, project.canvasAspect.displayLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(modifier = Modifier.width(6.dp))
            IconButton(onClick = onRename) {
                Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.cd_rename_project))
            }
            IconButton(onClick = onDuplicate) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.cd_duplicate_project))
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = stringResource(R.string.cd_delete_project),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
