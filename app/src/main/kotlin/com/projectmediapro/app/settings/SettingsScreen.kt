package com.projectmediapro.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.projectmediapro.feature.captions.WhisperModelManager
import com.projectmediapro.feature.captions.WhisperModelState
import com.projectmediapro.feature.captions.WhisperModelVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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
    data object ClearExportCache : SettingsEvent
    data object RefreshStorage : SettingsEvent
}

data class SettingsUiState(
    val themePreference: ThemePreference = ThemePreference.DARK,
    val selectedWhisperVariant: WhisperModelVariant = WhisperModelVariant.TINY,
    val installedVariants: Set<WhisperModelVariant> = emptySet(),
    val whisperState: WhisperModelState = WhisperModelState.NotInstalled,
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
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState(appVersionName = appVersionName))
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        whisperModelManager.refreshState()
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
            SettingsEvent.DownloadWhisperModel -> viewModelScope.launch {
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

            // 3. Storage
            SettingsSectionCard(title = "Local Storage") {
                Text(
                    text = "Projects & Media: ${formatBytes(uiState.storage.projectsAndMediaBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = "Offline Models: ${formatBytes(uiState.storage.whisperModelsBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = "Export Cache: ${formatBytes(uiState.storage.exportCacheBytes)}",
                    style = MaterialTheme.typography.bodySmall,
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
