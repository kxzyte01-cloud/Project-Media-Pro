package com.projectmediapro.app.data.media

import java.util.Locale

data class ImportedOverlay(
    val relativePath: String,
    val width: Int,
    val height: Int,
    val isVideo: Boolean = false,
    val durationMs: Long = 0L,
    val displayName: String = "",
)

interface OverlayImporter {
    suspend fun importOverlay(projectId: String, sourceUri: String): ImportedOverlay

    suspend fun importOverlay(
        projectId: String,
        sourceUri: String,
        onProgress: (percent: Int) -> Unit,
    ): ImportedOverlay = importOverlay(projectId, sourceUri)
}

fun imageExtensionFor(mimeType: String?): String {
    val normalized = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
    return when (normalized) {
        "image/png" -> "png"
        "image/jpeg", "image/jpg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/heic", "image/heif" -> "heic"
        else -> "png"
    }
}

fun imageMimeFromExtension(extension: String?): String? {
    val ext = extension?.trim()?.lowercase(Locale.US).orEmpty()
    return when (ext) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "heic", "heif" -> "image/heic"
        else -> null
    }
}

fun videoExtensionFor(mimeType: String?): String {
    val normalized = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
    return when (normalized) {
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        "video/3gpp" -> "3gp"
        "video/x-matroska" -> "mkv"
        "video/quicktime" -> "mov"
        else -> "mp4"
    }
}

fun videoMimeFromExtension(extension: String?): String? {
    val ext = extension?.trim()?.lowercase(Locale.US).orEmpty()
    return when (ext) {
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "3gp" -> "video/3gpp"
    "avi" -> "video/x-msvideo"
        else -> null
    }
}
