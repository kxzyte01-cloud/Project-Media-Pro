package com.projectmediapro.feature.captions


import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder


class WhisperModelDownloaderTest {


    @get:Rule
    val folder = TemporaryFolder()


    @Test
    fun sha256Mismatch_rejectsAndDeletesFile() {
        val body = ggmlBody()
        val spec = testSpec(TEST_URL, body, sha = "0".repeat(64))
        val target = File(folder.root, "model.bin")
        val connection = FakeConnection(TEST_URL, code = 200, body = body)
        val downloader = WhisperModelDownloader(connectionFactory = { connection })


        val failure = assertThrows(WhisperDownloadFailure::class.java) {
            runBlocking { downloader.download(spec, target) }
        }


        assertEquals(WhisperDownloadFailure.Reason.SHA256_MISMATCH, failure.reason)
        assertTrue(failure.message.orEmpty().contains("SHA-256"))
        assertFalse(target.exists())
        assertNoTempFiles()
        assertTrue("Connection must be disconnected on failure.", connection.disconnects.get() >= 1)
    }


    @Test
    fun httpDowngradeRedirect_isRejectedWithoutOpeningInsecureSocket() {
        val opened = Collections.synchronizedList(mutableListOf<String>())
        val downloader = WhisperModelDownloader(
            connectionFactory = { url ->
                opened.add(url)
                FakeConnection(url, code = 302, location = "http://insecure.test/model.bin")
            },
        )
        val spec = testSpec(TEST_URL, ggmlBody())


        val failure = assertThrows(WhisperDownloadFailure::class.java) {
            runBlocking { downloader.download(spec, File(folder.root, "model.bin")) }
        }


        assertEquals(WhisperDownloadFailure.Reason.INSECURE_URL, failure.reason)
        assertFalse(
            "An insecure HTTP socket must never be opened.",
            opened.any { it.startsWith("http://") },
        )
        assertNoTempFiles()
    }


    @Test
    fun exactlyFiveRedirects_areAllowed() {
        val body = ggmlBody()
        val spec = testSpec("https://models.test/hop0", body)
        val downloader = WhisperModelDownloader(
            connectionFactory = { url ->
                val hop = url.substringAfterLast("hop").toInt()
                if (hop < 5) {
                    FakeConnection(url, code = 302, location = "https://models.test/hop${hop + 1}")
                } else {
                    FakeConnection(url, code = 200, body = body)
                }
            },
        )
        val target = File(folder.root, "model.bin")


        val written = runBlocking { downloader.download(spec, target) }


        assertEquals(body.size.toLong(), written)
        assertTrue(target.isFile)
        assertArrayEquals(body, target.readBytes())
        assertNoTempFiles()
    }


    @Test
    fun sixthRedirect_failsWithRedirectLimit() {
        val downloader = WhisperModelDownloader(
            connectionFactory = { url ->
                val hop = url.substringAfterLast("hop").toInt()
                FakeConnection(url, code = 302, location = "https://models.test/hop${hop + 1}")
            },
        )
        val spec = testSpec("https://models.test/hop0", ggmlBody())


        val failure = assertThrows(WhisperDownloadFailure::class.java) {
            runBlocking { downloader.download(spec, File(folder.root, "model.bin")) }
        }


        assertEquals(WhisperDownloadFailure.Reason.REDIRECT_LIMIT, failure.reason)
        assertNoTempFiles()
    }


    @Test
    fun declaredContentLengthBeyondCap_failsTooLarge() {
        val body = ggmlBody()
        val spec = testSpec(TEST_URL, body)
        val connection = FakeConnection(
            TEST_URL,
            code = 200,
            body = body,
            declaredLength = spec.maxAllowedBytes + 1L,
        )
        val downloader = WhisperModelDownloader(connectionFactory = { connection })
        val target = File(folder.root, "model.bin")


        val failure = assertThrows(WhisperDownloadFailure::class.java) {
            runBlocking { downloader.download(spec, target) }
        }


        assertEquals(WhisperDownloadFailure.Reason.TOO_LARGE, failure.reason)
        assertTrue(failure.message.orEmpty().contains("larger than the maximum allowed size"))
        assertFalse(target.exists())
        assertNoTempFiles()
        assertTrue(connection.disconnects.get() >= 1)
    }


