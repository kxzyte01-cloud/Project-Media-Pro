package com.projectmediapro.app.playback.effects

import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Decoded 3D LUT stored as a compact 2D strip RGBA atlas (`width = size * size`, `height = size`)
 * ready for single-pass GLES 2.0 trilinear sampling.
 *
 * Layout: pixel `(x = b * size + r, y = g)` holds `(R, G, B, 255)`.
 * Any imported `.cube` larger than [CubeLutParser.MAX_ATLAS_DIM] (e.g. 65^3) is automatically
 * trilinearly resampled to `33^3` (`1089 x 33` = 143.7 KB) to stay below GLES 2.0's `2048px`
 * guaranteed `GL_MAX_TEXTURE_SIZE` and protect 4 GB RAM devices.
 */
data class CubeLutData(
    val title: String,
    val size: Int,
    val rgbaBytes: ByteArray,
) {
    val atlasWidth: Int get() = size * size
    val atlasHeight: Int get() = size

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CubeLutData) return false
        return title == other.title && size == other.size && rgbaBytes.contentEquals(other.rgbaBytes)
    }

    override fun hashCode(): Int {
        var result = title.hashCode()
        result = 31 * result + size
        result = 31 * result + rgbaBytes.contentHashCode()
        return result
    }
}

/**
 * Pure-Kotlin Adobe / DaVinci `.cube` 3D LUT parser and trilinear resampler (inspired by
 * `ray-cast/lut` and `mattdesl/glsl-lut`, MIT).
 */
object CubeLutParser {

    const val MIN_LUT_DIM: Int = 2
    const val MAX_INPUT_DIM: Int = 65
    const val MAX_ATLAS_DIM: Int = 33
    const val MAX_CUBE_FILE_BYTES: Long = 12L * 1024L * 1024L
    private const val MAGIC: Int = 0x504D504C // "PMPL"
    private const val HEADER_SIZE: Int = 10
    private const val MAX_TITLE_BYTES: Int = 96
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun parse(
        input: InputStream,
        fallbackTitle: String = "Custom LUT",
        maxBytes: Long = MAX_CUBE_FILE_BYTES,
    ): CubeLutData {
        val cap = maxBytes.coerceIn(1024L, MAX_CUBE_FILE_BYTES)
        val counted = BoundedInputStream(input, cap)
        val reader = BufferedReader(InputStreamReader(counted, StandardCharsets.UTF_8), 8192)
        return parseReader(reader, fallbackTitle)
    }

    fun parseText(
        text: String,
        fallbackTitle: String = "Custom LUT",
    ): CubeLutData = parseReader(BufferedReader(text.reader()), fallbackTitle)

