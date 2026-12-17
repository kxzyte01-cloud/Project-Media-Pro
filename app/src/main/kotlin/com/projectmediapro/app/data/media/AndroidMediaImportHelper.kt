package com.projectmediapro.app.data.media

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.projectmediapro.app.data.export.isNoSpaceError
import com.projectmediapro.app.data.media.VideoImportException.Reason
import java.io.File
import java.util.Locale
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.CancellationException

private const val HEADROOM_BYTES = 64L * 1024L * 1024L
private const val MAX_IMPORT_BYTES = 4L * 1024L * 1024L * 1024L
private const val OCTET_STREAM = "application/octet-stream"
private val NON_MEDIA_JUNK_EXTENSIONS = setOf(
    "nomedia", "database", "db", "db-wal", "db-shm", "sqlite", "txt", "log",
    "pdf", "apk", "zip", "rar", "7z", "json", "xml", "html", "htm", "csv",
    "doc", "docx", "xls", "xlsx", "ppt", "pptx", "tmp", "bak", "ini", "cfg",
)

internal fun <T> copyValidatedMediaFromContentUri(
    appContext: Context,
    storage: ProjectMediaStorage,
    projectId: String,
    sourceUri: String,
    allowedMimePrefixes: List<String>,
    fallbackExtension: String,
    clipIdProvider: () -> String,
    extensionForMime: (String?) -> String,
    sniffMime: (String?) -> String? = { null },
    checkActive: () -> Unit,
    onProgress: (Int) -> Unit = {},
    validateFile: (File) -> T,
): Pair<String, T> {
    val uri = Uri.parse(sourceUri)
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
        throw VideoImportException(Reason.UNREADABLE)
    }

    val resolver = appContext.contentResolver
    val reportedMime = try {
        resolver.getType(uri)?.substringBefore(';')?.trim()?.lowercase(Locale.US)
    } catch (denied: SecurityException) {
        throw VideoImportException(Reason.UNREADABLE, denied)
    } catch (missing: FileNotFoundException) {
        throw VideoImportException(Reason.UNREADABLE, missing)
    }

    val resolvedMimeType = when {
        reportedMime.isNullOrEmpty() || reportedMime == OCTET_STREAM -> {
            val rawName = queryDisplayName(resolver, uri).trim()
            val ext = if (rawName.contains('.')) rawName.substringAfterLast('.', "").lowercase(Locale.US) else ""
            // Reject hidden/system junk files (.nomedia, .database, .thumbnails) and known non-media documents early,
            // while still allowing extensionless SAF URIs to fall through to MediaProbe / BitmapFactory validation.
            val isHiddenDotfile = rawName.startsWith(".") && rawName.indexOf('.', 1) < 0
            if (isHiddenDotfile || ext in NON_MEDIA_JUNK_EXTENSIONS) {
                throw VideoImportException(Reason.NOT_A_VIDEO)
            }
            sniffMime(ext)
        }
        allowedMimePrefixes.any { reportedMime.startsWith(it) } ||
            (allowedMimePrefixes.contains("audio/") && reportedMime == "application/ogg") -> reportedMime
        else -> throw VideoImportException(Reason.NOT_A_VIDEO)
    }

    val sourceSizeBytes = queryKnownSize(resolver, uri)
    if (sourceSizeBytes != null && sourceSizeBytes >= 0L) {
        if (sourceSizeBytes > MAX_IMPORT_BYTES) {
            throw VideoImportException(Reason.NO_SPACE)
        }
        val availableForFile = (storage.availableBytes() - HEADROOM_BYTES).coerceAtLeast(0L)
        if (sourceSizeBytes > availableForFile) {
            throw VideoImportException(Reason.NO_SPACE)
        }
    }

    val extension = if (resolvedMimeType != null) {
        extensionForMime(resolvedMimeType)
    } else {
        fallbackExtension
    }
    val relativePath = try {
        storage.clipRelativePath(projectId, clipIdProvider(), extension)
    } catch (invalidId: IllegalArgumentException) {
        throw VideoImportException(Reason.FAILED, invalidId)
    }

    val finalFile = storage.resolve(relativePath) ?: throw VideoImportException(Reason.FAILED)
    val partFile = File(finalFile.parentFile, "${finalFile.name}.part")

    var completed = false
    try {
        try {
            val inputStream = resolver.openInputStream(uri)
                ?: throw VideoImportException(Reason.UNREADABLE)
            val hasKnownSize = sourceSizeBytes != null && sourceSizeBytes > 0L
            var lastReportedPct = if (hasKnownSize) 0 else -1
            onProgress(lastReportedPct)
            inputStream.use { input ->
                var nextSpaceCheckBytes = 4L * 1024L * 1024L
                copyStreamAtomically(
                    input = input,
                    partFile = partFile,
                    finalFile = finalFile,
                    onChunk = { checkActive() },
                    onBytesCopied = { copiedBytes ->
                        if (copiedBytes > MAX_IMPORT_BYTES) {
                            throw VideoImportException(Reason.NO_SPACE)
                        }
                        if (copiedBytes >= nextSpaceCheckBytes) {
                            nextSpaceCheckBytes = copiedBytes + 4L * 1024L * 1024L
                            if (storage.availableBytes() < HEADROOM_BYTES) {
                                throw VideoImportException(Reason.NO_SPACE)
                            }
                        }
                        if (hasKnownSize && sourceSizeBytes != null) {
                            val pct = ((copiedBytes * 90L) / sourceSizeBytes).coerceIn(0L, 90L).toInt()
                            if (pct > lastReportedPct) {
                                lastReportedPct = pct
                                onProgress(pct)
                            }
                        }
                    },
                )
            }
            if (hasKnownSize && lastReportedPct < 92) {
                onProgress(92)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (known: VideoImportException) {
            throw known
        } catch (denied: SecurityException) {
            throw VideoImportException(Reason.UNREADABLE, denied)
        } catch (missing: FileNotFoundException) {
            throw VideoImportException(Reason.UNREADABLE, missing)
        } catch (ioError: IOException) {
            val reason = if (isNoSpaceError(ioError)) Reason.NO_SPACE else Reason.FAILED
            throw VideoImportException(reason, ioError)
        }

        checkActive()
        val validated = validateFile(finalFile)
        checkActive()
        if (sourceSizeBytes != null && sourceSizeBytes > 0L) {
            onProgress(96)
        }
        completed = true
        return relativePath to validated
    } finally {
        if (partFile.exists()) partFile.delete()
        if (!completed && finalFile.exists()) finalFile.delete()
    }
}

private fun queryKnownSize(resolver: ContentResolver, uri: Uri): Long? = try {
    resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val index = cursor.getColumnIndex(OpenableColumns.SIZE)
        if (index < 0 || cursor.isNull(index)) null else cursor.getLong(index)
    }
} catch (denied: SecurityException) {
    throw VideoImportException(Reason.UNREADABLE, denied)
} catch (missing: FileNotFoundException) {
    throw VideoImportException(Reason.UNREADABLE, missing)
} catch (ignored: RuntimeException) {
    null
}

internal fun resolveContentDisplayName(context: Context, sourceUri: String): String {
    val uri = runCatching { Uri.parse(sourceUri) }.getOrNull() ?: return ""
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return ""
    val raw = queryDisplayName(context.contentResolver, uri)
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .replace(Regex("[\r\n\t]+"), " ")
        .trim()
    return raw.take(120)
}

private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String = try {
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return@use ""
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index < 0 || cursor.isNull(index)) "" else cursor.getString(index).orEmpty()
    }.orEmpty()
} catch (ignored: RuntimeException) {
    ""
}
