package com.projectmediapro.feature.captions


import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder


/**
 * Genuine two-thread concurrency proof (ChatGPT audit finding 8):
 * [WhisperModelManager.deleteModelAwait] MUST block until the active native
 * transcription section guarded by [WhisperNativeBridge.withNativeLockBlocking]
 * exits — deletion may never unlink a model while native C++ is reading it.
 *
 * [nativeExitNs] is recorded INSIDE the native lock, immediately after
 * `releaseNative.await(...)` returns and BEFORE the lock is released, so it can
 * never race with [deletionExitNs] (which is recorded only after deletion returns).
 * All cross-thread flags are [AtomicBoolean]/[AtomicLong]/[AtomicReference].
 */
class WhisperNativeConcurrencyTest {


    @get:Rule
    val folder = TemporaryFolder()


    @Test(timeout = 30_000)
    fun deleteModelAwait_blocksUntilNativeTranscriptionReleasesLock() {
        val modelsDir = folder.newFolder("whisper_models")
        val manager = WhisperModelManager(modelsDirectory = modelsDir)
        val variant = WhisperModelVariant.TINY
        val modelFile = manager.modelFile(variant)
        modelFile.parentFile?.mkdirs()
        modelFile.writeBytes(ByteArray(64) { index -> (index % 251).toByte() })
        assertTrue(modelFile.isFile)


        val nativeEntered = CountDownLatch(1)
        val releaseNative = CountDownLatch(1)
        val nativeExitNs = AtomicLong(0L)
        val deletionExitNs = AtomicLong(0L)
        val deletionStarted = AtomicBoolean(false)
        val deletionDone = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)


        val nativeThread = Thread(
            {
                try {
                    WhisperNativeBridge.withNativeLockBlocking {
                        nativeEntered.countDown()
                        assertTrue(
                            "Native lock holder timed out waiting for release.",
                            releaseNative.await(15, TimeUnit.SECONDS),
                        )
                        // Recorded BEFORE unlocking: strictly precedes any deletion exit.
                        nativeExitNs.set(System.nanoTime())
                    }
                } catch (thrown: Throwable) {
                    failure.compareAndSet(null, thrown)
                    nativeEntered.countDown()
                    releaseNative.countDown()
                }
            },
            "native-transcription-holder",
        )


        val deletionThread = Thread(
            {
                try {
                    assertTrue(
                        "Native thread never entered the lock.",
                        nativeEntered.await(15, TimeUnit.SECONDS),
                    )
                    deletionStarted.set(true)
                    runBlocking {
                        manager.deleteModelAwait(variant)
                    }
                    deletionExitNs.set(System.nanoTime())
                    deletionDone.set(true)
                } catch (thrown: Throwable) {
                    failure.compareAndSet(null, thrown)
                }
            },
            "model-deletion",
        )


        nativeThread.start()
        deletionThread.start()


        assertTrue(
            "Native thread failed to acquire the lock in time.",
            nativeEntered.await(15, TimeUnit.SECONDS),
        )
        val startDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!deletionStarted.get() && System.nanoTime() < startDeadline) {
            Thread.sleep(10L)
        }
        assertTrue("Deletion thread never started.", deletionStarted.get())


        // Give deletion ample time to reach the native lock. If deletion were NOT
        // sharing the exact native lock, it would finish here and the test would fail.
        Thread.sleep(300L)
        assertFalse(
            "deleteModelAwait must block while the native transcription lock is held.",
            deletionDone.get(),
        )
        assertTrue(
            "Model file must still exist while native transcription holds the lock.",
            modelFile.exists(),
        )


        releaseNative.countDown()
        nativeThread.join(15_000L)
        deletionThread.join(15_000L)


        assertFalse("Native thread did not terminate.", nativeThread.isAlive)
        assertFalse("Deletion thread did not terminate.", deletionThread.isAlive)
        assertNull("Unexpected thread failure: ${failure.get()}", failure.get())
        assertTrue("Deletion never completed after the native lock was released.", deletionDone.get())
        assertTrue("Native exit timestamp was never recorded.", nativeExitNs.get() > 0L)
        assertTrue(
            "Deletion must exit strictly after the native lock holder exits.",
            deletionExitNs.get() >= nativeExitNs.get(),
        )
        assertFalse("Model file must be deleted after the native lock is released.", modelFile.exists())
        assertTrue(
            "Manager state must reflect deletion.",
            manager.state.value is WhisperModelState.NotInstalled,
        )
    }
}
