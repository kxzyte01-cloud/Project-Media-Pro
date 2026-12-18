package com.projectmediapro.app.qa

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Debug-only crash black box installed from [com.projectmediapro.app.MediaProApplication].
 * Maintains a thread-safe 10-step breadcrumb ring buffer, captures uncaught exceptions
 * (with device/SDK/heap metadata and recent breadcrumbs) to `filesDir/qa_last_crash.txt`,
 * and always delegates to the previous platform handler.
 */
object QaCrashBlackBox {
    private const val CRASH_FILE_NAME = "qa_last_crash.txt"
    private const val MAX_STACK_LINES = 24
    private const val MAX_BREADCRUMBS = 10

    private val installed = AtomicBoolean(false)
    private val crashCaptured = AtomicBoolean(false)
    private val breadcrumbLock = Any()
    private val breadcrumbs = ArrayDeque<String>(MAX_BREADCRUMBS + 1).apply {
        addLast("app_launch")
    }

    fun recordBreadcrumb(tag: String) {
        val cleaned = tag.trim().take(64)
        if (cleaned.isEmpty()) return
        synchronized(breadcrumbLock) {
            if (breadcrumbs.size >= MAX_BREADCRUMBS) {
                breadcrumbs.removeFirst()
            }
            breadcrumbs.addLast(cleaned)
        }
    }

    fun recentBreadcrumbsSnapshot(): String = synchronized(breadcrumbLock) {
        breadcrumbs.joinToString(" -> ")
    }

    fun install(context: Context, appVersionName: String) {
        if (!installed.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                if (crashCaptured.compareAndSet(false, true)) {
                    writeCrashSync(appContext, appVersionName, thread, throwable)
                }
            } catch (_: Throwable) {
                // Never swallow or break crash handoff to Android.
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    fun readLastCrash(context: Context): String? {
        val file = File(context.applicationContext.filesDir, CRASH_FILE_NAME)
        if (!file.isFile) return null
        return runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(MAX_CRASH_BYTES)
                val read = input.read(buf)
                if (read <= 0) null else String(buf, 0, read, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
    }

    fun clearLastCrash(context: Context) {
        val file = File(context.applicationContext.filesDir, CRASH_FILE_NAME)
        runCatching { if (file.exists()) file.delete() }
    }

    private fun writeCrashSync(
        context: Context,
        appVersionName: String,
        thread: Thread,
        throwable: Throwable,
    ) {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val stackLines = sanitizeForShare(
            sw.toString().lineSequence().take(MAX_STACK_LINES).joinToString("\n"),
        )
        val safeMessage = sanitizeForShare(throwable.message.orEmpty().take(MAX_MESSAGE_CHARS))
        val safeThread = sanitizeForShare(thread.name)
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val maxHeapMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L)
        val trail = sanitizeForShare(recentBreadcrumbsSnapshot())
        val payload = buildString {
            appendLine("=== Project Media Pro Crash Black Box ===")
            appendLine("Time: $timestamp")
            appendLine("App: $appVersionName | Device: ${Build.MANUFACTURER} ${Build.MODEL} | API ${Build.VERSION.SDK_INT} | MaxHeap: ${maxHeapMb}MB")
            appendLine("Thread: $safeThread")
            appendLine("Breadcrumbs: $trail")
            appendLine("Exception: ${throwable.javaClass.name}: $safeMessage")
            appendLine("--- Stack Trace (top $MAX_STACK_LINES lines) ---")
            append(stackLines)
        }.take(MAX_CRASH_BYTES)
        val outFile = File(context.filesDir, CRASH_FILE_NAME)
        outFile.writeText(payload, Charsets.UTF_8)
    }

    private const val MAX_CRASH_BYTES = 32 * 1024
    private const val MAX_MESSAGE_CHARS = 2_048

    private fun sanitizeForShare(raw: String): String = raw
        .replace(Regex("content://\\S+"), "<content-uri>")
        .replace(Regex("file://\\S+"), "<file-uri>")
        .replace(Regex("/storage/\\S+"), "<storage-path>")
        .replace(Regex("/sdcard/\\S+"), "<storage-path>")
        .replace(Regex("/mnt/\\S+"), "<storage-path>")
        .replace(Regex("/data/\\S+"), "<app-data-path>")
}
