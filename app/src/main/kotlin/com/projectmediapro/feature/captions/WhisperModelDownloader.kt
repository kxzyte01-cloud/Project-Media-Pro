package com.projectmediapro.feature.captions


import com.projectmediapro.app.data.AtomicFileStore
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext


/**
 * The SOLE runtime network client in Project Media Pro.
 *
 * Hardened HTTPS-only downloader for optional, user-initiated Whisper models:
 * - SHA-256 is enforced on EVERY [WhisperDownloadSpec] (built-in or custom); a mismatched
 *   file is deleted and never promoted to the target path.
 * - Each live [HttpURLConnection] is published via [publishConnection] BEFORE
 *   `responseCode` is read, so cancelling mid-connect/mid-redirect immediately
 *   disconnects the active socket (audit finding 2).
 * - [openHttpsFollowingRedirects] is suspend, calls `ensureActive()` at the start of
 *   every hop, allows exactly [MAX_REDIRECTS] HTTPS-only redirects, and rejects any
 *   downgrade to HTTP (audit finding 3).
 * - Every hop is disconnected in catch AND finally, including when `responseCode`
 *   itself throws (audit finding 4).
 * - Socket errors raised by a user cancellation are converted back into
 *   [CancellationException] via `currentCoroutineContext().isActive`, so the UI never
 *   flashes a bogus "Socket closed" error (audit finding 5).
 * - Declared or streamed payloads beyond [WhisperDownloadSpec.maxAllowedBytes] fail
 *   with [WhisperDownloadFailure.Reason.TOO_LARGE], distinct from TOO_SMALL.
 */
