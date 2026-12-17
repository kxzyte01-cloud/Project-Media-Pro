package com.projectmediapro.feature.captions

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WhisperTranscriptionWatchdogTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun installedModelManager(): WhisperModelManager {
        val dir = folder.newFolder("whisper_models")
        val body = ByteArray(64).also { bytes ->
            val magic = "lmgg".toByteArray(Charsets.US_ASCII)
            System.arraycopy(magic, 0, bytes, 0, magic.size)
        }
        val spec = WhisperDownloadSpec(
            url = "https://models.test/tiny.bin",
            expectedBytes = body.size.toLong(),
            minValidBytes = 8L,
            sha256 = "0".repeat(64),
        )
        val manager = WhisperModelManager(modelsDirectory = dir, customSpec = spec)
        val file = manager.modelFile(WhisperModelVariant.TINY)
        file.parentFile?.mkdirs()
        file.writeBytes(body)
        return manager
    }

    @Test
    fun defaultNativeTimeoutMs_enforcesFloorScalingAndCap() {
        assertEquals(
            WhisperTranscriptionEngine.MIN_NATIVE_TIMEOUT_MS,
            WhisperTranscriptionEngine.defaultNativeTimeoutMs(0L),
        )
        assertEquals(
            WhisperTranscriptionEngine.MIN_NATIVE_TIMEOUT_MS,
            WhisperTranscriptionEngine.defaultNativeTimeoutMs(5_000L),
        )
        assertEquals(
            180_000L,
            WhisperTranscriptionEngine.defaultNativeTimeoutMs(30_000L),
        )
        assertEquals(
            WhisperTranscriptionEngine.MAX_NATIVE_TIMEOUT_MS,
            WhisperTranscriptionEngine.defaultNativeTimeoutMs(600_000L),
        )
    }

    @Test(timeout = 15_000)
    fun runNative_triggersAbortAndFallsBackOnWatchdogTimeout() = runBlocking {
        val manager = installedModelManager()
        val abortCount = AtomicInteger(0)
        val abortLatch = CountDownLatch(1)
        val fallbackCalled = AtomicBoolean(false)

        val fallback = object : TranscriptionEngine {
            override suspend fun transcribe(
                projectId: String,
                pcm16k: ShortArray,
                existingStyle: CaptionStyle,
                providedScript: String?,
                onProgress: ((Int) -> Unit)?,
            ): CaptionDocument {
                fallbackCalled.set(true)
                return CaptionDocument(projectId = projectId, style = existingStyle)
            }
        }

        val engine = WhisperTranscriptionEngine(
            modelManager = manager,
            fallbackEngine = fallback,
            nativeTranscriber = { _, _, _ ->
                // Simulate a stalled native call that exits once requestAbort() fires,
                // returning a partial segment that MUST be discarded on timeout.
                abortLatch.await(10, TimeUnit.SECONDS)
                listOf(WhisperSegment(text = "partial truncated output", startMs = 0L, endMs = 500L))
            },
            requestAbort = {
                abortCount.incrementAndGet()
                abortLatch.countDown()
            },
            nativeTimeoutMsProvider = { 60L },
        )

        val pcm = ShortArray(16_000) { 1_000 }
        val doc = engine.transcribe(projectId = "proj_timeout", pcm16k = pcm)

        assertEquals(1, abortCount.get())
        assertTrue("Fallback engine must run after watchdog timeout.", fallbackCalled.get())
        assertTrue("Partial truncated native segments must be discarded on timeout.", doc.lines.isEmpty())
    }

    @Test(timeout = 15_000)
    fun runNative_normalCompletionNeverAbortsOrFallsBack() = runBlocking {
        val manager = installedModelManager()
        val abortCount = AtomicInteger(0)
        val fallbackCalled = AtomicBoolean(false)

        val fallback = object : TranscriptionEngine {
            override suspend fun transcribe(
                projectId: String,
                pcm16k: ShortArray,
                existingStyle: CaptionStyle,
                providedScript: String?,
                onProgress: ((Int) -> Unit)?,
            ): CaptionDocument {
                fallbackCalled.set(true)
                return CaptionDocument(projectId = projectId, style = existingStyle)
            }
        }

        val engine = WhisperTranscriptionEngine(
            modelManager = manager,
            fallbackEngine = fallback,
            nativeTranscriber = { _, _, _ ->
                listOf(WhisperSegment(text = "Hello world from whisper", startMs = 0L, endMs = 1_200L))
            },
            requestAbort = { abortCount.incrementAndGet() },
            nativeTimeoutMsProvider = { 10_000L },
        )

        val pcm = ShortArray(16_000) { 1_000 }
        val doc = engine.transcribe(projectId = "proj_ok", pcm16k = pcm)

        assertEquals(0, abortCount.get())
        assertFalse("Fallback engine must not run when native succeeds.", fallbackCalled.get())
        assertTrue("Native transcription must produce caption lines.", doc.lines.isNotEmpty())
    }

    @Test(timeout = 15_000)
    fun runNative_cancellationTriggersAbortOnceAndPropagates() = runBlocking {
        val manager = installedModelManager()
        val abortCount = AtomicInteger(0)
        val nativeStarted = CountDownLatch(1)
        val abortLatch = CountDownLatch(1)
        val fallbackCalled = AtomicBoolean(false)

        val fallback = object : TranscriptionEngine {
            override suspend fun transcribe(
                projectId: String,
                pcm16k: ShortArray,
                existingStyle: CaptionStyle,
                providedScript: String?,
                onProgress: ((Int) -> Unit)?,
            ): CaptionDocument {
                fallbackCalled.set(true)
                return CaptionDocument(projectId = projectId, style = existingStyle)
            }
        }

        val engine = WhisperTranscriptionEngine(
            modelManager = manager,
            fallbackEngine = fallback,
            nativeTranscriber = { _, _, _ ->
                nativeStarted.countDown()
                val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (abortLatch.count > 0L && System.nanoTime() < deadlineNs) {
                    try {
                        val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime()).coerceAtLeast(1L)
                        abortLatch.await(remainingMs, TimeUnit.MILLISECONDS)
                    } catch (ignored: InterruptedException) {
                        // Native whisper.cpp ignores JVM thread interrupts and exits on requestAbort().
                    }
                }
                null
            },
            requestAbort = {
                abortCount.incrementAndGet()
                abortLatch.countDown()
            },
            nativeTimeoutMsProvider = { 60_000L },
        )

        val job = async(Dispatchers.Default) {
            engine.transcribe(projectId = "proj_cancel", pcm16k = ShortArray(16_000) { 1_000 })
        }
        assertTrue(nativeStarted.await(5, TimeUnit.SECONDS))
        delay(20L)
        job.cancel()

        var caughtCancel = false
        try {
            job.await()
        } catch (ignored: CancellationException) {
            caughtCancel = true
        }
        job.join()

        assertTrue("CancellationException must propagate.", caughtCancel)
        assertEquals(1, abortCount.get())
        assertFalse("Fallback must not run on cancellation.", fallbackCalled.get())
    }

    @Test(timeout = 15_000)
    fun transcribe_preservesChorusRepeatsWhileSuppressingRapidLoops() = runBlocking {
        val manager = installedModelManager()
        val fallback = object : TranscriptionEngine {
            override suspend fun transcribe(
                projectId: String,
                pcm16k: ShortArray,
                existingStyle: CaptionStyle,
                providedScript: String?,
                onProgress: ((Int) -> Unit)?,
            ): CaptionDocument = CaptionDocument(projectId = projectId, style = existingStyle)
        }

        val engine = WhisperTranscriptionEngine(
            modelManager = manager,
            fallbackEngine = fallback,
            nativeTranscriber = { _, _, _ ->
                listOf(
                    // Genuine 3x musical chorus repeat (each ~2.2 s, spaced cleanly) -> ALL 3 must survive.
                    WhisperSegment(text = "No alarms and no surprises", startMs = 0L, endMs = 2_200L),
                    WhisperSegment(text = "No alarms and no surprises", startMs = 3_000L, endMs = 5_200L),
                    WhisperSegment(text = "No alarms and no surprises", startMs = 6_000L, endMs = 8_200L),
                    // Rapid <900 ms hallucination loop back-to-back -> 3rd+ must be dropped.
                    WhisperSegment(text = "yeah", startMs = 9_000L, endMs = 9_300L),
                    WhisperSegment(text = "yeah", startMs = 9_350L, endMs = 9_650L),
                    WhisperSegment(text = "yeah", startMs = 9_700L, endMs = 10_000L),
                )
            },
            requestAbort = {},
            nativeTimeoutMsProvider = { 10_000L },
        )

        val pcm = ShortArray(16_000 * 11) { 1_000 }
        val doc = engine.transcribe(projectId = "proj_chorus", pcm16k = pcm)
        val joined = doc.rawWords.joinToString(" ") { it.text.lowercase() }
        val chorusHits = Regex("no alarms and no surprises").findAll(joined).count()
        val loopHits = doc.rawWords.count { it.text.equals("yeah", ignoreCase = true) }

        assertEquals("All 3 chorus repeats must be preserved.", 3, chorusHits)
        assertEquals("Rapid back-to-back <900ms hallucination loop must drop 3rd repeat.", 2, loopHits)
    }
}
