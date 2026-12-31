package io.github.loukious.messengerplus.hooks

import android.Manifest
import android.app.Application
import android.content.ContentValues
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast
import io.github.loukious.messengerplus.core.L
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** Copies a photo, video or voice message into one folder in the phone's Downloads. */
internal object MediaSaver {
    private const val TAG = "MPlus.Save"
    private const val FOLDER = "Download/MessengerPlus"

    internal enum class Kind(val mime: String, val extension: String) {
        JPEG("image/jpeg", "jpg"), PNG("image/png", "png"), GIF("image/gif", "gif"), WEBP("image/webp", "webp"),
        MP4("video/mp4", "mp4"), M4A("audio/mp4", "m4a"), AAC("audio/aac", "aac"), OGG("audio/ogg", "ogg"),
        MP3("audio/mpeg", "mp3"), WAV("audio/x-wav", "wav"),
    }

    internal enum class Want { ANY, VOICE, VIDEO, PICTURE_OF_VIDEO, SOUND_OF_VIDEO }

    private class NoSound : Exception()

    /** [resolve] runs off the main thread and returns what to copy, best first. */
    fun save(name: String, want: Want, resolve: () -> List<Uri>) {
        val app = RestartPrompt.app ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            app.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) return toast(app, "Allow Messenger to use your storage first")
        toast(app, "Saving…")
        thread(name = "mplus-save") {
            val saved = runCatching {
                val sources = resolve()
                check(sources.isNotEmpty()) { "nothing to save" }
                var failure: Throwable? = null
                sources.firstNotNullOfOrNull { source ->
                    if (failure is NoSound) null else runCatching { copy(app, source, name, want) }.onFailure { failure = it }.getOrNull()
                } ?: throw checkNotNull(failure)
            }
            // Addresses are private, so only the kind of failure is logged.
            saved.onSuccess { L.i(TAG, "saved $name as ${it.mime}"); toast(app, "Saved to $FOLDER") }
                .onFailure {
                    L.w(TAG, "could not save $name: ${it.javaClass.simpleName}")
                    toast(app, if (it is NoSound) "This $name has no sound" else "Could not save this $name")
                }
        }
    }

    private fun copy(app: Application, source: Uri, name: String, want: Want): Kind =
        open(app, source).buffered().use { input ->
            input.mark(64)
            val head = ByteArray(16)
            var read = 0
            while (read < head.size) {
                val count = input.read(head, read, head.size - read)
                if (count < 0) break
                read += count
            }
            input.reset()
            val kind = checkNotNull(kindOf(head, audio = want == Want.VOICE)) { "not a media file" }
            if (kind == Kind.MP4) return@use copyVideo(app, input, name, want)
            // A video's preview image is listed as well; it isn't what was asked for.
            check(want == Want.ANY || want == Want.VOICE) { "not a video" }
            write(app, input, kind, name)
            kind
        }

    /** Saves a video, or only its picture or sound. */
    private fun copyVideo(app: Application, input: InputStream, name: String, want: Want): Kind {
        val video = File.createTempFile("mplus-", ".mp4", app.cacheDir)
        val part = File.createTempFile("mplus-", ".part", app.cacheDir)
        try {
            video.outputStream().use { input.copyTo(it) }
            val kind = when (want) {
                Want.PICTURE_OF_VIDEO -> Kind.JPEG.also { VideoParts.writePicture(video, part) }
                Want.SOUND_OF_VIDEO -> Kind.M4A.also { if (!VideoParts.writeSound(video, part)) throw NoSound() }
                else -> Kind.MP4
            }
            (if (kind == Kind.MP4) video else part).inputStream().use { write(app, it, kind, name) }
            return kind
        } finally {
            video.delete()
            part.delete()
        }
    }

    internal fun open(app: Application, source: Uri): InputStream = when (source.scheme) {
        "http", "https" -> {
            val connection = URL(source.toString()).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
            connection.inputStream
        }
        "file" -> File(checkNotNull(source.path)).inputStream()
        else -> checkNotNull(app.contentResolver.openInputStream(source))
    }

    private fun write(app: Application, input: InputStream, kind: Kind, name: String) {
        val time = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "${name.replace(' ', '_')}_$time.${kind.extension}"
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return writeFile(app, input, kind, fileName)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, kind.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = app.contentResolver
        val target = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)) { "no storage" }
        try {
            checkNotNull(resolver.openOutputStream(target)).use { input.copyTo(it) }
            resolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Throwable) {
            resolver.delete(target, null, null)
            throw e
        }
    }

    /** Before Android 10, apps write to the shared folders themselves. */
    @Suppress("DEPRECATION")
    private fun writeFile(app: Application, input: InputStream, kind: Kind, fileName: String) {
        val target = File(Environment.getExternalStorageDirectory(), "$FOLDER/$fileName")
        target.parentFile?.mkdirs()
        try {
            target.outputStream().use { input.copyTo(it) }
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
        MediaScannerConnection.scanFile(app, arrayOf(target.path), arrayOf(kind.mime), null)
    }

    /** From the file's first bytes: addresses and server types are often generic. */
    internal fun kindOf(head: ByteArray, audio: Boolean): Kind? {
        fun has(at: Int, text: String) =
            head.size >= at + text.length && text.indices.all { head[at + it] == text[it].code.toByte() }
        fun byte(at: Int) = if (at < head.size) head[at].toInt() and 0xff else -1
        return when {
            has(4, "ftyp") -> if (audio) Kind.M4A else Kind.MP4
            byte(0) == 0xff && byte(1) == 0xd8 -> Kind.JPEG
            has(1, "PNG") -> Kind.PNG
            has(0, "GIF8") -> Kind.GIF
            has(0, "RIFF") && has(8, "WEBP") -> Kind.WEBP
            has(0, "RIFF") && has(8, "WAVE") -> Kind.WAV
            has(0, "OggS") -> Kind.OGG
            has(0, "ID3") -> Kind.MP3
            byte(0) == 0xff && (byte(1) and 0xf6) == 0xf0 -> Kind.AAC
            byte(0) == 0xff && (byte(1) and 0xe0) == 0xe0 -> Kind.MP3
            else -> null
        }
    }

    fun toast(app: Application, text: String) {
        Handler(Looper.getMainLooper()).post { runCatching { Toast.makeText(app, text, Toast.LENGTH_SHORT).show() } }
    }
}
