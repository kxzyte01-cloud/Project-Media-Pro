package com.projectmediapro.app.data.project

import com.projectmediapro.core.model.Project

interface ProjectRepository {
    companion object {
        const val MAX_TITLE_LENGTH = 60
    }

    suspend fun listProjects(): List<Project>
    suspend fun getProject(id: String): Project?
    suspend fun createProject(title: String): Project
    suspend fun saveProject(project: Project)
    suspend fun deleteProject(id: String)
    suspend fun duplicateProject(id: String, copySuffix: String = "Copy"): Project? = null
    suspend fun renameProject(id: String, newTitle: String): Project? = null
    suspend fun saveDraft(project: Project) {}
    suspend fun loadDraft(projectId: String): Project? = null
    suspend fun clearDraft(projectId: String) {}
    suspend fun recoveryCandidate(projectId: String): Project? = null
    suspend fun listRecoverableDrafts(): List<Project> = emptyList()
    suspend fun listUnsupportedSchemaVersions(): List<Int> = emptyList()
}
