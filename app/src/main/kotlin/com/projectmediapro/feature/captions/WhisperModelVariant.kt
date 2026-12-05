package com.projectmediapro.feature.captions


import java.io.File
import java.io.FileInputStream
import java.io.IOException


/**
 * Verified download specification for an on-device Whisper model.
 *
 * Every spec — built-in or user-supplied — MUST carry a strict 64-hex SHA-256 checksum.
 * There is intentionally NO unchecked default URL anywhere in the codebase: a spec that
 * cannot be cryptographically verified cannot be constructed, so a SHA-256 bypass is
 * impossible by design (ChatGPT audit finding 1).
 */
data class WhisperDownloadSpec(
    val url: String,
    val expectedBytes: Long,
    val minValidBytes: Long,
    val sha256: String,
) {
    init {
        require(url.startsWith("https://", ignoreCase = true)) {
            "Whisper model downloads must use HTTPS: $url"
        }
        require(expectedBytes > 0L) { "expectedBytes must be positive: $expectedBytes" }
        require(minValidBytes in 1L..expectedBytes) {
            "minValidBytes must be within 1..expectedBytes ($expectedBytes): $minValidBytes"
        }
        require(SHA256_HEX.matches(sha256)) {
            "WhisperDownloadSpec requires a strict 64-hex SHA-256 checksum."
        }
    }


    /** Hard ceiling: any declared or streamed payload beyond this is rejected as TOO_LARGE. */
    val maxAllowedBytes: Long = expectedBytes + MAX_HEADROOM_BYTES


    companion object {
        const val MAX_HEADROOM_BYTES: Long = 64L * 1024L * 1024L
        private val SHA256_HEX = Regex("^[0-9a-fA-F]{64}$")
    }
}


/**
 * Supported on-device quantized GGML Whisper models (multilingual), each pinned to an
 * immutable Hugging Face commit with its exact byte size and SHA-256.
 */
enum class WhisperModelVariant(
    val fileName: String,
    val approxMb: Int,
    val downloadSpec: WhisperDownloadSpec,
) {
    TINY(
        fileName = "ggml-tiny-q5_1.bin",
        approxMb = 32,
        downloadSpec = WhisperDownloadSpec(
            url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-tiny-q5_1.bin",
            expectedBytes = 32_152_673L,
            minValidBytes = 10_000_000L,
            sha256 = "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7",
        ),
    ),
    BASE(
        fileName = "ggml-base-q5_1.bin",
        approxMb = 60,
        downloadSpec = WhisperDownloadSpec(
            url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-base-q5_1.bin",
            expectedBytes = 59_707_625L,
            minValidBytes = 25_000_000L,
            sha256 = "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898",
        ),
    ),
    SMALL(
        fileName = "ggml-small-q5_1.bin",
        approxMb = 190,
        downloadSpec = WhisperDownloadSpec(
            url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-small-q5_1.bin",
            expectedBytes = 190_085_487L,
            minValidBytes = 80_000_000L,
            sha256 = "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb",
        ),
    ),
    ;


    val minValidBytes: Long get() = downloadSpec.minValidBytes
}


/**
 * Categorized, user-readable download failure. Specific reasons are preserved end-to-end
 * (audit finding 7) instead of being swallowed into a generic error. [Reason.TOO_LARGE]
 * is distinct from [Reason.TOO_SMALL]: an oversized payload is rejected before/while
 * streaming, while an undersized payload indicates a truncated or wrong file.
 */
class WhisperDownloadFailure(
    val reason: Reason,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause) {


    enum class Reason {
        INSECURE_URL,
        REDIRECT_LIMIT,
        HTTP_ERROR,
        HOST_UNREACHABLE,
        TIMEOUT,
        TOO_LARGE,
        TOO_SMALL,
        TRUNCATED,
        SHA256_MISMATCH,
        INVALID_MODEL,
        IO_ERROR,
    }
}


/**
 * Validates the 4-byte GGML/GGUF magic header of a downloaded model file.
 * Accepts legacy "lmgg"/"ggml" and modern "GGUF" containers. Never throws.
 */
internal fun hasValidGgmlModelHeader(file: File): Boolean {
    return try {
        if (!file.isFile || file.length() < 4L) {
            false
        } else {
            val magic = ByteArray(4)
            val fullyRead = FileInputStream(file).use { input ->
                var filled = 0
                var eof = false
                while (filled < 4 && !eof) {
                    val read = input.read(magic, filled, 4 - filled)
                    if (read < 0) eof = true else filled += read
                }
                filled == 4
            }
            if (!fullyRead) {
                false
            } else {
                val ascii = String(magic, Charsets.US_ASCII)
                ascii == "lmgg" || ascii == "ggml" || ascii == "GGUF"
            }
        }
    } catch (ignored: IOException) {
        false
    } catch (ignored: SecurityException) {
        false
    }
}


/** Lowercase hex encoding used for SHA-256 comparisons and error detail messages. */
internal fun sha256LowerHex(bytes: ByteArray): String {
    val hexChars = "0123456789abcdef"
    val out = CharArray(bytes.size * 2)
    for (i in bytes.indices) {
        val v = bytes[i].toInt() and 0xFF
        out[i * 2] = hexChars[v ushr 4]
        out[i * 2 + 1] = hexChars[v and 0x0F]
    }
    return String(out)
}
