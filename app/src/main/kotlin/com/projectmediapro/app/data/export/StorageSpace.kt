package com.projectmediapro.app.data.export

import android.system.ErrnoException
import android.system.OsConstants
import java.io.File
import java.io.IOException

const val DEFAULT_MEDIA_HEADROOM_BYTES: Long = 64L * 1024L * 1024L

fun usableBytesNear(directory: File): Long {
    var current: File? = directory.absoluteFile
    while (current != null && !current.exists()) {
        current = current.parentFile
    }
    return try {
        current?.usableSpace ?: 0L
    } catch (ignored: SecurityException) {
        0L
    }
}

fun hasEnoughSpace(
    directory: File,
    estimatedWriteBytes: Long,
    headroomBytes: Long = DEFAULT_MEDIA_HEADROOM_BYTES,
    availableBytesProvider: (File) -> Long = ::usableBytesNear,
): Boolean {
    val safeWrite = estimatedWriteBytes.coerceAtLeast(0L)
    val safeHeadroom = headroomBytes.coerceAtLeast(0L)
    val required = if (safeWrite > Long.MAX_VALUE - safeHeadroom) {
        Long.MAX_VALUE
    } else {
        safeWrite + safeHeadroom
    }
    return availableBytesProvider(directory) >= required
}

@Throws(IOException::class)
fun requireEnoughSpace(
    directory: File,
    estimatedWriteBytes: Long,
    headroomBytes: Long = DEFAULT_MEDIA_HEADROOM_BYTES,
    operationName: String = "storage write",
    availableBytesProvider: (File) -> Long = ::usableBytesNear,
) {
    if (!hasEnoughSpace(directory, estimatedWriteBytes, headroomBytes, availableBytesProvider)) {
        throw IOException("Not enough free storage for $operationName (ENOSPC)")
    }
}

fun isNoSpaceError(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.any { cause ->
        (cause is ErrnoException && cause.errno == OsConstants.ENOSPC) ||
            cause.message?.contains("ENOSPC", ignoreCase = true) == true ||
            cause.message?.contains("no space", ignoreCase = true) == true
    }