class WhisperModelDownloader(
    private val connectionFactory: (String) -> HttpURLConnection = { url ->
        URL(url).openConnection() as HttpURLConnection
    },
    private val publishConnection: (HttpURLConnection?) -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {


    /**
     * Downloads, verifies (size + SHA-256 + GGML header), and atomically promotes the
     * model to [targetFile]. Returns the verified byte count. The target file only ever
     * appears on disk fully verified; partial/temp files are always cleaned up.
     */
    suspend fun download(
        spec: WhisperDownloadSpec,
        targetFile: File,
        onProgress: (Int) -> Unit = {},
    ): Long = withContext(ioDispatcher) {
        val parent = targetFile.parentFile
        if (parent != null) {
            AtomicFileStore.ensureDirectory(parent, "model download")
        }
        val tempFile = File(parent, "${targetFile.name}.${UUID.randomUUID()}.tmp")
        var connection: HttpURLConnection? = null
        var promoted = false
        try {
            connection = openHttpsFollowingRedirects(spec.url)
            val contentLength = connection.contentLengthLong
            if (contentLength > spec.maxAllowedBytes) {
                throw WhisperDownloadFailure(
                    reason = WhisperDownloadFailure.Reason.TOO_LARGE,
                    message = "The model file is larger than the maximum allowed size " +
                        "($contentLength bytes exceeds ${spec.maxAllowedBytes} bytes) and was rejected.",
                )
            }
            val totalBytes = if (contentLength > 0L) contentLength else spec.expectedBytes
            val digest = MessageDigest.getInstance("SHA-256")
            var downloadedBytes = 0L
            var lastPercent = -1
            connection.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE_BYTES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloadedBytes += read
                        if (downloadedBytes > spec.maxAllowedBytes) {
                            throw WhisperDownloadFailure(
                                reason = WhisperDownloadFailure.Reason.TOO_LARGE,
                                message = "The model download exceeded the maximum allowed size " +
                                    "(${spec.maxAllowedBytes} bytes) and was stopped.",
                            )
                        }
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        val percent = ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 99)
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress(percent)
                        }
                    }
                    output.flush()
                    output.fd.sync()
                }
            }
            if (contentLength > 0L && downloadedBytes != contentLength) {
                throw WhisperDownloadFailure(
                    reason = WhisperDownloadFailure.Reason.TRUNCATED,
                    message = "The model download was truncated ($downloadedBytes of $contentLength bytes).",
                )
            }
            if (downloadedBytes < spec.minValidBytes) {
                throw WhisperDownloadFailure(
                    reason = WhisperDownloadFailure.Reason.TOO_SMALL,
                    message = "The downloaded model is unexpectedly small ($downloadedBytes bytes).",
                )
            }
            val actualSha256 = sha256LowerHex(digest.digest())
            if (!actualSha256.equals(spec.sha256, ignoreCase = true)) {
                throw WhisperDownloadFailure(
                    reason = WhisperDownloadFailure.Reason.SHA256_MISMATCH,
                    message = "Model SHA-256 verification failed and the file was deleted. " +
                        "Expected ${spec.sha256}, got $actualSha256.",
                )
            }
            if (!hasValidGgmlModelHeader(tempFile)) {
                throw WhisperDownloadFailure(
                    reason = WhisperDownloadFailure.Reason.INVALID_MODEL,
                    message = "The downloaded file is not a valid GGML/GGUF Whisper model.",
                )
            }
            moveAtomically(tempFile, targetFile)
            promoted = true
            onProgress(100)
            downloadedBytes
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (!currentCoroutineContext().isActive) {
                throw CancellationException("Whisper model download cancelled.").apply {
                    initCause(failure)
                }
            }
            throw if (failure is WhisperDownloadFailure) failure else mapIoFailure(failure)
        } finally {
            connection?.let { active -> runCatching { active.disconnect() } }
            publishConnection(null)
            if (!promoted) {
                runCatching { tempFile.delete() }
            }
        }
    }


    /**
     * Opens the start URL following at most [MAX_REDIRECTS] HTTPS-only redirect hops.
     * Exactly [MAX_REDIRECTS] redirects are permitted; the next one fails with
     * [WhisperDownloadFailure.Reason.REDIRECT_LIMIT]. The winning 2xx connection is
     * returned with ownership transferred to the caller (which disconnects it).
     */
    private suspend fun openHttpsFollowingRedirects(startUrl: String): HttpURLConnection {
        var currentUrl = startUrl
        var redirectsFollowed = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val url = try {
                URL(currentUrl)
            } catch (malformed: MalformedURLException) {
                throw WhisperDownloadFailure(
                    reason = WhisperDownloadFailure.Reason.INSECURE_URL,
                    message = "Invalid model download URL: $currentUrl",
                    cause = malformed,
                )
            }
            if (!"https".equals(url.protocol, ignoreCase = true)) {
                throw WhisperDownloadFailure(
                    reason = WhisperDownloadFailure.Reason.INSECURE_URL,
                    message = "Only HTTPS model downloads are permitted (got ${url.protocol}).",
                )
            }
            var hop: HttpURLConnection? = null
            var ownershipTransferred = false
            try {
                val opened = connectionFactory(currentUrl)
                hop = opened
                opened.connectTimeout = CONNECT_TIMEOUT_MS
                opened.readTimeout = READ_TIMEOUT_MS
                opened.instanceFollowRedirects = false
                opened.requestMethod = "GET"
                opened.setRequestProperty("User-Agent", USER_AGENT)
                // Publish BEFORE responseCode so a cancel during connect/headers
                // immediately disconnects this exact socket.
                publishConnection(opened)
                val code = opened.responseCode
                if (code in 200..299) {
                    ownershipTransferred = true
                    return opened
                }
                if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                    code == HttpURLConnection.HTTP_MOVED_TEMP ||
                    code == HttpURLConnection.HTTP_SEE_OTHER ||
                    code == HTTP_TEMP_REDIRECT ||
                    code == HTTP_PERM_REDIRECT
                ) {
                    val location = opened.getHeaderField("Location")
                    if (location.isNullOrBlank()) {
                        throw WhisperDownloadFailure(
                            reason = WhisperDownloadFailure.Reason.HTTP_ERROR,
                            message = "The model server sent a redirect without a Location header.",
                        )
                    }
                    if (redirectsFollowed >= MAX_REDIRECTS) {
                        throw WhisperDownloadFailure(
                            reason = WhisperDownloadFailure.Reason.REDIRECT_LIMIT,
                            message = "Too many redirects (more than $MAX_REDIRECTS) downloading the model.",
                        )
                    }
                    redirectsFollowed += 1
                    currentUrl = URL(url, location).toString()
                } else {
                    throw WhisperDownloadFailure(
                        reason = WhisperDownloadFailure.Reason.HTTP_ERROR,
                        message = "The model server returned HTTP $code.",
                    )
                }
            } catch (cancelled: CancellationException) {
                hop?.let { active -> runCatching { active.disconnect() } }
                publishConnection(null)
                throw cancelled
            } catch (failure: Exception) {
                hop?.let { active -> runCatching { active.disconnect() } }
                publishConnection(null)
                if (!currentCoroutineContext().isActive) {
                    throw CancellationException("Whisper model download cancelled.").apply {
                        initCause(failure)
                    }
                }
                throw if (failure is WhisperDownloadFailure) failure else mapIoFailure(failure)
            } finally {
                if (!ownershipTransferred) {
                    hop?.let { active -> runCatching { active.disconnect() } }
                    publishConnection(null)
                }
            }
        }
    }


    private fun mapIoFailure(failure: Exception): WhisperDownloadFailure = when (failure) {
        is UnknownHostException -> WhisperDownloadFailure(
            reason = WhisperDownloadFailure.Reason.HOST_UNREACHABLE,
            message = "Could not reach the model server. Check your internet connection and try again.",
            cause = failure,
        )
        is SocketTimeoutException -> WhisperDownloadFailure(
            reason = WhisperDownloadFailure.Reason.TIMEOUT,
            message = "The model download timed out. Try again on a faster connection.",
            cause = failure,
        )
        is SSLException -> WhisperDownloadFailure(
            reason = WhisperDownloadFailure.Reason.INSECURE_URL,
            message = "A secure HTTPS connection to the model server could not be established.",
            cause = failure,
        )
        else -> WhisperDownloadFailure(
            reason = WhisperDownloadFailure.Reason.IO_ERROR,
            message = failure.message?.takeIf { it.isNotBlank() } ?: "The model download failed.",
            cause = failure,
        )
    }


    private fun moveAtomically(tempFile: File, targetFile: File) {
        try {
            Files.move(
                tempFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (ignored: AtomicMoveNotSupportedException) {
            Files.move(
                tempFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }


    companion object {
        /** Exactly this many redirect hops are allowed; hop N+1 fails REDIRECT_LIMIT. */
        const val MAX_REDIRECTS: Int = 5
        private const val HTTP_TEMP_REDIRECT = 307
        private const val HTTP_PERM_REDIRECT = 308
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val BUFFER_SIZE_BYTES = 16 * 1024
        private const val USER_AGENT = "ProjectMediaPro-Android"
    }
}
