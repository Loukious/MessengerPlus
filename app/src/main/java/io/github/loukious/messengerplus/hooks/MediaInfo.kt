package io.github.loukious.messengerplus.hooks

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import io.github.loukious.messengerplus.core.L
import java.io.File
import java.lang.reflect.Method
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** Shows what a photo, video or voice message really contains, read from the file itself. */
internal object MediaInfo {
    private const val TAG = "MPlus.Info"
    /** Longer videos are looked at without downloading all of them. */
    private const val MAX_DOWNLOAD = 40_000_000L
    private const val TIMEOUT_SECONDS = 90L

    /** Messenger's own copy(context, address, file), for addresses only it understands. */
    @Volatile var copyToFile: Method? = null

    /** [size] ranks several copies of the same media: the largest one is shown. */
    internal class Details(val lines: List<Pair<String, String>>, val size: Long, val summary: String = "")

    /**
     * [resolve] runs off the main thread and returns every known copy. [notes] is
     * what Messenger itself knows about the message.
     */
    fun show(activity: Activity, title: String, notes: List<Pair<String, String>> = emptyList(), resolve: () -> List<Uri>) {
        val app = activity.application
        MediaSaver.toast(app, "Reading…")
        thread(name = "mplus-info") {
            val result = runCatching {
                val copies = resolve().distinct().take(8)
                // Addresses are private; their kinds are enough to look into problems.
                L.i(TAG, "$title: ${copies.size} copies (${copies.map { it.scheme }.distinct().joinToString()})")
                val read = copies.mapNotNull { copy ->
                    runCatching { read(app, copy) }
                        .onFailure { L.w(TAG, "a ${copy.scheme} copy can't be read: ${it.javaClass.simpleName}") }.getOrNull()
                }.sortedByDescending { it.size }
                read.firstOrNull()?.let { best ->
                    val others = read.drop(1).map { it.summary }.filter { it.isNotEmpty() && it != best.summary }.distinct()
                    Details(best.lines + notes + others.map { "Smaller copy" to it }, best.size)
                }
            }.onFailure { L.w(TAG, "no details: ${it.javaClass.simpleName}") }.getOrNull()
            activity.runOnUiThread {
                when {
                    result == null -> MediaSaver.toast(app, "Can't read this file. Try again when it has loaded")
                    activity.isFinishing || activity.isDestroyed -> Unit
                    else -> runCatching { dialog(activity, title, result) }.onFailure { L.w(TAG, "dialog failed", it) }
                }
            }
        }
    }

