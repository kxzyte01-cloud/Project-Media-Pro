package com.projectmediapro.app.data.project

interface ProjectCaptionBridge {
    suspend fun loadCaptionJson(projectId: String): String?
    suspend fun saveCaptionJson(projectId: String, json: String)
    suspend fun deleteCaptions(projectId: String)
    suspend fun copyCaptions(sourceProjectId: String, targetProjectId: String)

    companion object {
        val NONE: ProjectCaptionBridge = object : ProjectCaptionBridge {
            override suspend fun loadCaptionJson(projectId: String): String? = null
            override suspend fun saveCaptionJson(projectId: String, json: String) = Unit
            override suspend fun deleteCaptions(projectId: String) = Unit
            override suspend fun copyCaptions(sourceProjectId: String, targetProjectId: String) = Unit
        }
    }
}
