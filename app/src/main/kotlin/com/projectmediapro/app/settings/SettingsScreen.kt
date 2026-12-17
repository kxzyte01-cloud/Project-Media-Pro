package com.projectmediapro.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.projectmediapro.feature.captions.WhisperModelManager
import com.projectmediapro.feature.captions.WhisperModelState
import com.projectmediapro.feature.captions.OnnxModelManager
import com.projectmediapro.feature.captions.OnnxModelState
import com.projectmediapro.feature.captions.OnnxModelVariant
import com.projectmediapro.feature.captions.WhisperModelVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

sealed interface SettingsEvent {
    data class SelectThemePreference(val preference: ThemePreference) : SettingsEvent
    data class SelectWhisperVariant(val variant: WhisperModelVariant) : SettingsEvent
    data object DownloadWhisperModel : SettingsEvent
    data object CancelWhisperDownload : SettingsEvent
    data object DeleteWhisperModel : SettingsEvent
    data class SelectOnnxVariant(val variant: OnnxModelVariant) : SettingsEvent
    data object DownloadOnnxModel : SettingsEvent
    data object CancelOnnxDownload : SettingsEvent
    data object DeleteOnnxModel : SettingsEvent
    data class SelectPreferredVocalIsolator(val variant: OnnxModelVariant) : SettingsEvent
    data class SetStudioVocalPassEnabled(val enabled: Boolean) : SettingsEvent
    data object ClearExportCache : SettingsEvent
    data object RefreshStorage : SettingsEvent
}

data class SettingsUiState(
    val themePreference: ThemePreference = ThemePreference.DARK,
    val selectedWhisperVariant: WhisperModelVariant = WhisperModelVariant.TINY,
    val installedVariants: Set<WhisperModelVariant> = emptySet(),
    val whisperState: WhisperModelState = WhisperModelState.NotInstalled,
    val selectedOnnxVariant: OnnxModelVariant = OnnxModelVariant.PARAKEET_TDT_V2_EN,
    val installedOnnxVariants: Set<OnnxModelVariant> = emptySet(),
    val onnxState: OnnxModelState = OnnxModelState.NotInstalled,
    val preferredVocalIsolator: OnnxModelVariant = OnnxModelVariant.SPLEETER_2STEM_FP16,
    val studioVocalPassEnabled: Boolean = false,
    val storage: StorageBreakdown = StorageBreakdown(),
    val privacyPolicyText: String = "",
    val appVersionName: String = "",
    val lastStatusMessage: String? = null,
)

private data class ReactiveSettingsSnapshot(
    val themePreference: ThemePreference,
    val selectedVariant: WhisperModelVariant,
    val installedVariants: Set<WhisperModelVariant>,
    val whisperState: WhisperModelState,
)