    private fun dialog(activity: Activity, title: String, details: Details) {
        val text = details.lines.joinToString("\n") { (name, value) -> "$name: $value" }
        val dialog = Dialogs.builder(activity)
            .setTitle(title)
            .setMessage(text)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy") { _, _ ->
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText(title, text))
            }
            .create()
        Dialogs.show(activity, dialog)
    }

    private fun read(app: Application, copy: Uri): Details {
        if (copy.scheme == "file") return read(File(checkNotNull(copy.path)))
        if (copy.scheme == "http" || copy.scheme == "https") remoteVideo(copy)?.let { return it }
        val file = File.createTempFile("mplus-", ".info", app.cacheDir)
        try {
            val ownCopy = copyToFile
            if (copy.scheme == "msys") {
                // It waits for the file without a limit of its own.
                val task = FutureTask { checkNotNull(ownCopy) { "no reader" }.invoke(null, app, copy, file) }
                thread(name = "mplus-copy", isDaemon = true) { task.run() }
                task.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } else {
                MediaSaver.open(app, copy).use { input -> file.outputStream().use(input::copyTo) }
            }
            check(file.length() > 0) { "empty" }
            return read(file)
        } finally {
            file.delete()
        }
    }

    /** For long videos only, otherwise null. Reads the parts it needs, not the whole file. */
    private fun remoteVideo(address: Uri): Details? {
        val connection = URL(address.toString()).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        val length = try {
            check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
            if (connection.contentType?.startsWith("video/") != true) return null
            connection.contentLengthLong
        } finally {
            connection.disconnect()
        }
        if (length in 1..MAX_DOWNLOAD) return null
        return playable(length, emptyList()) { extractor, reader ->
            extractor.setDataSource(address.toString(), emptyMap())
            reader.setDataSource(address.toString(), emptyMap())
        }
    }

    private fun read(file: File): Details {
        val head = OriginalMedia.head(file)
        val kind = MediaSaver.kindOf(head, audio = false)
        val picture = OriginalMedia.isIsoPicture(head) || kind in PICTURES
        if (picture) return picture(file)
        val tags = runCatching { VideoTags.read(file) }.getOrDefault(emptyList())
        return playable(file.length(), tags) { extractor, reader ->
            extractor.setDataSource(file.path)
            reader.setDataSource(file.path)
        }
    }

    private val PICTURES = setOf(MediaSaver.Kind.JPEG, MediaSaver.Kind.PNG, MediaSaver.Kind.GIF, MediaSaver.Kind.WEBP)

    private fun picture(file: File): Details {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        check(options.outWidth > 0) { "unreadable picture" }
        val exif = runCatching { ExifInterface(file.path) }.getOrNull()
        val turned = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) in 5..8
        val width = if (turned) options.outHeight else options.outWidth
        val height = if (turned) options.outWidth else options.outHeight
        val lines = listOf(
            "Type" to (options.outMimeType?.substringAfter('/')?.uppercase(Locale.ROOT) ?: "Photo"),
            "Resolution" to resolution(width, height) + " (%.1f MP)".format(Locale.US, width * height.toDouble() / 1_000_000),
            "Shape" to shape(width, height),
            "File size" to size(file.length()),
            "Color space" to if (Build.VERSION.SDK_INT >= 26) options.outColorSpace?.name else null,
        )
        val camera = exif?.let(::exifLines).orEmpty()
        val jpeg = runCatching { JpegInfo.read(file) }.getOrDefault(emptyList())
        return Details(
            present(lines) + jpeg + camera, file.length(),
            summary = "${resolution(width, height)}, ${size(file.length())}",
        )
    }

    /** Everything the camera wrote, the interesting part first. */
    private fun exifLines(exif: ExifInterface): List<Pair<String, String>> {
        fun tag(name: String) = exif.getAttribute(name)?.let(::readable)
        fun number(name: String) = exif.getAttributeDouble(name, 0.0).takeIf { it > 0 }
        val place = FloatArray(2)
        val first = listOf(
            "Camera" to listOfNotNull(tag(ExifInterface.TAG_MAKE), tag(ExifInterface.TAG_MODEL)).distinct().joinToString(" ").ifEmpty { null },
            "Taken" to (tag(ExifInterface.TAG_DATETIME_ORIGINAL) ?: tag(ExifInterface.TAG_DATETIME))?.let(::date),
            "Aperture" to number(ExifInterface.TAG_F_NUMBER)?.let { "f/" + decimal(it) },
            "Exposure" to number(ExifInterface.TAG_EXPOSURE_TIME)?.let(::exposure),
            "ISO" to tag(ExifInterface.TAG_ISO_SPEED_RATINGS),
            "Focal length" to number(ExifInterface.TAG_FOCAL_LENGTH)?.let { "${decimal(it)} mm" },
            "Flash" to exif.getAttributeInt(ExifInterface.TAG_FLASH, -1).takeIf { it >= 0 }?.let { if (it and 1 == 1) "fired" else "off" },
            "Location" to runCatching {
                if (exif.getLatLong(place) && place.none { it.isNaN() } && place.any { it != 0f })
                    "%.5f, %.5f".format(Locale.US, place[0], place[1]) else null
            }.getOrNull(),
        )
        val rest = ExifInterface::class.java.fields
            .filter { it.name.startsWith("TAG_") && it.type == String::class.java }
            .mapNotNull { runCatching { it.get(null) as? String }.getOrNull() }.distinct()
            .filter { it !in SHOWN_ABOVE }.sorted()
            .map { name -> label(name) to tag(name)?.let(::fraction) }
        val shown = present(first)
        // Every picture has a size; without anything else no camera wrote here.
        val more = present(rest)
        return if (shown.isEmpty() && more.all { it.first in ALWAYS_THERE }) emptyList() else shown + more
    }

    private val SHOWN_ABOVE = setOf(
        "Make", "Model", "DateTime", "DateTimeOriginal", "FNumber", "ExposureTime", "ISOSpeedRatings", "PhotographicSensitivity",
        "FocalLength", "Flash", "GPSLatitude", "GPSLatitudeRef", "GPSLongitude", "GPSLongitudeRef", "GPSVersionID",
        // Positions inside the file and raw data.
        "JPEGInterchangeFormat", "JPEGInterchangeFormatLength", "StripOffsets", "StripByteCounts", "RowsPerStrip", "MakerNote",
        "Xmp", "ThumbnailImageLength", "ThumbnailImageWidth", "ThumbnailOrientation", "ThumbnailImage", "PreviewImageStart", "PreviewImageLength",
    )
    private val ALWAYS_THERE = setOf("Image length", "Image width", "Orientation", "Light source")

    /** `LensModel` becomes `Lens model`. */
    internal fun label(name: String): String = name.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), " ").split(' ')
        .mapIndexed { at, word -> if (at == 0 || word.length > 1 && word.all { it.isUpperCase() || it.isDigit() }) word else word.lowercase(Locale.ROOT) }
        .joinToString(" ")

    /** Null for binary data, which some cameras put into text fields. */
    internal fun readable(text: String): String? = text.trim { it <= ' ' }
        .takeIf { it.isNotEmpty() && it.length <= 200 && it.none { char -> char < ' ' || char == '\uFFFD' } }

    /** `28/10` becomes `2.8`; lists and other text stay. */
    internal fun fraction(text: String): String? {
        val (over, under) = Regex("(-?[0-9]+)/([0-9]+)").matchEntire(text)?.destructured ?: return text
        return if (under.toLong() == 0L) null else decimal(over.toDouble() / under.toDouble())
    }

    private fun decimal(value: Double) = "%.3f".format(Locale.US, value).trimEnd('0').trimEnd('.')

    /** Videos, and recordings without a picture. */
    private fun playable(length: Long, tags: List<Pair<String, String>>, open: (MediaExtractor, MediaMetadataRetriever) -> Unit): Details {
        val extractor = MediaExtractor()
        val reader = MediaMetadataRetriever()
        try {
            open(extractor, reader)
            val tracks = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            fun MediaFormat.type() = getString(MediaFormat.KEY_MIME).orEmpty()
            val video = tracks.firstOrNull { it.type().startsWith("video/") }
            val audio = tracks.firstOrNull { it.type().startsWith("audio/") }
            check(video != null || audio != null) { "nothing to play" }
            fun tag(key: Int) = reader.extractMetadata(key)?.trim()?.takeIf { it.isNotEmpty() }
            val millis = tag(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            val turned = (tag(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0) % 180 != 0
            val width = tag(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = tag(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val lines = listOf(
                "Type" to tag(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)?.substringAfter('/')?.uppercase(Locale.ROOT),
                "Resolution" to if (width > 0) (if (turned) resolution(height, width) else resolution(width, height)) else null,
                "File size" to if (length > 0) size(length) else null,
                "Length" to if (millis > 0) duration(millis) else null,
                "Bitrate" to if (length > 0 && millis > 0) "${length * 8 / millis} kbps" else null,
                "Video" to video?.let { codec(it.type()) },
                "Frame rate" to video?.number(MediaFormat.KEY_FRAME_RATE)?.let { "$it fps" },
                "HDR" to video?.number(MediaFormat.KEY_COLOR_TRANSFER)?.let {
                    when (it) {
                        MediaFormat.COLOR_TRANSFER_HLG -> "HLG"
                        MediaFormat.COLOR_TRANSFER_ST2084 -> "HDR10"
                        else -> null
                    }
                },
                "Audio" to if (audio == null) "none" else listOfNotNull(
                    codec(audio.type()),
                    audio.number(MediaFormat.KEY_SAMPLE_RATE)?.let { "%.1f kHz".format(Locale.US, it / 1000.0) },
                    when (audio.number(MediaFormat.KEY_CHANNEL_COUNT)) { 1 -> "mono"; 2 -> "stereo"; else -> null },
                    if (video != null) audio.number(MediaFormat.KEY_BIT_RATE)?.let { "${it / 1000} kbps" } else null,
                ).joinToString(),
                // Files without a date carry the start of 1904 or 1970.
                "Created" to tag(MediaMetadataRetriever.METADATA_KEY_DATE)?.takeUnless { it.startsWith("19") }?.let(::date),
                "Location" to tag(MediaMetadataRetriever.METADATA_KEY_LOCATION)?.takeIf { text -> text.any { it in '1'..'9' } }?.trimEnd('/'),
            )
            val shown = present(lines)
            val more = tags.map { (name, value) -> name to if (name == "Created") date(value) else value }
                // Only zeros: the place was removed before sending.
                .filter { (name, value) -> shown.none { it.first == name } && (name != "Location" || value.any { it in '1'..'9' }) }
            // A video also lists its preview picture, which must not win.
            return Details(shown + more, if (video != null) Long.MAX_VALUE else length)
        } finally {
            extractor.release()
            reader.release()
        }
    }

    private fun MediaFormat.number(key: String): Int? = if (!containsKey(key)) null
    else runCatching { getInteger(key) }.recoverCatching { getFloat(key).roundToInt() }.getOrNull()

    private fun present(lines: List<Pair<String, String?>>) = lines.mapNotNull { (name, value) -> value?.let { name to it } }

    private fun resolution(width: Int, height: Int) = "$width × $height"

    /** Only for familiar shapes; `683:1024` says nothing. */
    internal fun shape(width: Int, height: Int): String? {
        var a = width
        var b = height
        while (b != 0) a = b.also { b = a % b }
        return "${width / a}:${height / a}".takeIf { maxOf(width, height) / a <= 21 }
    }

    internal fun size(bytes: Long): String = when {
        bytes < 1_000_000 -> "%.1f KB".format(Locale.US, bytes / 1000.0)
        else -> "%.2f MB".format(Locale.US, bytes / 1_000_000.0)
    }

    internal fun duration(millis: Long): String = "%d:%04.1f".format(Locale.US, millis / 60_000, millis % 60_000 / 1000.0)

    internal fun exposure(seconds: Double): String? = when {
        seconds <= 0 -> null
        seconds < 0.3 -> "1/${(1 / seconds).roundToInt()} s"
        else -> "%.1f s".format(Locale.US, seconds)
    }

    /** `2026:12:27 09:10:00` and `20261227T091000.000Z` both become `2026-12-27 09:10`. */
    internal fun date(text: String): String {
        val digits = Regex("[0-9]").findAll(text.substringBefore('.')).joinToString("") { it.value }
        if (digits.length < 12) return text
        fun part(from: Int, length: Int = 2) = digits.substring(from, from + length)
        val utc = if (text.endsWith("Z")) " UTC" else ""
        return "${part(0, 4)}-${part(4)}-${part(6)} ${part(8)}:${part(10)}$utc"
    }

    internal fun codec(mime: String): String = when (val name = mime.substringAfter('/')) {
        "avc" -> "H.264"
        "hevc" -> "H.265 (HEVC)"
        "av01" -> "AV1"
        "x-vnd.on2.vp9" -> "VP9"
        "dolby-vision" -> "Dolby Vision"
        "mp4a-latm" -> "AAC"
        "opus" -> "Opus"
        "mpeg" -> "MP3"
        else -> name
    }
}
