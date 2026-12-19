package com.projectmediapro.app.data.template


import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.project.BackupArchiveIo
import com.projectmediapro.core.model.Template
import com.projectmediapro.core.model.TemplateSerializer
import com.projectmediapro.core.model.TemplateVariable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException


/**
 * Portable offline `.zip` Template Packs (`template.json` + bundled locked media), with
 * zip-slip rejection, hard size/entry caps, and full media rollback on corrupt archives.
 * A pack that references bundled media it does not actually contain is rejected outright.
 */
object TemplatePackCodec {
    private const val TEMPLATE_JSON_ENTRY = "template.json"
    private const val MEDIA_PREFIX = "media/"
    private const val MAX_PACK_BYTES = 250L * 1024L * 1024L
    private const val MAX_JSON_BYTES = 2L * 1024L * 1024L
    private const val MAX_ENTRIES = 128
    private val SAFE_MEDIA_EXTENSIONS = setOf(
        "mp4", "mov", "mkv", "webm", "m4a", "mp3", "wav", "aac", "ogg", "png", "jpg", "jpeg", "webp",
    )


    @Throws(IOException::class)
    fun exportTemplatePack(
        template: Template,
        mediaStorage: ProjectMediaStorage,
        outputStream: OutputStream,
    ) {
        ZipOutputStream(outputStream).use { zipOut ->
            val jsonBytes = TemplateSerializer.serialize(template).toByteArray(Charsets.UTF_8)
            if (jsonBytes.size.toLong() > MAX_JSON_BYTES) {
                throw IOException("Template metadata exceeds maximum allowed pack JSON size")
            }
            zipOut.putNextEntry(ZipEntry(TEMPLATE_JSON_ENTRY))
            zipOut.write(jsonBytes)
            zipOut.closeEntry()


            var exportedBytes = jsonBytes.size.toLong()
            var exportedEntries = 1
            val seenUris = LinkedHashSet<String>()
            val seenEntryNames = HashSet<String>()
            for (slot in template.slots) {
                val rel = slot.filledMediaUri?.takeIf { it.isNotBlank() } ?: continue
                if (!seenUris.add(rel)) continue
                val file = mediaStorage.resolve(rel)
                    ?: throw IOException("Missing locked template media for slot ${slot.id}: $rel")
                if (!file.isFile) {
                    throw IOException("Locked template media file does not exist for slot ${slot.id}: $rel")
                }
                val fileSize = file.length()
                exportedEntries++
                if (exportedEntries > MAX_ENTRIES) {
                    throw IOException("Template pack exceeds maximum entry limit ($MAX_ENTRIES)")
                }
                if (exportedBytes + fileSize > MAX_PACK_BYTES) {
                    throw IOException("Template pack exceeds maximum size limit ($MAX_PACK_BYTES bytes)")
                }
                val entryName = MEDIA_PREFIX + file.name
                if (!BackupArchiveIo.isSafeEntryName(entryName)) {
                    throw IOException("Unsafe template pack entry name: $entryName")
                }
                if (!seenEntryNames.add(entryName)) {
                    throw IOException("Duplicate media filename in template pack: ${file.name}")
                }
                zipOut.putNextEntry(ZipEntry(entryName))
                FileInputStream(file).use { input ->
                    BackupArchiveIo.copyBounded(input, zipOut, fileSize)
                }
                zipOut.closeEntry()
                exportedBytes += fileSize
            }
            zipOut.finish()
        }
    }


