package io.github.loukious.messengerplus.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.RandomAccessFile

class MediaQualityHookTest {
    @get:Rule val folder = TemporaryFolder()

    @Suppress("unused")
    private class Encoder(val bitrateBps: Int, val applicationType: Int, val enableDtx: Boolean, val maxBandwidth: Int)

    @Suppress("unused")
    private class OldConfig {
        @JvmField var opusEncoderBitrateBps = 32_000L
        @JvmField var opusEncoderMaxBandwidthHz = 1103L
        @JvmField var opusRecorderNsMode = 3L
        @JvmField var opusRecorderDenoiserEnabled = true
        @JvmField var opusRecorderDenoiserIntensity = 0.5f
    }

    @Test fun encoderOptionsAreRaised() {
        val encoder = Encoder(32_000, 2048, true, 1104)
        MediaQualityHook.change(encoder, MediaQualityHook::encoderValue)
        assertEquals(listOf(256_000, 2048, false, 1105), listOf(encoder.bitrateBps, encoder.applicationType, encoder.enableDtx, encoder.maxBandwidth))
    }

    @Test fun unknownBandwidthIsKept() = assertEquals(null, MediaQualityHook.encoderValue("maxBandwidth", 20_000))

    @Test fun olderRecorderGetsTheSameOptions() {
        val config = OldConfig()
        MediaQualityHook.change(config) { name, old ->
            MediaQualityHook.encoderValue(MediaQualityHook.shortName(name), old) ?: MediaQualityHook.recorderValue(name, old, 9)
        }
        assertEquals(256_000L, config.opusEncoderBitrateBps)
        assertEquals(1105L, config.opusEncoderMaxBandwidthHz)
        assertEquals(0L, config.opusRecorderNsMode)
        assertFalse(config.opusRecorderDenoiserEnabled)
        assertEquals(0.5f, config.opusRecorderDenoiserIntensity)
    }

    @Test fun thumbnailsStaySmall() {
        assertTrue(MediaQualityHook.isPreview(mapOf("IS_PREVIEW" to true), 2048.0, 2048.0))
        assertTrue(MediaQualityHook.isPreview(null, 320.0, 240.0))
        assertFalse(MediaQualityHook.isPreview(mapOf("IS_PREVIEW" to false), 2048.0, 1536.0))
    }

    @Test fun heicIsNotAVideo() {
        assertTrue(OriginalMedia.isIsoPicture("\u0000\u0000\u0000\u0018ftypheic".toByteArray(Charsets.ISO_8859_1)))
        assertFalse(OriginalMedia.isIsoPicture("\u0000\u0000\u0000\u0018ftypisom".toByteArray(Charsets.ISO_8859_1)))
    }

    private fun box(type: String, body: ByteArray): ByteArray = ByteArrayOutputStream().also {
        DataOutputStream(it).run { writeInt(body.size + 8); writeBytes(type); write(body) }
    }.toByteArray()

    private fun blanked(bytes: ByteArray): Pair<Boolean, String> {
        val file = folder.newFile().apply { writeBytes(bytes) }
        val changed = RandomAccessFile(file, "rw").use(OriginalMedia::blankVideoLocation)
        assertEquals(bytes.size.toLong(), file.length())
        return changed to file.readBytes().toString(Charsets.ISO_8859_1)
    }

    @Test fun videoLocationIsZeroedOnlyInTheHeader() {
        val place = "+48.8584+002.2945/"
        val apple = "-33.8568+151.2153+010.000/"
        val (changed, text) = blanked(
            box("ftyp", "isom".toByteArray()) + box("mdat", place.toByteArray()) +
                box("moov", box("udta", (place + "x" + apple).toByteArray())),
        )
        assertTrue(changed)
        assertTrue(text.contains("+00.0000+000.0000/x-00.0000+000.0000+000.000/"))
        assertTrue("sound and picture data is untouched", text.contains(place))
    }

    @Test fun onlyTheGivenBytesAreZeroed() {
        val file = folder.newFile().apply { writeBytes(ByteArray(10) { 1 }) }
        RandomAccessFile(file, "rw").use { OriginalMedia.zero(it, 4, 3) }
        assertEquals(listOf<Byte>(1, 1, 1, 1, 0, 0, 0, 1, 1, 1), file.readBytes().toList())
    }

    @Test fun videoWithoutLocationIsUnchanged() {
        val bytes = box("ftyp", "isom".toByteArray()) + box("moov", ByteArray(64)) + box("mdat", ByteArray(10))
        assertEquals(false to bytes.toString(Charsets.ISO_8859_1), blanked(bytes))
    }
}
