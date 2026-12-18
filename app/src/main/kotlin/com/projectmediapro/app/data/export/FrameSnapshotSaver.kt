package com.projectmediapro.app.data.export

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

interface FrameSnapshotSaver {
    suspend fun savePngToGallery(sourcePng: File, projectTitle: String): String
    suspend fun savePngToUri(sourcePng: File, destinationUri: String)
}

fun buildSnapshotFileName(
    title: String,
    timestampMs: Long,
    zone: TimeZone = TimeZone.getDefault(),
): String {
    val clean = buildString(title.length) {
        for (ch in title) {
            if (ch.isLetterOrDigit() || ch == ' ' || ch == '-' || ch == '_') append(ch)
        }
    }.trim().take(40).trim().ifEmpty { "Project" }
    val format = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply { timeZone = zone }
    return "$clean-frame-${format.format(Date(timestampMs))}.png"
}

class AndroidFrameSnapshotSaver(
    context: Context,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : FrameSnapshotSaver {

    private val appContext = context.applicationContext

    override suspend fun savePngToGallery(sourcePng: File, projectTitle: String): String =
        withContext(ioDispatcher) {
            if (!sourcePng.isFile || sourcePng.length() <= 0L) {
                throw IOException("Snapshot PNG file is missing or empty")
            }
            val fileName = buildSnapshotFileName(projectTitle, clockMs())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                insertAndCopyPng(sourcePng, fileName)
            } else {
                saveViaLegacyPicturesDir(sourcePng, fileName)
            }
        }

    override suspend fun savePngToUri(sourcePng: File, destinationUri: String) {
        withContext(ioDispatcher) {
            if (!sourcePng.isFile || sourcePng.length() <= 0L) {
                throw IOException("Snapshot PNG file is missing or empty")
            }
            try {
                val parsedUri = Uri.parse(destinationUri)
                if (parsedUri.scheme != ContentResolver.SCHEME_CONTENT) {
                    throw IOException("Only content:// destination URIs are supported")
                }
                copyPngToUri(sourcePng, parsedUri, mode = "wt")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IOException) {
                throw error
            } catch (error: RuntimeException) {
                throw IOException("Could not save frame snapshot", error)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun insertAndCopyPng(source: File, fileName: String): String {
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ProjectMediaPro")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Could not create gallery entry for snapshot")
        try {
            copyPngToUri(source, uri, mode = "w")
            val publish = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            val updated = resolver.update(uri, publish, null, null)
            if (updated <= 0) throw IOException("Could not publish snapshot to gallery")
            return uri.toString()
        } catch (cancelled: CancellationException) {
            runCatching { resolver.delete(uri, null, null) }
            throw cancelled
        } catch (error: IOException) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw IOException("Could not copy snapshot to gallery", error)
        }
    }

    private suspend fun saveViaLegacyPicturesDir(source: File, fileName: String): String {
        val baseDir = appContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: appContext.filesDir
        val dir = File(baseDir, "ProjectMediaPro").apply { mkdirs() }
        val target = File(dir, fileName)
        try {
            FileOutputStream(target).use { out ->
                FileInputStream(source).use { input ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read < 0) break
                        out.write(buf, 0, read)
                    }
                    out.flush()
                }
            }
            return target.absolutePath
        } catch (cancelled: CancellationException) {
            runCatching { if (target.exists()) target.delete() }
            throw cancelled
        } catch (error: IOException) {
            runCatching { if (target.exists()) target.delete() }
            throw error
        } catch (error: Exception) {
            runCatching { if (target.exists()) target.delete() }
            throw IOException("Could not save snapshot to pictures directory", error)
        }
    }

    private suspend fun copyPngToUri(source: File, uri: Uri, mode: String = "w") {
        val outStream = appContext.contentResolver.openOutputStream(uri, mode)
            ?: throw IOException("Could not open destination for snapshot")
        outStream.use { out ->
            FileInputStream(source).use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buf)
                    if (read < 0) break
                    out.write(buf, 0, read)
                }
                out.flush()
            }
        }
    }
}