class SettingsViewModel(
    private val themePreferencesStore: ThemePreferencesStore,
    private val privacyPolicyDataSource: PrivacyPolicyDataSource,
    private val appVersionName: String,
    private val whisperModelManager: WhisperModelManager,
    private val storageInspector: AppStorageInspector,
    private val onnxModelManager: OnnxModelManager? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState(appVersionName = appVersionName))
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()
    private var whisperDownloadJob: Job? = null
    private var onnxDownloadJob: Job? = null

    init {
        whisperModelManager.refreshState()
        onnxModelManager?.refreshStateAsync()
        val activeOnnx = onnxModelManager
        if (activeOnnx != null) {
            viewModelScope.launch {
                combine(
                    activeOnnx.selectedVariant,
                    activeOnnx.installedVariants,
                    activeOnnx.state,
                    activeOnnx.preferredVocalIsolator,
                    activeOnnx.studioVocalPassEnabled,
                ) { variant, installed, oState, prefVocal, studioPass ->
                    listOf(variant, installed, oState, prefVocal, studioPass)
                }.collect { values ->
                    @Suppress("UNCHECKED_CAST")
                    val variant = values[0] as OnnxModelVariant
                    @Suppress("UNCHECKED_CAST")
                    val installed = values[1] as Set<OnnxModelVariant>
                    val oState = values[2] as OnnxModelState
                    val prefVocal = values[3] as OnnxModelVariant
                    val studioPass = values[4] as Boolean
                    _uiState.update { current ->
                        current.copy(
                            selectedOnnxVariant = variant,
                            installedOnnxVariants = installed,
                            onnxState = oState,
                            preferredVocalIsolator = prefVocal,
                            studioVocalPassEnabled = studioPass,
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            combine(
                themePreferencesStore.themePreference,
                whisperModelManager.selectedVariant,
                whisperModelManager.installedVariants,
                whisperModelManager.state,
            ) { pref, variant, installed, wState ->
                ReactiveSettingsSnapshot(pref, variant, installed, wState)
            }.collect { snap ->
                _uiState.update { current ->
                    current.copy(
                        themePreference = snap.themePreference,
                        selectedWhisperVariant = snap.selectedVariant,
                        installedVariants = snap.installedVariants,
                        whisperState = snap.whisperState,
                    )
                }
            }
        }
        viewModelScope.launch {
            try {
                val policy = withContext(ioDispatcher) { privacyPolicyDataSource.loadPolicyText() }
                val breakdown = withContext(ioDispatcher) { storageInspector.inspect() }
                _uiState.update { it.copy(privacyPolicyText = policy, storage = breakdown) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ignored: Exception) {
                _uiState.update { it.copy(lastStatusMessage = "Could not inspect local storage.") }
            }
        }
    }

    fun onEvent(event: SettingsEvent) {
        when (event) {
            is SettingsEvent.SelectThemePreference -> viewModelScope.launch {
                themePreferencesStore.setThemePreference(event.preference)
            }
            is SettingsEvent.SelectWhisperVariant -> {
                whisperModelManager.selectVariant(event.variant)
            }
            SettingsEvent.DownloadWhisperModel -> {
                if (whisperDownloadJob?.isActive == true ||
                    whisperModelManager.state.value is WhisperModelState.Downloading
                ) return
                whisperDownloadJob = viewModelScope.launch {
                    val variant = whisperModelManager.selectedVariant.value
                    try {
                        withContext(ioDispatcher) { whisperModelManager.downloadModel(variant) }
                        refreshStorageInternal()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (ignored: Exception) {
                        _uiState.update { it.copy(lastStatusMessage = "Model download failed.") }
                    }
                }
            }
            SettingsEvent.CancelWhisperDownload -> {
                whisperModelManager.cancelActiveDownload()
            }
            SettingsEvent.DeleteWhisperModel -> viewModelScope.launch {
                val variant = whisperModelManager.selectedVariant.value
                try {
                    withContext(ioDispatcher) { whisperModelManager.deleteModelAwait(variant) }
                    refreshStorageInternal()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (ignored: Exception) {
                    _uiState.update { it.copy(lastStatusMessage = "Could not delete model.") }
                }
            }
            is SettingsEvent.SelectOnnxVariant -> {
                onnxModelManager?.selectVariant(event.variant)
            }
            is SettingsEvent.SelectPreferredVocalIsolator -> {
                onnxModelManager?.setPreferredVocalIsolator(event.variant)
            }
            is SettingsEvent.SetStudioVocalPassEnabled -> {
                onnxModelManager?.setStudioVocalPassEnabled(event.enabled)
            }
            SettingsEvent.DownloadOnnxModel -> {
                val manager = onnxModelManager ?: return
                if (onnxDownloadJob?.isActive == true ||
                    manager.state.value is OnnxModelState.Downloading
                ) return
                onnxDownloadJob = viewModelScope.launch {
                    val variant = manager.selectedVariant.value
                    try {
                        withContext(ioDispatcher) { manager.downloadModel(variant) }
                        refreshStorageInternal()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (ignored: Exception) {
                        _uiState.update { it.copy(lastStatusMessage = "Lyrics AI model download failed.") }
                    }
                }
            }
            SettingsEvent.CancelOnnxDownload -> {
                onnxModelManager?.cancelActiveDownload()
            }
            SettingsEvent.DeleteOnnxModel -> viewModelScope.launch {
                val manager = onnxModelManager ?: return@launch
                val variant = manager.selectedVariant.value
                try {
                    withContext(ioDispatcher) { manager.deleteModelAwait(variant) }
                    refreshStorageInternal()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (ignored: Exception) {
                    _uiState.update { it.copy(lastStatusMessage = "Could not delete Lyrics AI model.") }
                }
            }
            SettingsEvent.ClearExportCache -> viewModelScope.launch {
                try {
                    val freed = withContext(ioDispatcher) { storageInspector.clearExportCache() }
                    refreshStorageInternal()
                    _uiState.update {
                        it.copy(lastStatusMessage = "Cleared ${formatBytes(freed)} from export cache.")
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (ignored: Exception) {
                    _uiState.update { it.copy(lastStatusMessage = "Could not clear export cache.") }
                }
            }
            SettingsEvent.RefreshStorage -> viewModelScope.launch {
                refreshStorageInternal()
            }
        }
    }

    private suspend fun refreshStorageInternal() {
        try {
            val breakdown = withContext(ioDispatcher) { storageInspector.inspect() }
            _uiState.update { it.copy(storage = breakdown) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ignored: Exception) {
            _uiState.update { it.copy(lastStatusMessage = "Could not refresh storage usage.") }
        }
    }

    companion object {
        fun provideFactory(
            themePreferencesStore: ThemePreferencesStore,
            privacyPolicyDataSource: PrivacyPolicyDataSource,
            appVersionName: String,
            whisperModelManager: WhisperModelManager,
            storageInspector: AppStorageInspector,
            onnxModelManager: OnnxModelManager? = null,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                SettingsViewModel(
                    themePreferencesStore = themePreferencesStore,
                    privacyPolicyDataSource = privacyPolicyDataSource,
                    appVersionName = appVersionName,
                    whisperModelManager = whisperModelManager,
                    storageInspector = storageInspector,
                    onnxModelManager = onnxModelManager,
                    ioDispatcher = ioDispatcher,
                ) as T
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    onNavigateBack: () -> Unit,
    onOpenQaLab: (() -> Unit)? = null,
) {
    val isDownloading = uiState.whisperState is WhisperModelState.Downloading
    var confirmDeleteOnnx by remember { mutableStateOf(false) }

    if (confirmDeleteOnnx) {
        AlertDialog(
            onDismissRequest = { confirmDeleteOnnx = false },
            title = { Text("Delete Lyrics AI Model?") },
            text = {
                Text("Remove ${uiState.selectedOnnxVariant.displayName} from local storage? You can download it again anytime.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeleteOnnx = false
                        onEvent(SettingsEvent.DeleteOnnxModel)
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteOnnx = false }) {
                    Text("Cancel")
                }
            },
        )
    }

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
                title = { Text("Settings & Privacy") },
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
            // 1. Theme
            SettingsSectionCard(title = "Studio Theme") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(items = ThemePreference.entries, key = { it.name }) { pref ->
                        FilterChip(
                            selected = uiState.themePreference == pref,
                            onClick = { onEvent(SettingsEvent.SelectThemePreference(pref)) },
                            label = { Text(pref.label) },
                        )
                    }
                }
            }

            // 2. Offline Whisper Speech Model
            SettingsSectionCard(title = "Offline Speech Recognition (Whisper)") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(items = WhisperModelVariant.entries, key = { it.name }) { variant ->
                        val installedTag = if (variant in uiState.installedVariants) " ✓" else ""
                        FilterChip(
                            selected = uiState.selectedWhisperVariant == variant,
                            enabled = !isDownloading,
                            onClick = { onEvent(SettingsEvent.SelectWhisperVariant(variant)) },
                            label = { Text("${variant.name}$installedTag") },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                when (val ws = uiState.whisperState) {
                    WhisperModelState.NotInstalled -> {
                        Text(
                            text = "Model not downloaded. Captions work offline using local fallback until installed.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = { onEvent(SettingsEvent.DownloadWhisperModel) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Download ${uiState.selectedWhisperVariant.name}")
                        }
                    }
                    is WhisperModelState.Downloading -> {
                        Text("Downloading model... ${ws.percent}%", style = MaterialTheme.typography.bodySmall)
                        Spacer(modifier = Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { (ws.percent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { onEvent(SettingsEvent.CancelWhisperDownload) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Cancel Download")
                        }
                    }
                    is WhisperModelState.Installed -> {
                        Text(
                            text = "Installed locally (${formatBytes(ws.sizeBytes)}) · SHA-256 verified",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { onEvent(SettingsEvent.DeleteWhisperModel) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Delete Model")
                        }
                    }
                    is WhisperModelState.Error -> {
                        Text(
                            text = ws.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = { onEvent(SettingsEvent.DownloadWhisperModel) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Retry Download")
                        }
                    }
                }
            }

            // 2b. Offline Lyrics AI Models (sherpa-onnx)
            SettingsSectionCard(title = "Offline Lyrics AI Models (sherpa-onnx)") {
                val isOnnxDownloading = uiState.onnxState is OnnxModelState.Downloading
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(items = OnnxModelVariant.entries, key = { it.id }) { variant ->
                        val installed = variant in uiState.installedOnnxVariants
                        FilterChip(
                            selected = uiState.selectedOnnxVariant == variant,
                            enabled = !isOnnxDownloading,
                            onClick = { onEvent(SettingsEvent.SelectOnnxVariant(variant)) },
                            label = {
                                Text(if (installed) "${variant.shortLabel} ✓" else variant.shortLabel)
                            },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "${uiState.selectedOnnxVariant.displayName} — ${uiState.selectedOnnxVariant.roleLabel}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(8.dp))
                when (val os = uiState.onnxState) {
                    OnnxModelState.NotInstalled -> {
                        Button(
                            onClick = { onEvent(SettingsEvent.DownloadOnnxModel) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Download ${uiState.selectedOnnxVariant.shortLabel}")
                        }
                    }
                    is OnnxModelState.Downloading -> {
                        Text(
                            text = "${os.stageLabel}... ${os.percent}%",
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { (os.percent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { onEvent(SettingsEvent.CancelOnnxDownload) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text("Cancel Download")
                        }
                    }
                    is OnnxModelState.Installed -> {
                        val shaLabel = when {
                            os.pinnedShaVerified -> " · SHA-256 verified"
                            os.sha256Prefix.isNotEmpty() -> " · SHA-256 ${os.sha256Prefix}"
                            else -> ""
                        }
                        Text(
                            text = "Installed locally (${formatBytes(os.sizeBytes)})$shaLabel",
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { confirmDeleteOnnx = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text("Delete Lyrics Model")
                        }
                    }
                    is OnnxModelState.Error -> {
                        Text(
                            text = os.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = { onEvent(SettingsEvent.DownloadOnnxModel) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text("Retry Download")
                        }
                    }
                }

                // Vocal isolation status & controls (runs only on temporary ASR audio; full song untouched)
                val spleeterInstalled = OnnxModelVariant.SPLEETER_2STEM_FP16 in uiState.installedOnnxVariants
                val uvrInstalled = OnnxModelVariant.UVR_MDXNET_9482 in uiState.installedOnnxVariants
                val activeVocalLabel = when {
                    uvrInstalled && (uiState.preferredVocalIsolator == OnnxModelVariant.UVR_MDXNET_9482 || !spleeterInstalled) ->
                        "UVR MDX-Net 9482 (Studio)"
                    spleeterInstalled ->
                        "Spleeter 2-Stem FP16 (Fast)"
                    else ->
                        "Off (optional — download Spleeter or UVR above)"
                }
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Vocal Isolation for Parakeet: $activeVocalLabel",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Isolates vocals only for caption AI. Your full original music stays untouched in editing, playback, and export.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (spleeterInstalled && uvrInstalled) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = uiState.preferredVocalIsolator == OnnxModelVariant.SPLEETER_2STEM_FP16,
                            onClick = {
                                onEvent(SettingsEvent.SelectPreferredVocalIsolator(OnnxModelVariant.SPLEETER_2STEM_FP16))
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                            label = { Text("Spleeter · Fast") },
                        )
                        FilterChip(
                            selected = uiState.preferredVocalIsolator == OnnxModelVariant.UVR_MDXNET_9482,
                            onClick = {
                                onEvent(SettingsEvent.SelectPreferredVocalIsolator(OnnxModelVariant.UVR_MDXNET_9482))
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                            label = { Text("UVR · Studio") },
                        )
                    }
                }
                if (spleeterInstalled || uvrInstalled) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "Studio Vocal Pass (2× slower)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Adds UVR polarity denoise and Demucs time-shift averaging for dense/reverb songs.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = uiState.studioVocalPassEnabled,
                            onCheckedChange = { onEvent(SettingsEvent.SetStudioVocalPassEnabled(it)) },
                        )
                    }
                }
            }

            // 3. Storage
            SettingsSectionCard(title = "Local Storage") {
                Text(
                    text = "Projects & Media: ${formatBytes(uiState.storage.projectsAndMediaBytes)}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                )
                Text(
                    text = "Offline Models: ${formatBytes(uiState.storage.whisperModelsBytes)}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                )
                Text(
                    text = "Export Cache: ${formatBytes(uiState.storage.exportCacheBytes)}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { onEvent(SettingsEvent.ClearExportCache) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.CleaningServices, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Clear Export Cache")
                }
                val msg = uiState.lastStatusMessage
                if (msg != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(msg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }

            // 4. Offline Privacy Guarantee
            SettingsSectionCard(title = "Offline Privacy") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.PrivacyTip,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Zero Cloud Uploads · Local-Only Processing", style = MaterialTheme.typography.labelLarge)
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = uiState.privacyPolicyText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 5. Debug QA Lab (debug builds only)
            if (onOpenQaLab != null) {
                SettingsSectionCard(title = "Developer Tools") {
                    Button(
                        onClick = onOpenQaLab,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.BugReport, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Open Debug QA Lab")
                    }
                }
            }

            Text(
                text = "Version ${uiState.appVersionName}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(10.dp))
            content()
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}
