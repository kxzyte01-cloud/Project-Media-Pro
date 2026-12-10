package com.projectmediapro.app.data.media


import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext


/**
 * Offline SAF helper for reading/writing `.srt` and `.lrc` lyric files with zero storage
 * permissions. Reads are hard-capped so accidentally picking a binary file can never OOM.
 * A leading UTF-8 BOM is stripped so the first cue/timestamp parses correctly.
 */
object SubtitleFileIo {
    const val MAX_SUBTITLE_BYTES = 2 * 1024 * 1024
    private const val BUFFER_BYTES = 8 * 1024
    private const val UTF8_BOM = "\uFEFF"


    suspend fun readSrtText(context: Context, uri: Uri): String = readSubtitleText(context, uri, Dispatchers.IO)


    suspend fun readSubtitleText(
        context: Context,
        uri: Uri,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): String = withContext(ioDispatcher) {
        val buffer = ByteArrayOutputStream()
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Unable to open subtitle stream")
            input.use { stream ->
                val chunk = ByteArray(BUFFER_BYTES)
                var total = 0
                while (true) {
                    ensureActive()
                    val read = stream.read(chunk)
                    if (read < 0) break
                    if (read == 0) continue
                    total += read
                    if (total > MAX_SUBTITLE_BYTES) throw IOException("Subtitle file exceeds 2 MB limit")
                    buffer.write(chunk, 0, read)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            throw error
        } catch (error: RuntimeException) {
            throw IOException("Could not read subtitle file", error)
        }
        buffer.toString(Charsets.UTF_8.name()).removePrefix(UTF8_BOM)
    }


    suspend fun writeSrtText(context: Context, uri: Uri, srtContent: String) {
        writeSubtitleText(context, uri, srtContent, Dispatchers.IO)
    }


    suspend fun writeSubtitleText(
        context: Context,
        uri: Uri,
        content: String,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) {
        withContext(ioDispatcher) {
            try {
                val output = context.contentResolver.openOutputStream(uri, "wt")
                    ?: throw IOException("Unable to open output stream for subtitle export")
                output.use { stream ->
                    stream.write(content.toByteArray(Charsets.UTF_8))
                    stream.flush()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IOException) {
                throw error
            } catch (error: RuntimeException) {
                throw IOException("Could not write subtitle file", error)
            }
        }
    }
}
