package io.github.loukious.messengerplus.hooks

import android.app.Application
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import java.io.RandomAccessFile

/**
 * Prepares untouched copies of photos and videos for sending. Always copies:
 * Messenger treats what the transcoder returns as its own temporary file, and
 * the input can be the user's real file. Nothing is encoded again. The place a
 * file was taken is blanked in the copy, because re-encoding dropped it before.
 */
internal object OriginalMedia {
    /** Larger files are left to Messenger, which shrinks them to what it can send. */
    const val MAX_PHOTO_BYTES = 25_000_000L

    /** Facebook's server refuses more in encrypted chats: 97 MB went through, 110 MB was answered with "413, too large". */
    const val MAX_VIDEO_BYTES = 100_000_000L

    private const val FOLDER = "mplus_send"
    private const val KEEP_MS = 3L * 24 * 60 * 60 * 1000

    /** Copies above this size are deleted sooner. */
    private const val LARGE_BYTES = 50_000_000L
    private const val KEEP_LARGE_MS = 6L * 60 * 60 * 1000
    private const val MAX_MOOV_BYTES = 32L * 1024 * 1024

    class Photo(val file: File, val width: Int, val height: Int, val note: String)
    class Video(val file: File, val width: Int, val height: Int, val bitrate: Long, val seconds: Double, val note: String)

    /** Copies left behind by sends that are long finished. */
    fun deleteOld(app: Application) {
        val now = System.currentTimeMillis()
        folder(app).listFiles().orEmpty()
            .filter { now - it.lastModified() > if (it.length() > LARGE_BYTES) KEEP_LARGE_MS else KEEP_MS }
            .forEach { it.delete() }
    }

    private fun folder(app: Application) = File(app.cacheDir, FOLDER).apply { mkdirs() }

    private fun <T> newFile(app: Application, extension: String, fill: (File) -> T): T {
        val file = File.createTempFile("send", ".$extension", folder(app))
        try {
            return fill(file)
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    fun head(file: File): ByteArray = file.inputStream().use { input ->
        val head = ByteArray(16)
        var size = 0
        while (size < head.size) {
            val read = input.read(head, size, head.size - size)
            if (read < 0) break
            size += read
        }
        head.copyOf(size)
    }

    /** HEIC, HEIF and AVIF: an ISO file like MP4, told apart by its brand. */
    internal fun isIsoPicture(head: ByteArray): Boolean {
        if (head.size < 12) return false
        val text = String(head, 4, 8, Charsets.ISO_8859_1)
        return text.startsWith("ftyp") && text.substring(4) in ISO_PICTURES
    }

    private val ISO_PICTURES = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1", "avif", "avis")

    /** Null when this isn't a photo format known here; Messenger then handles it. */
    fun photo(app: Application, source: File): Photo? {
        val head = head(source)
        val iso = isIsoPicture(head)
        val kind = MediaSaver.kindOf(head, audio = false)
        val extension = when {
            iso && Build.VERSION.SDK_INT >= 28 -> "heic"
            iso -> return null
            kind == MediaSaver.Kind.JPEG || kind == MediaSaver.Kind.PNG || kind == MediaSaver.Kind.WEBP -> kind.extension
            else -> return null
        }
        return newFile(app, extension) { copy ->
            source.copyTo(copy, overwrite = true)
            val located = removeLocation(copy, inPlace = iso || kind == MediaSaver.Kind.JPEG)
            val (width, height) = if (iso) isoSize(copy) else size(copy, kind == MediaSaver.Kind.JPEG)
            check(width > 0 && height > 0) { "unreadable photo" }
            Photo(copy, width, height, extension + if (located) ", location removed" else "")
        }
    }

    /** [converted]: a format that Messenger has to turn into JPEG for regular chats. */
    class RegularPhoto(val photo: Photo, val converted: Boolean)

    /** Null when Messenger should handle it. The caller deletes the file. */
    fun forRegularChat(app: Application, address: Uri): RegularPhoto? = newFile(app, "tmp") { source ->
        try {
            val size = app.contentResolver.openInputStream(address)?.use { input ->
                source.outputStream().use { input.copyTo(it) }
            } ?: 0
            if (size !in 1..MAX_PHOTO_BYTES) return@newFile null
            photo(app, source)?.let { RegularPhoto(it, it.file.extension == "heic") }
        } finally {
            source.delete()
        }
    }

    /** As shown on screen: cameras store sideways pictures with a "turn me" note. */
    private fun size(photo: File, mayBeTurned: Boolean): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(photo.path, options)
        val turned = mayBeTurned && runCatching {
            ExifInterface(photo.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) in 5..8
        }.getOrDefault(false)
        return if (turned) options.outHeight to options.outWidth else options.outWidth to options.outHeight
    }

    @RequiresApi(28)
    private fun isoSize(photo: File): Pair<Int, Int> {
        var size = 0 to 0
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(photo)) { decoder, info, _ ->
            size = info.size.width to info.size.height
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(16)
        }.recycle()
        return size
    }