    private fun parseReader(
        reader: BufferedReader,
        fallbackTitle: String,
    ): CubeLutData {
        var title = fallbackTitle.trim().take(48).ifEmpty { "Custom LUT" }
        var size = -1
        var domainMinR = 0f
        var domainMinG = 0f
        var domainMinB = 0f
        var domainMaxR = 1f
        var domainMaxG = 1f
        var domainMaxB = 1f
        var values: FloatArray? = null
        var valueIndex = 0
        var expectedTriplets = 0
        var firstLine = true

        while (true) {
            var rawLine = reader.readLine() ?: break
            if (firstLine) {
                rawLine = rawLine.removePrefix("\uFEFF")
                firstLine = false
            }
            val commentIdx = rawLine.indexOf('#')
            val line = (if (commentIdx >= 0) rawLine.substring(0, commentIdx) else rawLine).trim()
            if (line.isEmpty()) continue

            when {
                line.startsWith("TITLE", ignoreCase = true) -> {
                    val rest = line.substring(5).trim().trim('"').trim()
                    if (rest.isNotEmpty()) {
                        title = rest.take(48)
                    }
                }
                line.startsWith("LUT_1D_SIZE", ignoreCase = true) -> {
                    throw IllegalArgumentException("1D .cube LUTs are not supported; please import a 3D .cube LUT.")
                }
                line.startsWith("LUT_3D_SIZE", ignoreCase = true) -> {
                    if (size != -1) throw IllegalArgumentException("Duplicate LUT_3D_SIZE header.")
                    val tokens = line.split(WHITESPACE_REGEX, limit = 3)
                    val parsedSize = tokens.getOrNull(1)?.toIntOrNull()
                        ?: throw IllegalArgumentException("Invalid LUT_3D_SIZE value.")
                    if (parsedSize !in MIN_LUT_DIM..MAX_INPUT_DIM) {
                        throw IllegalArgumentException(
                            "LUT_3D_SIZE $parsedSize out of supported range ($MIN_LUT_DIM..$MAX_INPUT_DIM).",
                        )
                    }
                    size = parsedSize
                    expectedTriplets = size * size * size
                    values = FloatArray(expectedTriplets * 3)
                }
                line.startsWith("DOMAIN_MIN", ignoreCase = true) -> {
                    val t = parseTriplet(line.substring(10).trim(), "DOMAIN_MIN")
                    domainMinR = t[0]
                    domainMinG = t[1]
                    domainMinB = t[2]
                }
                line.startsWith("DOMAIN_MAX", ignoreCase = true) -> {
                    val t = parseTriplet(line.substring(10).trim(), "DOMAIN_MAX")
                    domainMaxR = t[0]
                    domainMaxG = t[1]
                    domainMaxB = t[2]
                }
                else -> {
                    val buf = values
                        ?: throw IllegalArgumentException("Data row appeared before LUT_3D_SIZE header.")
                    if (valueIndex >= expectedTriplets * 3) {
                        throw IllegalArgumentException("Too many RGB entries for LUT_3D_SIZE $size.")
                    }
                    val triplet = parseTriplet(line, "RGB entry")
                    buf[valueIndex++] = triplet[0]
                    buf[valueIndex++] = triplet[1]
                    buf[valueIndex++] = triplet[2]
                }
            }
        }

        val rawValues = values ?: throw IllegalArgumentException("Missing LUT_3D_SIZE header in .cube file.")
        if (valueIndex != expectedTriplets * 3) {
            throw IllegalArgumentException(
                "Expected $expectedTriplets RGB entries for LUT_3D_SIZE $size, found ${valueIndex / 3}.",
            )
        }
        val spanR = domainMaxR - domainMinR
        val spanG = domainMaxG - domainMinG
        val spanB = domainMaxB - domainMinB
        if (!spanR.isFinite() || !spanG.isFinite() || !spanB.isFinite() ||
            spanR <= 1e-6f || spanG <= 1e-6f || spanB <= 1e-6f
        ) {
            throw IllegalArgumentException("Invalid DOMAIN_MIN / DOMAIN_MAX range in .cube file.")
        }

        // Per Adobe .cube 1.0 spec, table outputs are normalized [0, 1] RGB values.
        for (i in rawValues.indices) {
            rawValues[i] = rawValues[i].coerceIn(0f, 1f)
        }

        // DOMAIN_MIN / DOMAIN_MAX specify the INPUT coordinate domain mapped onto grid [0, N-1].
        // Bake any non-[0, 1] input domain directly into the atlas during trilinear resampling.
        val hasCustomDomain = domainMinR != 0f || domainMinG != 0f || domainMinB != 0f ||
            domainMaxR != 1f || domainMaxG != 1f || domainMaxB != 1f
        val finalSize: Int
        val finalValues: FloatArray
        if (size > MAX_ATLAS_DIM || hasCustomDomain) {
            finalSize = size.coerceAtMost(MAX_ATLAS_DIM)
            finalValues = resampleTrilinear(
                src = rawValues,
                srcSize = size,
                dstSize = finalSize,
                domainMinR = domainMinR,
                domainMinG = domainMinG,
                domainMinB = domainMinB,
                spanR = spanR,
                spanG = spanG,
                spanB = spanB,
            )
        } else {
            finalSize = size
            finalValues = rawValues
        }

        val rgba = packStripAtlas(finalValues, finalSize)
        return CubeLutData(title = title, size = finalSize, rgbaBytes = rgba)
    }

    /**
     * Serializes [CubeLutData] into a compact binary `.pmplut` payload (`<= 144 KB`) for instant
     * offline loading without re-parsing multi-megabyte `.cube` text.
     */
    fun encodeBinary(data: CubeLutData): ByteArray {
        require(data.size in MIN_LUT_DIM..MAX_ATLAS_DIM) { "Invalid atlas size ${data.size}" }
        val expectedRgba = data.size * data.size * data.size * 4
        require(data.rgbaBytes.size == expectedRgba) { "Invalid RGBA payload length" }
        val titleBytes = truncateUtf8Safe(data.title, MAX_TITLE_BYTES)
        val out = ByteArray(HEADER_SIZE + titleBytes.size + expectedRgba)
        writeIntBe(out, 0, MAGIC)
        out[4] = data.size.toByte()
        out[5] = 0 // format version 0
        out[6] = ((titleBytes.size ushr 8) and 0xFF).toByte()
        out[7] = (titleBytes.size and 0xFF).toByte()
        out[8] = 0
        out[9] = 0
        System.arraycopy(titleBytes, 0, out, HEADER_SIZE, titleBytes.size)
        System.arraycopy(data.rgbaBytes, 0, out, HEADER_SIZE + titleBytes.size, expectedRgba)
        return out
    }

