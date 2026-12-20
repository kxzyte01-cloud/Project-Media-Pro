package com.projectmediapro.app.template

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.projectmediapro.app.R
import com.projectmediapro.app.data.media.VideoImportException
import com.projectmediapro.app.data.template.TemplateProjectCreator
import com.projectmediapro.app.data.template.TemplateSlotImportException
import com.projectmediapro.app.data.template.TemplateRepository
import com.projectmediapro.core.model.StarterTemplates
import com.projectmediapro.core.model.Template
import com.projectmediapro.core.model.TemplateVariable
import com.projectmediapro.core.model.TrackType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface UseTemplateEffect {
    data class OpenProject(val projectId: String) : UseTemplateEffect
}

sealed interface UseTemplateEvent {
    data class AssignSlotMedia(val slotId: String, val uri: String) : UseTemplateEvent
    data class UpdateVariable(val key: String, val value: String) : UseTemplateEvent
    data class BuildProject(val projectTitle: String) : UseTemplateEvent
    data object DismissError : UseTemplateEvent
}

data class UseTemplateUiState(
    val template: Template? = null,
    val slotUris: Map<String, String> = emptyMap(),
    val variableValues: Map<String, String> = emptyMap(),
    val isLoading: Boolean = true,
    val isBuilding: Boolean = false,
    val errorMessage: String? = null,
)

