package com.projectmediapro.app.data.media

import java.util.Locale

data class ImportedAudio(
    val relativePath: String,
    val durationMs: Long,
    val sampleRateHz: Int = 44_100,
    val channelCount: Int = 2,
    val displayName: String = "",
)

interface AudioImporter {
    suspend fun importAudio(
        projectId: String,
        sourceUri: String,
    ): ImportedAudio

    suspend fun importAudio(
        projectId: String,
        sourceUri: String,
        onProgress: (percent: Int) -> Unit,
    ): ImportedAudio = importAudio(projectId, sourceUri)
}

fun audioExtensionFor(mimeType: String?): String {
    val normalized = mimeType
        ?.substringBefore(';')
        ?.trim()
        ?.lowercase(Locale.US)
        .orEmpty()
    return when (normalized) {
        "audio/mpeg", "audio/mp3" -> "mp3"
        "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
        "audio/ogg", "audio/vorbis", "audio/opus", "application/ogg" -> "ogg"
        "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave" -> "wav"
        "audio/flac", "audio/x-flac" -> "flac"
        "audio/aac", "audio/aacp", "audio/x-aac" -> "aac"
        else -> "m4a"
    }
}

fun audioMimeFromExtension(extension: String?): String? {
    val ext = extension?.trim()?.lowercase(Locale.US).orEmpty()
    return when (ext) {
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "aac" -> "audio/aac"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        "ogg", "opus" -> "audio/ogg"
        else -> null
    }
}