    @Test
    fun cancelDuringBlockedRead_resolvesAsCleanCancellation() {
        val reading = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val spec = testSpec(TEST_URL, ggmlBody())
        val connection = FakeConnection(
            TEST_URL,
            code = 200,
            declaredLength = 1024L,
            inputFactory = {
                object : InputStream() {
                    override fun read(): Int = throw UnsupportedOperationException("Single-byte read not used.")
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        reading.countDown()
                        assertTrue(closed.await(15, TimeUnit.SECONDS))
                        throw SocketException("Socket closed")
                    }
                }
            },
        )
        connection.onDisconnect = { closed.countDown() }
        val downloader = WhisperModelDownloader(connectionFactory = { connection })
        val target = File(folder.root, "model.bin")


        runBlocking {
            val job = launch(Dispatchers.IO) { downloader.download(spec, target) }
            assertTrue("Downloader never reached the blocked read.", reading.await(15, TimeUnit.SECONDS))
            job.cancel()
            connection.disconnect()
            withTimeout(15_000L) { job.join() }
            assertTrue(
                "A cancelled socket read must surface as CancellationException, not an IO error.",
                job.isCancelled,
            )
        }
        assertFalse(target.exists())
        assertNoTempFiles()
    }


    @Test
    fun verifiedDownload_promotesFileAtomicallyAndReportsProgress() {
        val body = ggmlBody(256)
        val spec = testSpec(TEST_URL, body)
        val percents = Collections.synchronizedList(mutableListOf<Int>())
        val downloader = WhisperModelDownloader(connectionFactory = { FakeConnection(it, 200, body) })
        val target = File(folder.root, "model.bin")


        val written = runBlocking {
            downloader.download(spec, target) { percent -> percents.add(percent) }
        }


        assertEquals(body.size.toLong(), written)
        assertArrayEquals(body, target.readBytes())
        assertTrue(percents.contains(100))
        assertNoTempFiles()
    }


    private fun assertNoTempFiles() {
        val files = requireNotNull(folder.root.listFiles())
        assertEquals(
            "No .tmp remnants may survive a finished/failed download.",
            0,
            files.count { it.name.endsWith(".tmp") },
        )
    }


    private fun testSpec(
        url: String,
        body: ByteArray,
        sha: String = sha256Hex(body),
    ): WhisperDownloadSpec = WhisperDownloadSpec(
        url = url,
        expectedBytes = body.size.toLong(),
        minValidBytes = 8L,
        sha256 = sha,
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


    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
    }


    private class FakeConnection(
        url: String,
        private val code: Int,
        private val body: ByteArray = ByteArray(0),
        private val location: String? = null,
        private val declaredLength: Long = body.size.toLong(),
        private val inputFactory: (() -> InputStream)? = null,
    ) : HttpURLConnection(URL(url)) {


        val disconnects = AtomicInteger(0)
        val disconnected = AtomicBoolean(false)
        var onDisconnect: (() -> Unit)? = null


        override fun connect() = Unit


        override fun disconnect() {
            disconnects.incrementAndGet()
            disconnected.set(true)
            onDisconnect?.invoke()
        }


        override fun usingProxy(): Boolean = false


        override fun getResponseCode(): Int = code


        override fun getContentLengthLong(): Long = declaredLength


        override fun getHeaderField(name: String?): String? =
            if (name != null && name.equals("Location", ignoreCase = true)) location else null


        override fun getInputStream(): InputStream =
            inputFactory?.invoke() ?: ByteArrayInputStream(body)
    }


    private companion object {
        const val TEST_URL = "https://models.test/model.bin"
    }
}
