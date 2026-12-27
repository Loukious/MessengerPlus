package io.github.loukious.messengerplus.hooks

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Phone details in MP4 and MOV files, such as the camera model. Android and
 * Apple phones store them as named values that Android's own reader ignores.
 */
internal object VideoTags {
    private const val MAX_HEADER = 32L * 1024 * 1024
    private const val TEXT = 1

    private val NAMES = mapOf(
        "manufacturer" to "Make", "make" to "Make", "model" to "Model", "software" to "Software",
        "version" to "Android version", "creationdate" to "Created", "capture.fps" to "Capture frame rate",
        "location.ISO6709" to "Location",
    )

    fun read(file: File): List<Pair<String, String>> = RandomAccessFile(file, "r").use { input ->
        var at = 0L
        while (at + 8 <= input.length()) {
            input.seek(at)
            var size = input.readInt().toLong() and 0xffffffffL
            val type = ByteArray(4).also(input::readFully).toString(Charsets.ISO_8859_1)
            var header = 8L
            if (size == 1L) { size = input.readLong(); header = 16 } else if (size == 0L) size = input.length() - at
            if (size < header || at + size > input.length()) break
            if (type == "moov" && size <= MAX_HEADER) {
                return parse(ByteArray((size - header).toInt()).also(input::readFully))
            }
            at += size
        }
        emptyList()
    }

    /** [moov] is the content of that box. */
    internal fun parse(moov: ByteArray): List<Pair<String, String>> {
        val whole = ByteBuffer.wrap(moov)
        val meta = boxes(whole).firstOrNull { it.first == "meta" }?.second ?: return emptyList()
        // ISO files have four more bytes at the start than QuickTime ones.
        val inside = boxes(meta).ifEmpty { boxes(skip(meta, 4)) }
            .let { found -> if (found.any { it.first == "keys" }) found else boxes(skip(meta, 4)) }
        val keys = inside.firstOrNull { it.first == "keys" }?.second ?: return emptyList()
        val values = inside.firstOrNull { it.first == "ilst" }?.second ?: return emptyList()
        // keys: version, count, then boxes of type "mdta" holding each name.
        val names = boxes(skip(keys, 8)).map { (_, name) -> text(name) }
        return entries(values).mapNotNull { (index, value) ->
            val name = names.getOrNull(index - 1) ?: return@mapNotNull null
            val data = boxes(value).firstOrNull { it.first == "data" }?.second ?: return@mapNotNull null
            if (data.remaining() < 8) return@mapNotNull null
            val kind = data.getInt(data.position())
            val content = skip(data, 8)
            val shown = when {
                kind == TEXT -> MediaInfo.readable(text(content))
                kind == 23 && content.remaining() == 4 -> content.float.toString()
                else -> null
            } ?: return@mapNotNull null
            title(name) to shown
        }.distinct()
    }

    internal fun title(name: String): String {
        val short = name.removePrefix("com.android.").removePrefix("com.apple.quicktime.")
        return NAMES[short] ?: short.replace('.', ' ').replaceFirstChar { it.uppercase() }
    }

    private fun text(bytes: ByteBuffer) = Charsets.UTF_8.decode(bytes.duplicate()).toString()

    private fun skip(bytes: ByteBuffer, count: Int): ByteBuffer =
        bytes.duplicate().apply { position(minOf(limit(), position() + count)) }

    private fun boxes(bytes: ByteBuffer): List<Pair<String, ByteBuffer>> = split(bytes).map { (type, content) ->
        ByteBuffer.allocate(4).putInt(type).array().toString(Charsets.ISO_8859_1) to content
    }

    /** Boxes whose type is a number, counted from one. */
    private fun entries(bytes: ByteBuffer) = split(bytes)

    private fun split(bytes: ByteBuffer): List<Pair<Int, ByteBuffer>> {
        val found = mutableListOf<Pair<Int, ByteBuffer>>()
        var at = bytes.position()
        while (at + 8 <= bytes.limit()) {
            val size = bytes.getInt(at)
            if (size < 8 || size > bytes.limit() - at) break
            found += bytes.getInt(at + 4) to bytes.duplicate().apply { limit(at + size); position(at + 8) }
            at += size
        }
        return found
    }
}
