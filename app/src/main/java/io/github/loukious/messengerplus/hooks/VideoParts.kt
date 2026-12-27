package io.github.loukious.messengerplus.hooks

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/** Takes the picture or the sound out of a downloaded video. */
internal object VideoParts {
    /** From the middle of the clip: both ends may fade. */
    fun writePicture(video: File, jpeg: File) {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(video.path)
            val length = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            val frame = checkNotNull(
                reader.getFrameAtTime(length * 500, MediaMetadataRetriever.OPTION_CLOSEST) ?: reader.frameAtTime,
            ) { "no picture" }
            jpeg.outputStream().use { check(frame.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "picture not encoded" } }
        } finally {
            reader.release()
        }
    }

    /** Copies the sound as it is, without encoding it again. False when the video has none. */
    fun writeSound(video: File, m4a: File): Boolean {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(video.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: return false
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val muxer = MediaMuxer(m4a.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val target = muxer.addTrack(format)
                muxer.start()
                val largest = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
                val buffer = ByteBuffer.allocate(maxOf(largest, 256 * 1024))
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    info.set(0, size, extractor.sampleTime, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    muxer.writeSampleData(target, buffer, info)
                    extractor.advance()
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
            return true
        } finally {
            extractor.release()
        }
    }
}