    /**
     * True if there was a location. Throws rather than sending it along.
     * [inPlace] zeroes only its bytes; PNG and WebP carry checksums or sizes, so
     * there Android rewrites the details around the unchanged picture.
     */
    private fun removeLocation(photo: File, inPlace: Boolean): Boolean {
        val exif = ExifInterface(photo.path)
        val present = GPS_TAGS.filter { exif.getAttribute(it) != null }
        if (present.isEmpty()) return false
        if (inPlace) {
            val ranges = present.map { checkNotNull(exif.getAttributeRange(it)) { "location not found in the file" } }
            RandomAccessFile(photo, "rw").use { file -> ranges.forEach { (at, length) -> zero(file, at, length) } }
        } else {
            present.forEach { exif.setAttribute(it, null) }
            exif.saveAttributes()
        }
        val place = FloatArray(2)
        val readable = ExifInterface(photo.path).getLatLong(place)
        check(!readable || place.all { it.isNaN() || it == 0f }) { "location still there" }
        return true
    }

    internal fun zero(file: RandomAccessFile, at: Long, length: Long) {
        check(at > 0 && length in 1..4096 && at + length <= file.length()) { "implausible location" }
        file.seek(at)
        file.write(ByteArray(length.toInt()))
    }

    private val GPS_TAGS: List<String> = ExifInterface::class.java.fields
        .filter { it.name.startsWith("TAG_GPS_") && it.type == String::class.java }
        .mapNotNull { runCatching { it.get(null) as? String }.getOrNull() }

    /** Null when Messenger should handle this file itself. */
    fun video(app: Application, source: File): Video? {
        val head = head(source)
        // Only MP4 and MOV; Messenger converts anything else.
        if (MediaSaver.kindOf(head, audio = false) != MediaSaver.Kind.MP4 || isIsoPicture(head)) return null
        // Messenger makes an encrypted copy of this copy.
        check(app.cacheDir.usableSpace > source.length() * 3) { "not enough free space" }
        return newFile(app, "mp4") { copy ->
            source.copyTo(copy, overwrite = true)
            val located = RandomAccessFile(copy, "rw").use(::blankVideoLocation)
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(copy.path)
                fun number(key: Int) = reader.extractMetadata(key)?.toLongOrNull() ?: 0
                val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
                val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
                val millis = number(MediaMetadataRetriever.METADATA_KEY_DURATION)
                check(width > 0 && height > 0 && millis > 0) { "unreadable video" }
                val turned = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0L
                Video(
                    copy,
                    if (turned) height else width,
                    if (turned) width else height,
                    number(MediaMetadataRetriever.METADATA_KEY_BITRATE).takeIf { it > 0 } ?: (copy.length() * 8000 / millis),
                    millis / 1000.0,
                    if (located) "location removed" else "",
                )
            } finally {
                reader.release()
            }
        }
    }

    /**
     * Cameras store the place as text such as `+48.8584+002.2945/` in the
     * header box (`moov`), Android and Apple in different spots. Turning its
     * digits into zeros keeps every offset in the file valid.
     */
    internal fun blankVideoLocation(file: RandomAccessFile): Boolean {
        var at = 0L
        while (at + 8 <= file.length()) {
            file.seek(at)
            var size = file.readInt().toLong() and 0xffffffffL
            val type = file.readInt()
            var header = 8L
            if (size == 1L) {
                size = file.readLong()
                header = 16
            } else if (size == 0L) {
                size = file.length() - at
            }
            check(size >= header && at + size <= file.length()) { "damaged video" }
            if (type == MOOV) {
                check(size <= MAX_MOOV_BYTES) { "video header too large" }
                val body = ByteArray((size - header).toInt())
                file.readFully(body)
                val found = LOCATION.findAll(String(body, Charsets.ISO_8859_1)).toList()
                for (match in found) {
                    file.seek(at + header + match.range.first)
                    file.write(match.value.replace(Regex("[0-9]"), "0").toByteArray(Charsets.ISO_8859_1))
                }
                return found.isNotEmpty()
            }
            at += size
        }
        return false
    }

    private const val MOOV = 0x6d6f6f76
    private val LOCATION = Regex("[+-][0-9]{2,6}(\\.[0-9]+)?[+-][0-9]{3,7}(\\.[0-9]+)?([+-][0-9]+(\\.[0-9]+)?)?(CRS[A-Za-z0-9_]+)?/")
}
