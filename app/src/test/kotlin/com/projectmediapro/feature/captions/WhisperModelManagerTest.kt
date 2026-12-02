package com.projectmediapro.feature.captions


import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder


class WhisperModelManagerTest {


    @get:Rule
    val folder = TemporaryFolder()


    @Test
    fun verifiedDownload_publishesInstalledStateAndFile() {
        val body = ggmlBody()
        val manager = newManager(body, specFor(body))


        val ok = runBlocking { manager.downloadModel(WhisperModelVariant.TINY) }


        assertTrue(ok)
        val installed = manager.state.value as? WhisperModelState.Installed
        requireNotNull(installed)
        assertEquals(body.size.toLong(), installed.sizeBytes)
        assertTrue(manager.installedVariants.value.contains(WhisperModelVariant.TINY))
        assertTrue(manager.modelFile(WhisperModelVariant.TINY).isFile)
        assertEquals(manager.modelFile(WhisperModelVariant.TINY), manager.installedModelFileOrNull())
    }


    @Test
    fun sha256Mismatch_setsErrorWithSpecificDetailAndNoFile() {
        val body = ggmlBody()
        val badSpec = specFor(body).copy(sha256 = "0".repeat(64))
        val manager = newManager(body, badSpec)


        val ok = runBlocking { manager.downloadModel(WhisperModelVariant.TINY) }


        assertFalse(ok)
        val error = manager.state.value as? WhisperModelState.Error
        requireNotNull(error)
        assertTrue(error.detail.contains("SHA-256"))
        assertFalse(manager.modelFile(WhisperModelVariant.TINY).exists())
        assertFalse(manager.installedVariants.value.contains(WhisperModelVariant.TINY))
    }


    @Test
    fun cancelActiveDownload_restoresNotInstalledCleanly() {
        val reading = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val body = ggmlBody()
        val connection = BlockingFakeConnection(
            url = TEST_URL,
            declaredLength = 4096L,
            reading = reading,
            closed = closed,
        )
        val manager = WhisperModelManager(
            modelsDirectory = folder.newFolder("models_cancel"),
            customSpec = specFor(body),
            connectionFactory = { connection },
        )


        runBlocking {
            val job = launch(Dispatchers.IO) { manager.downloadModel(WhisperModelVariant.TINY) }
            assertTrue(reading.await(15, TimeUnit.SECONDS))
            manager.cancelActiveDownload()
            withTimeout(15_000L) { job.join() }
            assertTrue("Download job must end cancelled, not failed.", job.isCancelled)
        }


        assertTrue(
            "Cancellation must restore NotInstalled, never flash an Error state.",
            manager.state.value is WhisperModelState.NotInstalled,
        )
        assertFalse(manager.modelFile(WhisperModelVariant.TINY).exists())
        assertTrue(connection.disconnects.get() >= 1)
    }


    @Test
    fun activeModelMarker_isWrittenAtomicallyAndReloaded() {
        val modelsDir = folder.newFolder("models_marker")
        val manager = WhisperModelManager(modelsDirectory = modelsDir)


        runBlocking {
            manager.selectVariant(WhisperModelVariant.BASE).join()
            manager.selectVariant(WhisperModelVariant.SMALL).join()
        }


        val marker = File(modelsDir, WhisperModelManager.ACTIVE_MODEL_MARKER)
        assertTrue(marker.isFile)
        assertEquals("SMALL", marker.readText(Charsets.UTF_8).trim())
        val files = requireNotNull(modelsDir.listFiles())
        assertEquals(
            "Atomic marker write must leave no .tmp remnants.",
            0,
            files.count { it.name.endsWith(".tmp") },
        )


        val reloaded = WhisperModelManager(modelsDirectory = modelsDir)
        runBlocking { reloaded.refreshState().join() }
        assertEquals(WhisperModelVariant.SMALL, reloaded.selectedVariant.value)


        marker.writeText("not-a-variant", Charsets.UTF_8)
        runBlocking { reloaded.refreshState().join() }
        assertEquals(WhisperModelVariant.TINY, reloaded.selectedVariant.value)
    }


    @Test
    fun deleteModelAwait_removesFilesAndUpdatesState() {
        val body = ggmlBody()
        val manager = newManager(body, specFor(body))
        runBlocking { manager.downloadModel(WhisperModelVariant.TINY) }
        assertTrue(manager.modelFile(WhisperModelVariant.TINY).isFile)


        val removed = runBlocking { manager.deleteModelAwait(WhisperModelVariant.TINY) }


        assertTrue(removed)
        assertFalse(manager.modelFile(WhisperModelVariant.TINY).exists())
        assertTrue(manager.state.value is WhisperModelState.NotInstalled)
        assertFalse(manager.installedVariants.value.contains(WhisperModelVariant.TINY))
    }


    private fun newManager(
        body: ByteArray,
        spec: WhisperDownloadSpec,
    ): WhisperModelManager = WhisperModelManager(
        modelsDirectory = folder.newFolder("models_${counter.incrementAndGet()}"),
        customSpec = spec,
        connectionFactory = { url -> StaticFakeConnection(url, body) },
    )


    private fun specFor(body: ByteArray): WhisperDownloadSpec = WhisperDownloadSpec(
        url = TEST_URL,
        expectedBytes = body.size.toLong(),
        minValidBytes = 8L,
        sha256 = MessageDigest.getInstance("SHA-256").digest(body)
            .joinToString(separator = "") { byte -> "%02x".format(byte) },
    )


    private fun ggmlBody(size: Int = 128): ByteArray {
        val body = ByteArray(size)
        val magic = "lmgg".toByteArray(Charsets.US_ASCII)
        System.arraycopy(magic, 0, body, 0, magic.size)
        for (i in magic.size until size) {
            body[i] = (i % 251).toByte()
        }
        return body
    }


    private class StaticFakeConnection(
        url: String,
        private val body: ByteArray,
    ) : HttpURLConnection(URL(url)) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = 200
        override fun getContentLengthLong(): Long = body.size.toLong()
        override fun getInputStream(): InputStream = java.io.ByteArrayInputStream(body)
    }


    private class BlockingFakeConnection(
        url: String,
        private val declaredLength: Long,
        private val reading: CountDownLatch,
        private val closed: CountDownLatch,
    ) : HttpURLConnection(URL(url)) {


        val disconnects = AtomicInteger(0)


        override fun connect() = Unit


        override fun disconnect() {
            disconnects.incrementAndGet()
            closed.countDown()
        }


        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = 200
        override fun getContentLengthLong(): Long = declaredLength


        override fun getInputStream(): InputStream = object : InputStream() {
            override fun read(): Int = throw UnsupportedOperationException("Single-byte read not used.")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reading.countDown()
                assertTrue(closed.await(15, TimeUnit.SECONDS))
                throw SocketException("Socket closed")
            }
        }
    }


    private companion object {
        const val TEST_URL = "https://models.test/model.bin"
        val counter = AtomicInteger(0)
    }
}
