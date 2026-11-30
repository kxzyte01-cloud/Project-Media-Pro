package com.projectmediapro.app.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import com.projectmediapro.feature.captions.WhisperModelState
import com.projectmediapro.feature.captions.WhisperModelVariant
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.projectmediapro.app.R
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.projectmediapro.app.BuildConfig
import com.projectmediapro.app.qa.QaLabDefaults
import com.projectmediapro.core.designsystem.component.MediaProTopBar
import com.projectmediapro.core.designsystem.component.SectionHeader
import com.projectmediapro.core.designsystem.theme.MediaProShapes
import com.projectmediapro.core.designsystem.theme.MediaProSpacing

@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    onNavigateBack: () -> Unit,
    onOpenQaLab: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            MediaProTopBar(
                title = stringResource(R.string.settings_title),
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = MediaProSpacing.Medium),
        ) {
            SectionHeader(title = stringResource(R.string.settings_section_appearance))
            AppearanceSelector(
                selected = uiState.themePreference,
                onSelect = { onEvent(SettingsEvent.SelectTheme(it)) },
            )

            SectionHeader(title = stringResource(R.string.settings_section_whisper))
            WhisperModelCard(
                state = uiState.whisperModelState,
                selectedVariant = uiState.selectedWhisperVariant,
                installedVariants = uiState.installedWhisperVariants,
                onSelectVariant = { onEvent(SettingsEvent.SelectWhisperVariant(it)) },
                onDownload = { onEvent(SettingsEvent.DownloadWhisperModel) },
                onCancel = { onEvent(SettingsEvent.CancelWhisperDownload) },
                onDelete = { onEvent(SettingsEvent.DeleteWhisperModel) },
            )

            if (uiState.storageSnapshot != null) {
                SectionHeader(title = stringResource(R.string.settings_section_storage))
                StorageDiagnosticsCard(
                    snapshot = uiState.storageSnapshot,
                    isClearingCache = uiState.isClearingCache,
                    lastClearedCacheBytes = uiState.lastClearedCacheBytes,
                    onClearCache = { onEvent(SettingsEvent.ClearExportCache) },
                )
            }

            SectionHeader(title = stringResource(R.string.settings_section_privacy))
            Surface(
                shape = MediaProShapes.Medium,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = uiState.privacyPolicyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(MediaProSpacing.Medium),
                )
            }

            SectionHeader(title = stringResource(R.string.settings_section_about))
            AboutRow(
                label = stringResource(R.string.settings_about_app_name_label),
                value = stringResource(R.string.app_name),
            )
            var secretTapCount by remember { mutableIntStateOf(0) }
            val canOpenQaLab = BuildConfig.DEBUG && onOpenQaLab != null
            AboutRow(
                label = stringResource(R.string.settings_about_version_label),
                value = uiState.appVersionName,
                onClick = if (canOpenQaLab) {
                    {
                        val next = secretTapCount + 1
                        if (next >= QaLabDefaults.SECRET_TAP_THRESHOLD) {
                            secretTapCount = 0
                            onOpenQaLab?.invoke()
                        } else {
                            secretTapCount = next
                        }
                    }
                } else {
                    null
                },
            )
            if (canOpenQaLab && secretTapCount in 2 until QaLabDefaults.SECRET_TAP_THRESHOLD) {
                Text(
                    text = stringResource(
                        R.string.qa_lab_secret_tap_hint,
                        QaLabDefaults.SECRET_TAP_THRESHOLD - secretTapCount,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(bottom = MediaProSpacing.Small),
                )
            }
            AboutRow(
                label = stringResource(R.string.settings_about_license_label),
                value = stringResource(R.string.settings_about_license_value),
            )
            Spacer(modifier = Modifier.height(MediaProSpacing.ExtraLarge))
        }
    }
}

@Composable
private fun AppearanceSelector(
    selected: ThemePreference,
    onSelect: (ThemePreference) -> Unit,
) {
    val options = listOf(
        ThemePreference.SYSTEM to stringResource(R.string.settings_theme_system),
        ThemePreference.LIGHT to stringResource(R.string.settings_theme_light),
        ThemePreference.DARK to stringResource(R.string.settings_theme_dark),
    )

    Column(modifier = Modifier.selectableGroup()) {
        options.forEach { (preference, label) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = MediaProSpacing.MinTouchTarget)
                    .selectable(
                        selected = (preference == selected),
                        onClick = { onSelect(preference) },
                        role = Role.RadioButton,
                    )
                    .padding(horizontal = MediaProSpacing.Small),
            ) {
                RadioButton(
                    selected = (preference == selected),
                    onClick = null,
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(start = MediaProSpacing.Medium),
                )
            }
        }
    }
}

