package io.github.loukious.messengerplus.hooks

import io.github.loukious.messengerplus.hooks.MediaSaver.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsHookTest {
    private fun bytes(vararg parts: Any) = parts.flatMap {
        if (it is String) it.toByteArray().toList() else listOf((it as Int).toByte())
    }.toByteArray()

    @Test fun recognisesFilesByContent() {
        val mp4 = bytes(0, 0, 0, 32, "ftypisom")
        assertEquals(Kind.MP4, MediaSaver.kindOf(mp4, audio = false))
        assertEquals(Kind.M4A, MediaSaver.kindOf(mp4, audio = true))
        assertEquals(Kind.JPEG, MediaSaver.kindOf(bytes(0xff, 0xd8, 0xff, 0xe0), audio = false))
        assertEquals(Kind.WEBP, MediaSaver.kindOf(bytes("RIFF", 1, 2, 3, 4, "WEBP"), audio = false))
        assertEquals(Kind.OGG, MediaSaver.kindOf(bytes("OggS"), audio = true))
        assertEquals(Kind.AAC, MediaSaver.kindOf(bytes(0xff, 0xf1), audio = true))
        assertEquals(Kind.MP3, MediaSaver.kindOf(bytes(0xff, 0xfb), audio = true))
        assertNull(MediaSaver.kindOf(bytes("<html>"), audio = false))
        assertNull(MediaSaver.kindOf(ByteArray(0), audio = false))
    }

    @Test fun prefersTheVideoOverItsPreview() = assertEquals(
        listOf("https://a/v.mp4?x=1", "https://a/p.jpg?f=.mp4"),
        DownloadsHook.bestFirst(listOf("https://a/p.jpg?f=.mp4", "12345", "https://a/v.mp4?x=1", "https://a/v.mp4?x=1")),
    )

    @Suppress("unused") private enum class Content { PHOTO, VIDEO }
    @Suppress("unused") private class Card(private val content: Content)

    @Test fun videosAreRecognisedByTypeOrAddress() {
        assertTrue(DownloadsHook.isVideo(Card(Content.VIDEO), emptyList()))
        assertTrue(DownloadsHook.isVideo(Card(Content.PHOTO), listOf("https://a/v.mp4?x=1")))
        assertFalse(DownloadsHook.isVideo(Card(Content.PHOTO), listOf("https://a/p.jpg?f=.mp4")))
    }

    @Test fun menuOffersOnlyWhatTheStoryHas() {
        val video = StoryMenuDialog.choices(video = true, hasLink = true).map { it.title }
        assertEquals(listOf("Save video", "Save as image", "Save audio", "Copy link", "Open in browser", "Open in another app"), video)
        assertEquals(listOf("Save photo"), StoryMenuDialog.choices(video = false, hasLink = false).map { it.title })
    }

    @Suppress("unused") private enum class Kinds { ONE_TO_ONE, ADVANCED_CRYPTO_GROUP }
    @Suppress("unused") private class Key(private val kind: Kinds)

    @Test fun onlyEncryptedChatsAreReadSilently() {
        assertTrue(PrivacyHook.isEncrypted(Key(Kinds.ADVANCED_CRYPTO_GROUP)))
        assertFalse(PrivacyHook.isEncrypted(Key(Kinds.ONE_TO_ONE)))
        assertFalse(PrivacyHook.isEncrypted(null))
    }
}