class UseTemplateViewModel(
    private val templateId: String,
    private val templateRepository: TemplateRepository,
    private val projectCreator: TemplateProjectCreator,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _uiState = MutableStateFlow(UseTemplateUiState())
    val uiState: StateFlow<UseTemplateUiState> = _uiState.asStateFlow()

    private val _effects = Channel<UseTemplateEffect>(Channel.BUFFERED)
    val effects: Flow<UseTemplateEffect> = _effects.receiveAsFlow()

    init {
        viewModelScope.launch {
            try {
                val loaded = withContext(ioDispatcher) {
                    templateRepository.getTemplate(templateId)
                        ?: StarterTemplates.findById(templateId)
                }
                val defaultVars = TemplateVariable.sanitizeAll(loaded?.variables.orEmpty())
                    .associate { it.key to it.defaultValue }
                _uiState.update {
                    it.copy(
                        template = loaded,
                        variableValues = defaultVars,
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

    fun onEvent(event: UseTemplateEvent) {
        when (event) {
            is UseTemplateEvent.AssignSlotMedia -> {
                _uiState.update { state ->
                    state.copy(slotUris = state.slotUris + (event.slotId to event.uri))
                }
            }
            is UseTemplateEvent.UpdateVariable -> {
                _uiState.update { state ->
                    val maxLen = state.template?.variables
                        ?.firstOrNull { it.key == event.key }
                        ?.sanitized()
                        ?.maxLength
                        ?: TemplateVariable.DEFAULT_MAX_LENGTH
                    val cleaned = TemplateVariable.truncateSafe(
                        event.value.replace('\r', ' ').replace('\n', ' '),
                        maxLen,
                    )
                    state.copy(variableValues = state.variableValues + (event.key to cleaned))
                }
            }
            is UseTemplateEvent.BuildProject -> buildProject(event.projectTitle)
            UseTemplateEvent.DismissError -> _uiState.update { it.copy(errorMessage = null) }
        }
    }

    private fun buildProject(rawTitle: String) {
        var templateToBuild: Template? = null
        var urisSnapshot: Map<String, String> = emptyMap()
        var varsSnapshot: Map<String, String> = emptyMap()
        _uiState.update { current ->
            if (current.template == null || current.isBuilding) {
                templateToBuild = null
                current
            } else {
                templateToBuild = current.template
                urisSnapshot = current.slotUris
                varsSnapshot = current.variableValues
                current.copy(isBuilding = true, errorMessage = null)
            }
        }
        val template = templateToBuild ?: return
        val title = rawTitle.trim().ifBlank { template.name }
        viewModelScope.launch {
            try {
                val projectId = withContext(ioDispatcher) {
                    projectCreator.createProjectFromTemplate(template, title, urisSnapshot, varsSnapshot)
                }
                _uiState.update { it.copy(isBuilding = false) }
                _effects.send(UseTemplateEffect.OpenProject(projectId))
            } catch (cancelled: CancellationException) {
                _uiState.update { it.copy(isBuilding = false) }
                throw cancelled
            } catch (slotErr: TemplateSlotImportException) {
                val msg = when (slotErr.reason) {
                    VideoImportException.Reason.NO_SPACE -> "Not enough free storage to import media for this template."
                    VideoImportException.Reason.NOT_A_VIDEO -> "Selected file format is not supported for this template slot."
                    VideoImportException.Reason.UNREADABLE -> "Could not read one of the selected media files."
                    VideoImportException.Reason.FAILED -> "Could not import media for this template."
                }
                _uiState.update {
                    it.copy(isBuilding = false, errorMessage = msg)
                }
            } catch (ignored: Exception) {
                _uiState.update {
                    it.copy(
                        isBuilding = false,
                        errorMessage = "Could not build project from template.",
                    )
                }
            }
        }
    }

    override fun onCleared() {
        _effects.close()
        super.onCleared()
    }

    companion object {
        fun provideFactory(
            templateId: String,
            templateRepository: TemplateRepository,
            projectCreator: TemplateProjectCreator,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                UseTemplateViewModel(
                    templateId = templateId,
                    templateRepository = templateRepository,
                    projectCreator = projectCreator,
                    ioDispatcher = ioDispatcher,
                ) as T
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UseTemplateScreen(
    uiState: UseTemplateUiState,
    onEvent: (UseTemplateEvent) -> Unit,
    onNavigateBack: () -> Unit,
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var activeSlotId by rememberSaveable { mutableStateOf<String?>(null) }

    val mediaPicker = rememberLauncherForActivityResult(
        // Custom contract: OpenDocument does not set FLAG_GRANT_PERSISTABLE_URI_PERMISSION, so
        // takePersistableUriPermission() after a stock OpenDocument launch always throws
        // SecurityException (swallowed as a no-op). Requesting the persistable flag up front
        // makes the grant survive process death while Build-Temp copies media at build time.
        contract = OpenDocumentPersistable(),
    ) { uri: Uri? ->
        val slotId = activeSlotId
        activeSlotId = null
        if (uri != null && slotId != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            onEvent(UseTemplateEvent.AssignSlotMedia(slotId, uri.toString()))
        }
    }

        LaunchedEffect(uiState.errorMessage) {
        val msg = uiState.errorMessage
        if (msg != null) {
            // Dismiss AFTER the snackbar returns: the old `finally` form cleared the error while
            // a newer error's effect was keyed on the same null transition, silently dropping
            // back-to-back errors (error1 cancelled -> null -> error2's effect never showed).
            snackbarHostState.showSnackbar(msg)
            onEvent(UseTemplateEvent.DismissError)
        }
    }

    BackHandler(enabled = uiState.isBuilding) {}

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
                    IconButton(enabled = !uiState.isBuilding, onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.cd_navigate_back),
                        )
                    }
                },
                title = { Text(uiState.template?.name ?: stringResource(R.string.use_template_title)) },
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
                var projectTitle by rememberSaveable(template.id) { mutableStateOf(template.name) }
                val requiredSlots = remember(template.id, template.slots) {
                    template.slots.filter { it.requiredType != TrackType.TEXT && it.isReplaceable }
                }
                val editableVars = remember(template.id, template.variables) {
                    TemplateVariable.sanitizeAll(template.variables)
                }
                val filledCount = requiredSlots.count { it.id in uiState.slotUris }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "title_input") {
                        OutlinedTextField(
                            value = projectTitle,
                            onValueChange = { projectTitle = it },
                            enabled = !uiState.isBuilding,
                            label = { Text("New Project Title") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (editableVars.isNotEmpty()) {
                        item(key = "vars_header") {
                            Text(
                                text = stringResource(R.string.template_customize_text),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        items(items = editableVars, key = { "var_${it.key}" }) { variable ->
                            val currentValue = uiState.variableValues[variable.key] ?: variable.defaultValue
                            val counterCd = stringResource(
                                R.string.template_variable_counter_cd,
                                currentValue.length,
                                variable.maxLength,
                            )
                            OutlinedTextField(
                                value = currentValue,
                                onValueChange = { onEvent(UseTemplateEvent.UpdateVariable(variable.key, it)) },
                                enabled = !uiState.isBuilding,
                                label = { Text(variable.label) },
                                placeholder = { Text(stringResource(R.string.template_variable_empty_omits)) },
                                supportingText = {
                                    Text(
                                        text = stringResource(
                                            R.string.template_variable_counter,
                                            currentValue.length,
                                            variable.maxLength,
                                        ),
                                        modifier = Modifier.semantics { contentDescription = counterCd },
                                    )
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    item(key = "slots_progress") {
                        Text(
                            text = "Assign Media ($filledCount / ${requiredSlots.size} filled)",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }

                    items(items = requiredSlots, key = { it.id }) { slot ->
                        val assigned = slot.id in uiState.slotUris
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
                                        text = if (assigned) "Media selected" else "Needs ${slot.requiredType.name.lowercase()}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (assigned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                OutlinedButton(
                                    enabled = !uiState.isBuilding,
                                    onClick = {
                                        activeSlotId = slot.id
                                        val mimes = when (slot.requiredType) {
                                            TrackType.AUDIO -> arrayOf("audio/*")
                                            TrackType.VIDEO, TrackType.OVERLAY, TrackType.TEXT -> arrayOf("video/*", "image/*")
                                        }
                                        mediaPicker.launch(mimes)
                                    },
                                ) {
                                    Icon(
                                        imageVector = if (assigned) Icons.Rounded.CheckCircle else Icons.Rounded.FileOpen,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (assigned) "Change" else "Pick")
                                }
                            }
                        }
                    }

                    item(key = "build_btn") {
                        Spacer(modifier = Modifier.height(8.dp))
                        if (requiredSlots.isNotEmpty() && filledCount in 1 until requiredSlots.size) {
                            Text(
                                text = "Missing ${requiredSlots.size - filledCount} slot(s) — unfilled slots will be skipped.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                        }
                        Button(
                            enabled = !uiState.isBuilding && (requiredSlots.isEmpty() || filledCount > 0),
                            onClick = { onEvent(UseTemplateEvent.BuildProject(projectTitle)) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (uiState.isBuilding) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.use_template_creating))
                            } else {
                                Text(stringResource(R.string.use_template_create_button))
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * SAF picker contract identical to [androidx.activity.result.contract.ActivityResultContracts.OpenDocument]
 * except the launch intent carries [android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION],
 * so a subsequent [android.content.ContentResolver.takePersistableUriPermission] call succeeds
 * (with the stock contract it always throws SecurityException because no persistable grant exists).
 */
private class OpenDocumentPersistable : androidx.activity.result.contract.ActivityResultContract<Array<String>, Uri?>() {
    override fun createIntent(context: android.content.Context, input: Array<String>): android.content.Intent =
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
            .createIntent(context, input)
            .addFlags(android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)

    override fun parseResult(resultCode: Int, intent: android.content.Intent?): Uri? =
        intent?.data
}
