package com.projectmediapro.app.editor


import com.projectmediapro.core.model.Project
import com.projectmediapro.feature.captions.CaptionDocument


/**
 * Narrow persistence ports so the editor state core is fully unit-testable on the JVM
 * and never depends on the concrete repository/storage surface. Real adapters live in
 * [EditorPortAdapters] and are the only files touching the data layer.
 */
interface EditorProjectPersistence {
    suspend fun load(projectId: String): Project?
    suspend fun save(project: Project)
}


/** Resolved, health-checked media snapshot used to sync UI state after every commit. */
data class EditorMediaIndex(
    val overlayFilePaths: Map<String, String> = emptyMap(),
    val clipFilePaths: Map<String, String> = emptyMap(),
    val missingClipIds: List<String> = emptyList(),
)


interface EditorMediaIndexPort {
    /** Performs disk health checks; callers must invoke this off the main thread. */
    fun index(project: Project): EditorMediaIndex
}


interface EditorCaptionStore {
    suspend fun load(projectId: String): CaptionDocument?
    suspend fun save(document: CaptionDocument)
    suspend fun delete(projectId: String)
}
