package io.github.loukious.messengerplus.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaInfoTest {
    @Test fun datesReadTheSameFromPhotosAndVideos() {
        assertEquals("2026-12-27 09:10", MediaInfo.date("2026:12:27 09:10:00"))
        assertEquals("2026-12-27 09:10 UTC", MediaInfo.date("20261227T091000.000Z"))
        assertEquals("yesterday", MediaInfo.date("yesterday"))
    }

    @Test fun numbersAreReadable() {
        assertEquals("9.8 KB", MediaInfo.size(9_837))
        assertEquals("3.25 MB", MediaInfo.size(3_250_000))
        assertEquals("1:05.5", MediaInfo.duration(65_500))
        assertEquals("1/120 s", MediaInfo.exposure(0.00833))
        assertEquals("2.0 s", MediaInfo.exposure(2.0))
        assertNull(MediaInfo.exposure(0.0))
        assertEquals("H.264", MediaInfo.codec("video/avc"))
        assertEquals("flac", MediaInfo.codec("audio/flac"))
    }

    @Test fun tagNamesAndValuesAreReadable() {
        assertEquals("Lens model", MediaInfo.label("LensModel"))
        assertEquals("ISO speed", MediaInfo.label("ISO Speed"))
        assertEquals("2.8", MediaInfo.fraction("28/10"))
        assertEquals("1/2,3/4", MediaInfo.fraction("1/2,3/4"))
        assertNull(MediaInfo.fraction("0/0"))
        assertNull("binary data", MediaInfo.readable("a\u0001b"))
        assertEquals("Pixel 9", MediaInfo.readable("Pixel 9\u0000"))
    }

    private fun box(type: String, vararg parts: ByteArray) = number(8 + parts.sumOf { it.size }) + type.toByteArray(Charsets.ISO_8859_1) + join(parts)
    private fun number(value: Int): ByteArray = java.nio.ByteBuffer.allocate(4).putInt(value).array()
    private fun join(parts: Array<out ByteArray>) = parts.fold(ByteArray(0)) { all, part -> all + part }

    private fun meta(isoStart: ByteArray): ByteArray {
        fun item(index: Int, text: String): ByteArray {
            val data = box("data", number(1), number(0), text.toByteArray())
            return number(8 + data.size) + number(index) + data
        }
        return box(
            "meta", isoStart, box("hdlr", ByteArray(24)),
            box("keys", number(0), number(2), box("mdta", "com.android.manufacturer".toByteArray()), box("mdta", "com.android.model".toByteArray())),
            box("ilst", item(1, "Google"), item(2, "Pixel 9")),
        )
    }

    @Test fun phoneModelIsReadFromVideos() {
        val expected = listOf("Make" to "Google", "Model" to "Pixel 9")
        assertEquals("QuickTime", expected, VideoTags.parse(box("mvhd", ByteArray(20)) + meta(ByteArray(0))))
        assertEquals("ISO", expected, VideoTags.parse(box("mvhd", ByteArray(20)) + meta(number(0))))
        assertEquals(emptyList<Any>(), VideoTags.parse(box("mvhd", ByteArray(20))))
        assertEquals(emptyList<Any>(), VideoTags.parse(ByteArray(3)))
    }

    @Test fun messageNotesAreRecognisedByTheirLook() {
        val now = 1_798_000_000_000L
        val notes = MediaInfoHook.notes(listOf("1234567", "https://a/b.jpg", "IMG 1.JPG", "image/png"), listOf(0, 7, now - 1000, now - 5000), now)
        assertEquals(listOf("Sent", "File name"), notes.map { it.first })
        assertEquals(listOf("IMG 1.JPG"), notes.drop(1).map { it.second })
        assertEquals(emptyList<Any>(), MediaInfoHook.notes(listOf("abc"), listOf(5), now))
    }

    @Test fun shapesAreNamedOnlyWhenFamiliar() {
        assertEquals("9:16", MediaInfo.shape(1080, 1920))
        assertEquals("3:4", MediaInfo.shape(1536, 2048))
        assertNull(MediaInfo.shape(683, 1024))
    }

    @Test fun jpegHeaderShowsCompression() {
        val table = ByteArray(65).also { it.fill(1, 1) }
        val frame = byteArrayOf(8, 0, 9, 0, 9, 3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1)
        fun part(marker: Int, body: ByteArray) = byteArrayOf(0xff.toByte(), marker.toByte(), 0, (body.size + 2).toByte()) + body
        val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte()) + part(0xdb, table) + part(0xc2, frame)
        assertEquals(
            listOf("JPEG quality" to "about 99 of 100", "JPEG encoding" to "progressive", "Color detail" to "quarter (4:2:0)"),
            JpegInfo.parse(jpeg),
        )
        assertEquals(emptyList<Any>(), JpegInfo.parse(ByteArray(10)))
    }

    @Test fun internalMenuOpensOncePerRequest() {
        assertTrue(InternalMenu.isDue(request = 1_000, handled = 0, now = 2_000))
        assertFalse(InternalMenu.isDue(request = 1_000, handled = 1_000, now = 2_000))
        assertFalse("too late", InternalMenu.isDue(request = 1_000, handled = 0, now = 100_000))
        assertFalse("never asked", InternalMenu.isDue(request = 0, handled = 0, now = 1_000))
    }
}