@Composable
private fun WhisperModelCard(
    state: WhisperModelState,
    selectedVariant: WhisperModelVariant,
    installedVariants: Set<WhisperModelVariant>,
    onSelectVariant: (WhisperModelVariant) -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    val isDownloading = state is WhisperModelState.Downloading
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
                text = stringResource(R.string.settings_whisper_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_whisper_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(MediaProSpacing.Small),
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            ) {
                WhisperModelVariant.entries.forEach { variant ->
                    val isSelected = variant == selectedVariant
                    val isReady = variant in installedVariants
                    Surface(
                        shape = MediaProShapes.Small,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        border = BorderStroke(
                            width = MediaProSpacing.BorderThin,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = MediaProSpacing.MinTouchTarget)
                            .selectable(
                                selected = isSelected,
                                enabled = !isDownloading,
                                role = Role.RadioButton,
                                onClick = { onSelectVariant(variant) },
                            ),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(
                                horizontal = MediaProSpacing.ExtraSmall,
                                vertical = MediaProSpacing.Small,
                            ),
                        ) {
                            Text(
                                text = stringResource(whisperVariantNameRes(variant)),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            Text(
                                text = if (isReady) {
                                    stringResource(R.string.settings_whisper_variant_ready)
                                } else {
                                    stringResource(R.string.settings_whisper_variant_size, variant.approxMb)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isReady) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                }
            }
            when (state) {
                WhisperModelState.NotInstalled -> {
                    Button(
                        onClick = onDownload,
                        shape = MediaProShapes.Small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(
                                R.string.settings_whisper_download_variant,
                                stringResource(whisperVariantNameRes(selectedVariant)),
                                selectedVariant.approxMb,
                            ),
                        )
                    }
                }
                is WhisperModelState.Downloading -> {
                    Text(
                        text = stringResource(R.string.settings_whisper_downloading, state.percent),
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    LinearProgressIndicator(
                        progress = { (state.percent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(
                        onClick = onCancel,
                        shape = MediaProShapes.Small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = stringResource(R.string.settings_whisper_cancel))
                    }
                }
                is WhisperModelState.Installed -> {
                    val sizeMb = ((state.sizeBytes / (1024L * 1024L)).coerceAtLeast(1L)).toInt()
                    Text(
                        text = stringResource(R.string.settings_whisper_installed, sizeMb),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    OutlinedButton(
                        onClick = onDelete,
                        shape = MediaProShapes.Small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_whisper_delete),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                WhisperModelState.Error -> {
                    Text(
                        text = stringResource(R.string.settings_whisper_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Button(
                        onClick = onDownload,
                        shape = MediaProShapes.Small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = stringResource(R.string.settings_whisper_retry))
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutRow(
    label: String,
    value: String,
    onClick: (() -> Unit)? = null,
) {
    val rowModifier = if (onClick != null) {
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = MediaProSpacing.MinTouchTarget)
            .clickable(onClick = onClick)
            .padding(vertical = MediaProSpacing.Small)
    } else {
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = MediaProSpacing.MinTouchTarget)
            .padding(vertical = MediaProSpacing.Small)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = rowModifier,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}


private fun whisperVariantNameRes(variant: WhisperModelVariant): Int = when (variant) {
    WhisperModelVariant.TINY -> R.string.settings_whisper_variant_tiny
    WhisperModelVariant.BASE -> R.string.settings_whisper_variant_base
    WhisperModelVariant.SMALL -> R.string.settings_whisper_variant_small
}

@Composable
private fun StorageDiagnosticsCard(
    snapshot: AppStorageSnapshot,
    isClearingCache: Boolean,
    lastClearedCacheBytes: Long?,
    onClearCache: () -> Unit,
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
            StorageMetricRow(
                label = stringResource(R.string.settings_storage_projects_label),
                value = AppStorageInspector.formatBytes(snapshot.projectsMediaBytes),
            )
            StorageMetricRow(
                label = stringResource(R.string.settings_storage_whisper_label),
                value = AppStorageInspector.formatBytes(snapshot.whisperModelsBytes),
            )
            StorageMetricRow(
                label = stringResource(R.string.settings_storage_cache_label),
                value = AppStorageInspector.formatBytes(snapshot.exportCacheBytes),
            )
            if (lastClearedCacheBytes != null && lastClearedCacheBytes > 0L) {
                Text(
                    text = stringResource(
                        R.string.settings_storage_cache_cleared,
                        AppStorageInspector.formatBytes(lastClearedCacheBytes),
                    ),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFeatureSettings = "tnum",
                    ),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            OutlinedButton(
                onClick = onClearCache,
                enabled = !isClearingCache && snapshot.exportCacheBytes > 0L,
                shape = MediaProShapes.Small,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = MediaProSpacing.MinTouchTarget),
            ) {
                if (isClearingCache) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text(text = stringResource(R.string.settings_storage_clear_cache))
                }
            }
        }
    }
}

@Composable
private fun StorageMetricRow(
    label: String,
    value: String,
) {
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontFeatureSettings = "tnum",
            ),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
