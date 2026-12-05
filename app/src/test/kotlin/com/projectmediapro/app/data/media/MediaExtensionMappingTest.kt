package com.projectmediapro.app.data.media


import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test


class MediaExtensionMappingTest {


    @Test
    fun audioMimeMapping_coversEverySupportedFormat() {
        assertEquals("mp3", audioExtensionFor("audio/mpeg"))
        assertEquals("m4a", audioExtensionFor("audio/mp4"))
        assertEquals("m4a", audioExtensionFor("audio/x-m4a"))
        assertEquals("wav", audioExtensionFor("audio/x-wav"))
        assertEquals("ogg", audioExtensionFor("application/ogg"))
        assertEquals("ogg", audioExtensionFor("audio/opus"))
        assertEquals("flac", audioExtensionFor("audio/flac"))
        assertEquals("aac", audioExtensionFor("audio/aacp"))
        assertEquals("m4a", audioExtensionFor(null))
        assertEquals("mp3", audioExtensionFor("audio/mpeg; codecs=mp3"))
    }


    @Test
    fun audioSniffing_recoversOctetStreamProviders() {
        assertEquals("audio/mpeg", audioMimeFromExtension("MP3"))
        assertEquals("audio/wav", audioMimeFromExtension("wav"))
        assertEquals("audio/flac", audioMimeFromExtension("flac"))
        assertEquals("audio/ogg", audioMimeFromExtension("opus"))
        assertNull(audioMimeFromExtension("mp4"))
    }


    @Test
    fun videoAndImageMapping_coversPipAndGreenScreenPacks() {
        assertEquals("mp4", videoExtensionFor("video/mp4"))
        assertEquals("webm", videoExtensionFor("video/webm"))
        assertEquals("mkv", videoExtensionFor("video/x-matroska"))
        assertEquals("mov", videoExtensionFor("video/quicktime"))
        assertEquals("mp4", videoExtensionFor(null))
        assertEquals("video/mp4", videoMimeFromExtension("m4v"))
        assertNull(videoMimeFromExtension("png"))


        assertEquals("png", imageExtensionFor("image/png"))
        assertEquals("jpg", imageExtensionFor("image/jpeg"))
        assertEquals("webp", imageExtensionFor("image/webp"))
        assertEquals("gif", imageExtensionFor("image/gif"))
        assertEquals("heic", imageExtensionFor("image/heic"))
        assertEquals("image/jpeg", imageMimeFromExtension("JPG"))
        assertNull(imageMimeFromExtension("mp3"))
    }


    @Test
    fun fontHeaderValidator_acceptsRealFontMagicAndRejectsJunk() {
        assertTrue(FontHeaderValidator.isValidFontHeader(byteArrayOf(0x00, 0x01, 0x00, 0x00)))
        assertTrue(FontHeaderValidator.isValidFontHeader("OTTO".toByteArray()))
        assertTrue(FontHeaderValidator.isValidFontHeader("true".toByteArray()))
        assertTrue(FontHeaderValidator.isValidFontHeader("ttcf".toByteArray()))
        assertTrue(FontHeaderValidator.isOpenType("OTTO".toByteArray()))
        assertFalse(FontHeaderValidator.isOpenType("true".toByteArray()))
        assertFalse(
            FontHeaderValidator.isValidFontHeader(
                byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 0x03, 0x04),
            ),
        )
        assertFalse(FontHeaderValidator.isValidFontHeader(byteArrayOf(0x00)))
        assertFalse(FontHeaderValidator.isValidFontHeader(ByteArray(0)))
    }
}