    @Throws(IOException::class)
    fun importTemplatePack(
        inputStream: InputStream,
        mediaStorage: ProjectMediaStorage,
        idProvider: () -> String = { UUID.randomUUID().toString() },
    ): Template {
        val newTemplateId = idProvider()
        var parsedTemplate: Template? = null
        val extractedByFileName = mutableMapOf<String, String>()
        var totalBytes = 0L
        var entryCount = 0
        try {
            ZipInputStream(inputStream).use { zipIn ->
                while (true) {
                    val entry = zipIn.nextEntry ?: break
                    entryCount++
                    if (entryCount > MAX_ENTRIES) {
                        throw IOException("Template pack contains too many entries")
                    }
                    val entryName = entry.name
                    if (!BackupArchiveIo.isSafeEntryName(entryName, allowTrailingSlash = entry.isDirectory)) {
                        throw IOException("Template pack contains unsafe entry path: $entryName")
                    }
                    if (entry.isDirectory) {
                        zipIn.closeEntry()
                        continue
                    }
                    when {
                        entryName == TEMPLATE_JSON_ENTRY -> {
                            if (parsedTemplate != null) {
                                throw IOException("Duplicate $TEMPLATE_JSON_ENTRY entry in template pack")
                            }
                            val bytes = BackupArchiveIo.readBounded(
                                zipIn,
                                minOf(MAX_JSON_BYTES, MAX_PACK_BYTES - totalBytes),
                            )
                            totalBytes += bytes.size
                            val decoded = TemplateSerializer.deserialize(bytes.toString(Charsets.UTF_8))
                            if (decoded.schemaVersion != Template.CURRENT_SCHEMA_VERSION) {
                                throw IOException("Unsupported template schema version: ${decoded.schemaVersion}")
                            }
                            parsedTemplate = decoded
                        }
                        entryName.startsWith(MEDIA_PREFIX) -> {
                            val rawName = entryName.removePrefix(MEDIA_PREFIX)
                            if (rawName.isEmpty() || rawName.contains('/')) {
                                throw IOException("Invalid media entry in template pack: $entryName")
                            }
                            if (extractedByFileName.containsKey(rawName)) {
                                throw IOException("Duplicate media entry in template pack: $rawName")
                            }
                            val rawExt = if (rawName.contains('.')) rawName.substringAfterLast('.').lowercase() else ""
                            if (rawExt !in SAFE_MEDIA_EXTENSIONS) {
                                throw IOException("Unsupported media extension in template pack: $rawName")
                            }
                            val ext = rawExt
                            val relPath = mediaStorage.clipRelativePath(newTemplateId, idProvider(), ext)
                            val destFile = mediaStorage.resolve(relPath)
                                ?: throw IOException("Could not resolve media destination")
                            val written = BackupArchiveIo.writeFileBounded(
                                zipIn,
                                destFile,
                                MAX_PACK_BYTES - totalBytes,
                            )
                            totalBytes += written
                            extractedByFileName[rawName] = relPath
                        }
                        else -> throw IOException("Unexpected entry in template pack: $entryName")
                    }
                    zipIn.closeEntry()
                }
            }
            val source = parsedTemplate ?: throw IOException("Template pack is missing template.json")
            val now = System.currentTimeMillis()
            val remappedSlots = source.slots.map { slot ->
                val oldUri = slot.filledMediaUri
                val newUri = if (!oldUri.isNullOrBlank()) {
                    extractedByFileName[oldUri.replace('\\', '/').substringAfterLast('/')]
                        ?: throw IOException(
                            "Template pack is missing bundled media for slot ${slot.id}: $oldUri",
                        )
                } else {
                    null
                }
                slot.copy(id = idProvider(), filledMediaUri = newUri)
            }
            val sanitizedTextClips = source.textClips.map { tc ->
                val style = tc.textStyle
                if (style?.customFontPath != null) tc.copy(textStyle = style.copy(customFontPath = null)) else tc
            }
            val sanitizedNews = source.newsOverlays.map { news ->
                if (news.content.imageUri.isNotEmpty() || news.content.logoUri.isNotEmpty()) {
                    news.copy(content = news.content.copy(imageUri = "", logoUri = ""))
                } else {
                    news
                }
            }
            return source.copy(
                id = newTemplateId,
                slots = remappedSlots,
                textClips = sanitizedTextClips,
                newsOverlays = sanitizedNews,
                variables = TemplateVariable.sanitizeAll(source.variables),
                captionStyleJson = sanitizeCaptionStyleJson(source.captionStyleJson),
                updatedAt = now,
            )
        } catch (cancelled: CancellationException) {
            mediaStorage.deleteProjectMedia(newTemplateId)
            throw cancelled
        } catch (io: IOException) {
            mediaStorage.deleteProjectMedia(newTemplateId)
            throw io
        } catch (error: Exception) {
            mediaStorage.deleteProjectMedia(newTemplateId)
            throw IOException("Invalid or corrupted template pack", error)
        }
    }

    private val styleJson = Json { ignoreUnknownKeys = true }

    /** Strip device-local customFontPath when importing untrusted template packs. */
    private fun sanitizeCaptionStyleJson(raw: String?): String? {
        if (raw.isNullOrBlank()) return raw
        return runCatching {
            val obj = styleJson.parseToJsonElement(raw).jsonObject
            if (!obj.containsKey("customFontPath") && !obj.containsKey("customMotionPackPath")) return@runCatching raw
            JsonObject(obj.filterKeys { it != "customFontPath" && it != "customMotionPackPath" }).toString()
        }.getOrNull()
    }
}