    fun decodeBinary(bytes: ByteArray): CubeLutData {
        if (bytes.size < HEADER_SIZE) throw IllegalArgumentException("Truncated LUT binary header.")
        val magic = readIntBe(bytes, 0)
        if (magic != MAGIC) throw IllegalArgumentException("Invalid LUT binary magic.")
        val size = bytes[4].toInt() and 0xFF
        val version = bytes[5].toInt() and 0xFF
        if (version != 0) throw IllegalArgumentException("Unsupported LUT binary version: $version")
        if (size !in MIN_LUT_DIM..MAX_ATLAS_DIM) {
            throw IllegalArgumentException("Invalid LUT binary size: $size")
        }
        val titleLen = ((bytes[6].toInt() and 0xFF) shl 8) or (bytes[7].toInt() and 0xFF)
        if (titleLen > 256) throw IllegalArgumentException("Invalid LUT title length.")
        val expectedRgba = size * size * size * 4
        if (bytes.size != HEADER_SIZE + titleLen + expectedRgba) {
            throw IllegalArgumentException("Corrupt LUT binary size.")
        }
        val title = String(bytes, HEADER_SIZE, titleLen, StandardCharsets.UTF_8).ifBlank { "Custom LUT" }
        val rgba = bytes.copyOfRange(HEADER_SIZE + titleLen, bytes.size)
        return CubeLutData(title = title, size = size, rgbaBytes = rgba)
    }

    /** Reads only the `.pmplut` header (`<= 266` bytes) without loading the full RGBA atlas. */
    fun decodeBinaryHeader(file: File): Pair<String, Int>? {
        if (!file.isFile) return null
        val fileLen = file.length()
        if (fileLen < HEADER_SIZE.toLong()) return null
        return try {
            FileInputStream(file).use { fis ->
                val header = ByteArray(HEADER_SIZE)
                if (fis.read(header) != HEADER_SIZE) return@use null
                if (readIntBe(header, 0) != MAGIC) return@use null
                val size = header[4].toInt() and 0xFF
                val version = header[5].toInt() and 0xFF
                if (version != 0 || size !in MIN_LUT_DIM..MAX_ATLAS_DIM) return@use null
                val titleLen = ((header[6].toInt() and 0xFF) shl 8) or (header[7].toInt() and 0xFF)
                if (titleLen > 256) return@use null
                val expectedLen = HEADER_SIZE.toLong() + titleLen.toLong() + size.toLong() * size.toLong() * size.toLong() * 4L
                if (fileLen != expectedLen) return@use null
                val titleBuf = ByteArray(titleLen)
                var read = 0
                while (read < titleLen) {
                    val n = fis.read(titleBuf, read, titleLen - read)
                    if (n <= 0) return@use null
                    read += n
                }
                val title = String(titleBuf, StandardCharsets.UTF_8).ifBlank { "Custom LUT" }
                title to size
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun packStripAtlas(rgbValues: FloatArray, size: Int): ByteArray {
        val width = size * size
        val rgba = ByteArray(width * size * 4)
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    val srcOffset = (b * size * size + g * size + r) * 3
                    val x = b * size + r
                    val dstOffset = (g * width + x) * 4
                    rgba[dstOffset] = (rgbValues[srcOffset].coerceIn(0f, 1f) * 255f).roundToInt().toByte()
                    rgba[dstOffset + 1] = (rgbValues[srcOffset + 1].coerceIn(0f, 1f) * 255f).roundToInt().toByte()
                    rgba[dstOffset + 2] = (rgbValues[srcOffset + 2].coerceIn(0f, 1f) * 255f).roundToInt().toByte()
                    rgba[dstOffset + 3] = 255.toByte()
                }
            }
        }
        return rgba
    }

