package com.projectmediapro.core.model

import kotlinx.serialization.Serializable

@Serializable
data class ProjectBackupEntry(
    val path: String,
    val sha256: String,
    val sizeBytes: Long,
)

@Serializable
data class ProjectBackupManifest(
    val projectId: String,
    val projectTitle: String,
    val manifestVersion: Int = CURRENT_MANIFEST_VERSION,
    val projectSchemaVersion: Int = Project.CURRENT_SCHEMA_VERSION,
    val projectJsonPath: String = PROJECT_JSON_ENTRY,
    val captionJsonPath: String? = null,
    val entries: List<ProjectBackupEntry> = emptyList(),
    val createdAt: Long = 0L,
    val totalBytes: Long = 0L,
) {
    fun entryFor(path: String): ProjectBackupEntry? = entries.firstOrNull { it.path == path }

    companion object {
        const val CURRENT_MANIFEST_VERSION: Int = 1
        const val PROJECT_JSON_ENTRY: String = "project.json"
        const val CAPTION_JSON_ENTRY: String = "captions.json"
        const val MANIFEST_ENTRY: String = "manifest.json"
        const val MEDIA_PREFIX: String = "media/"
        const val FONT_PREFIX: String = "fonts/"
        const val FILE_EXTENSION: String = ".pmp.zip"
    }
}
