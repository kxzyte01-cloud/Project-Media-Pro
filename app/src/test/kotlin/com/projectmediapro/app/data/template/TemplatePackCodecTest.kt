package com.projectmediapro.app.data.template


import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.core.model.Slot
import com.projectmediapro.core.model.SlotRole
import com.projectmediapro.core.model.Template
import com.projectmediapro.core.model.TemplateSerializer
import com.projectmediapro.core.model.TrackType
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder


class TemplatePackCodecTest {


    @get:Rule
    val temp = TemporaryFolder()


    private var counter = 0


    private fun storage() = ProjectMediaStorage(temp.newFolder("template_media"))


    private fun stageMedia(storage: ProjectMediaStorage, relativePath: String, payload: String): File {
        val file = requireNotNull(storage.resolve(relativePath))
        requireNotNull(file.parentFile).mkdirs()
        file.writeText(payload)
        return file
    }


    @Test
    fun exportImport_roundTripsLockedMediaAndRemapsIds() {
        val storage = storage()
        val template = Template(
            id = "tpl-source",
            name = "Editorial Serif",
            slots = listOf(
                Slot(id = "v1", label = "Video 1", requiredType = TrackType.VIDEO),
                Slot(
                    id = "ov1", label = "Paper", requiredType = TrackType.OVERLAY,
                    role = SlotRole.OVERLAY, filledMediaUri = "tpl-source/paper.png",
                    isReplaceable = false, durationMs = 4_000L,
                ),
            ),
        )
        stageMedia(storage, "tpl-source/paper.png", "paper-bytes")


        val out = ByteArrayOutputStream()
        TemplatePackCodec.exportTemplatePack(template, storage, out)
        assertTrue(out.size() > 0)


        val imported = TemplatePackCodec.importTemplatePack(
            ByteArrayInputStream(out.toByteArray()),
            storage,
        ) { "new${counter++}" }


        assertNotEquals(template.id, imported.id)
        assertEquals("Editorial Serif", imported.name)
        val lockedSlot = imported.slots.first { it.role == SlotRole.OVERLAY }
        val lockedUri = requireNotNull(lockedSlot.filledMediaUri)
        assertTrue(lockedUri.startsWith("${imported.id}/"))
        assertEquals("paper-bytes", requireNotNull(storage.resolve(lockedUri)).readText())
        assertNull(imported.slots.first { it.role == SlotRole.MAIN_VIDEO }.filledMediaUri)
    }


