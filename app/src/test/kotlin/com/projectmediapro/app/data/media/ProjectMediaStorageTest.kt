package com.projectmediapro.app.data.media

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectMediaStorageTest {
    @get:Rule val temp = TemporaryFolder()
    private fun storage() = ProjectMediaStorage(temp.newFolder("media"))

    @Test
    fun clipRelativePath_validatesIdsAndExtension() {
        val storage = storage()
        assertEquals("proj_1/clip-2.mp4", storage.clipRelativePath("proj_1", "clip-2", "mp4"))
        assertEquals("p/c.mp4", storage.clipRelativePath("p", "c", "BAD EXT"))
        assertEquals("p/c.m4a", storage.clipRelativePath("p", "c", "M4A"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun clipRelativePath_rejectsTraversalId() {
        storage().clipRelativePath("../evil", "c", "mp4")
    }

    @Test
    fun resolve_blocksEveryTraversalVector() {
        val storage = storage()
        assertNull(storage.resolve(""))
        assertNull(storage.resolve("/absolute/path.mp4"))
        assertNull(storage.resolve("../escape.mp4"))
        assertNull(storage.resolve("p/../../escape.mp4"))
        assertNull(storage.resolve("p\\..\\escape.mp4"))
        assertNull(storage.resolve("p//double.mp4"))
        assertNull(storage.resolve("./p/c.mp4"))
        assertNotNull(storage.resolve("p/c.mp4"))
    }

    @Test
    fun copyAndDeleteProjectMedia_roundTrips() {
        val storage = storage()
        val source = requireNotNull(storage.resolve("src/a.mp4"))
        source.parentFile?.mkdirs()
        source.writeText("video-bytes")
        storage.copyProjectMedia("src", "dst")
        assertEquals("video-bytes", requireNotNull(storage.resolve("dst/a.mp4")).readText())
        assertEquals(11L, storage.mediaBytesUsed("dst"))
        assertTrue(storage.deleteProjectMedia("dst"))
        assertFalse(requireNotNull(storage.resolve("dst/a.mp4")).exists())
        assertFalse(storage.deleteProjectMedia("../escape"))
        assertTrue(requireNotNull(storage.resolve("src/a.mp4")).isFile)
    }

    @Test
    fun orphanedProjectIds_findsUnknownFolders() {
        val storage = storage()
        requireNotNull(storage.resolve("keep/a.mp4")).parentFile?.mkdirs()
        requireNotNull(storage.resolve("orphan/b.mp4")).parentFile?.mkdirs()
        assertEquals(listOf("orphan"), storage.orphanedProjectIds(setOf("keep")))
    }

    @Test
    fun deleteClipFile_isSafeForMissingAndUnsafePaths() {
        val storage = storage()
        assertTrue(storage.deleteClipFile("missing/file.mp4"))
        assertFalse(storage.deleteClipFile("../escape"))
        val file = requireNotNull(storage.resolve("p/c.mp4"))
        file.parentFile?.mkdirs()
        file.writeText("x")
        assertTrue(storage.deleteClipFile("p/c.mp4"))
        assertFalse(file.exists())
    }

    @Test
    fun availableBytes_isNonNegative() {
        assertTrue(storage().availableBytes() >= 0L)
    }

    @Test
    fun rootDirectory_isCanonical() {
        val storage = storage()
        assertEquals(storage.rootDirectory(), File(storage.rootDirectory().canonicalPath))
    }
}