    private fun resampleTrilinear(
        src: FloatArray,
        srcSize: Int,
        dstSize: Int,
        domainMinR: Float,
        domainMinG: Float,
        domainMinB: Float,
        spanR: Float,
        spanG: Float,
        spanB: Float,
    ): FloatArray {
        val dst = FloatArray(dstSize * dstSize * dstSize * 3)
        val srcMax = (srcSize - 1).toFloat()
        val dstMax = (dstSize - 1).toFloat()
        for (b in 0 until dstSize) {
            val inB = b / dstMax
            val sb = ((inB - domainMinB) / spanB).coerceIn(0f, 1f) * srcMax
            val b0 = floor(sb).toInt().coerceIn(0, srcSize - 1)
            val b1 = (b0 + 1).coerceAtMost(srcSize - 1)
            val fb = sb - b0
            for (g in 0 until dstSize) {
                val inG = g / dstMax
                val sg = ((inG - domainMinG) / spanG).coerceIn(0f, 1f) * srcMax
                val g0 = floor(sg).toInt().coerceIn(0, srcSize - 1)
                val g1 = (g0 + 1).coerceAtMost(srcSize - 1)
                val fg = sg - g0
                for (r in 0 until dstSize) {
                    val inR = r / dstMax
                    val sr = ((inR - domainMinR) / spanR).coerceIn(0f, 1f) * srcMax
                    val r0 = floor(sr).toInt().coerceIn(0, srcSize - 1)
                    val r1 = (r0 + 1).coerceAtMost(srcSize - 1)
                    val fr = sr - r0
                    val dstIdx = (b * dstSize * dstSize + g * dstSize + r) * 3
                    for (ch in 0..2) {
                        val c000 = sampleSrc(src, srcSize, r0, g0, b0, ch)
                        val c100 = sampleSrc(src, srcSize, r1, g0, b0, ch)
                        val c010 = sampleSrc(src, srcSize, r0, g1, b0, ch)
                        val c110 = sampleSrc(src, srcSize, r1, g1, b0, ch)
                        val c001 = sampleSrc(src, srcSize, r0, g0, b1, ch)
                        val c101 = sampleSrc(src, srcSize, r1, g0, b1, ch)
                        val c011 = sampleSrc(src, srcSize, r0, g1, b1, ch)
                        val c111 = sampleSrc(src, srcSize, r1, g1, b1, ch)
                        val c00 = c000 + (c100 - c000) * fr
                        val c10 = c010 + (c110 - c010) * fr
                        val c01 = c001 + (c101 - c001) * fr
                        val c11 = c011 + (c111 - c011) * fr
                        val c0 = c00 + (c10 - c00) * fg
                        val c1 = c01 + (c11 - c01) * fg
                        dst[dstIdx + ch] = (c0 + (c1 - c0) * fb).coerceIn(0f, 1f)
                    }
                }
            }
        }
        return dst
    }

    private fun sampleSrc(src: FloatArray, size: Int, r: Int, g: Int, b: Int, ch: Int): Float =
        src[(b * size * size + g * size + r) * 3 + ch]

    private fun parseTriplet(text: String, label: String): FloatArray {
        val parts = text.split(WHITESPACE_REGEX, limit = 4)
        if (parts.size < 3) throw IllegalArgumentException("Malformed $label line.")
        val r = parts[0].toFloatOrNull()
        val g = parts[1].toFloatOrNull()
        val b = parts[2].toFloatOrNull()
        if (r == null || g == null || b == null || !r.isFinite() || !g.isFinite() || !b.isFinite()) {
            throw IllegalArgumentException("Non-finite float in $label line.")
        }
        return floatArrayOf(r, g, b)
    }

    private fun truncateUtf8Safe(text: String, maxBytes: Int): ByteArray {
        val full = text.toByteArray(StandardCharsets.UTF_8)
        if (full.size <= maxBytes) return full
        val sb = StringBuilder()
        var used = 0
        var idx = 0
        while (idx < text.length) {
            val cp = text.codePointAt(idx)
            val charBytes = when {
                cp <= 0x7F -> 1
                cp <= 0x7FF -> 2
                cp <= 0xFFFF -> 3
                else -> 4
            }
            if (used + charBytes > maxBytes) break
            sb.appendCodePoint(cp)
            used += charBytes
            idx += Character.charCount(cp)
        }
        return sb.toString().toByteArray(StandardCharsets.UTF_8)
    }

    private fun formatByteCap(cap: Long): String =
        if (cap >= 1024L * 1024L) "${cap / (1024L * 1024L)} MB" else "$cap bytes"

    private class BoundedInputStream(
        source: InputStream,
        private val maxBytes: Long,
    ) : FilterInputStream(source) {
        private var bytesRead = 0L

        override fun read(): Int {
            val value = super.read()
            if (value >= 0) {
                bytesRead += 1L
                if (bytesRead > maxBytes) {
                    throw IllegalArgumentException("LUT file exceeds ${formatByteCap(maxBytes)} limit.")
                }
            }
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) {
                bytesRead += count.toLong()
                if (bytesRead > maxBytes) {
                    throw IllegalArgumentException("LUT file exceeds ${formatByteCap(maxBytes)} limit.")
                }
            }
            return count
        }
    }

    private fun writeIntBe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = ((value ushr 24) and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 3] = (value and 0xFF).toByte()
    }

    private fun readIntBe(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)
}