    @Test
    fun import_rejectsZipSlipAndRollsBackMedia() {
        val storage = storage()
        val evil = ByteArrayOutputStream()
        ZipOutputStream(evil).use { zip ->
            zip.putNextEntry(ZipEntry("media/../../escape.png"))
            zip.write("x".toByteArray())
            zip.closeEntry()
        }
        val result = runCatching {
            TemplatePackCodec.importTemplatePack(ByteArrayInputStream(evil.toByteArray()), storage) { "new${counter++}" }
        }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IOException)
        assertTrue(storage.orphanedProjectIds(emptySet()).isEmpty())
    }


    @Test
    fun import_rejectsMissingTemplateJson() {
        val storage = storage()
        val pack = ByteArrayOutputStream()
        ZipOutputStream(pack).use { zip ->
            zip.putNextEntry(ZipEntry("media/a.png"))
            zip.write("x".toByteArray())
            zip.closeEntry()
        }
        val result = runCatching {
            TemplatePackCodec.importTemplatePack(ByteArrayInputStream(pack.toByteArray()), storage) { "new${counter++}" }
        }
        assertTrue(result.isFailure)
        assertTrue(storage.listMediaFiles("new0").isEmpty())
    }


    @Test
    fun import_rejectsDuplicateMediaEntries() {
        val storage = storage()
        val pack = ByteArrayOutputStream()
        ZipOutputStream(pack).use { zip ->
            zip.putNextEntry(ZipEntry("template.json"))
            zip.write(TemplateSerializer.serialize(Template(id = "t", name = "T")).toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("media/a.png"))
            zip.write("x".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("media/b.png"))
            zip.write("y".toByteArray())
            zip.closeEntry()
        }
        // Patch the 2nd entry name in-place to simulate a crafted ZIP containing duplicate "media/a.png" entries.
        val rawBytes = pack.toByteArray()
        val needle = "media/b.png".toByteArray(Charsets.US_ASCII)
        val replacement = "media/a.png".toByteArray(Charsets.US_ASCII)
        for (i in 0..(rawBytes.size - needle.size)) {
            if (needle.indices.all { j -> rawBytes[i + j] == needle[j] }) {
                for (j in replacement.indices) rawBytes[i + j] = replacement[j]
            }
        }
        val result = runCatching {
            TemplatePackCodec.importTemplatePack(ByteArrayInputStream(rawBytes), storage) { "new${counter++}" }
        }
        assertTrue(result.isFailure)
    }


    /** A pack that claims bundled media but omits the file must be rejected, not silently blanked. */
    @Test
    fun import_rejectsSlotReferencingAbsentBundledMedia() {
        val storage = storage()
        val pack = ByteArrayOutputStream()
        val template = Template(
            id = "t",
            name = "Broken Pack",
            slots = listOf(
                Slot(
                    id = "ov", label = "Paper", requiredType = TrackType.OVERLAY,
                    role = SlotRole.OVERLAY, filledMediaUri = "t/paper.png", isReplaceable = false,
                ),
            ),
        )
        ZipOutputStream(pack).use { zip ->
            zip.putNextEntry(ZipEntry("template.json"))
            zip.write(TemplateSerializer.serialize(template).toByteArray())
            zip.closeEntry()
        }
        val result = runCatching {
            TemplatePackCodec.importTemplatePack(ByteArrayInputStream(pack.toByteArray()), storage) { "new${counter++}" }
        }
        assertTrue(result.isFailure)
        val failure = result.exceptionOrNull()
        assertTrue(failure is IOException)
        assertTrue(failure?.message?.contains("missing bundled media") == true)
        assertTrue(storage.listMediaFiles("new0").isEmpty())
    }


    @Test
    fun export_failsLoudlyWhenLockedMediaMissing() {
        val storage = storage()
        val template = Template(
            id = "tpl",
            name = "T",
            slots = listOf(
                Slot(
                    id = "ov", label = "Missing", requiredType = TrackType.OVERLAY,
                    role = SlotRole.OVERLAY, filledMediaUri = "tpl/gone.png", isReplaceable = false,
                ),
            ),
        )
        val result = runCatching {
            TemplatePackCodec.exportTemplatePack(template, storage, ByteArrayOutputStream())
        }
        assertTrue(result.isFailure)
    }

    @Test
    fun import_rethrowsCancellationExceptionAfterCleanup() {
        val storage = storage()
        val pack = ByteArrayOutputStream()
        val template = Template(
            id = "t",
            name = "T",
            slots = listOf(
                Slot(id = "s1", label = "Main", requiredType = TrackType.VIDEO),
            ),
        )
        ZipOutputStream(pack).use { zip ->
            zip.putNextEntry(ZipEntry("template.json"))
            zip.write(TemplateSerializer.serialize(template).toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("media/a.png"))
            zip.write("staged-bytes".toByteArray())
            zip.closeEntry()
        }
        var calls = 0
        var caught: Throwable? = null
        try {
            TemplatePackCodec.importTemplatePack(ByteArrayInputStream(pack.toByteArray()), storage) {
                when (calls++) {
                    0 -> "tpl_cancel"
                    1 -> "media_0"
                    else -> throw CancellationException("cancelled by caller")
                }
            }
        } catch (t: Throwable) {
            caught = t
        }
        assertTrue("Expected CancellationException, got $caught", caught is CancellationException)
        assertTrue(storage.listMediaFiles("tpl_cancel").isEmpty())
    }
}
