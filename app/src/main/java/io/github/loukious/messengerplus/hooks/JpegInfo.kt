package io.github.loukious.messengerplus.hooks

import java.io.File
import kotlin.math.roundToInt

/** How a JPEG was compressed, from its header. */
internal object JpegInfo {
    /** The brightness table of the JPEG standard for quality 50, in file order. */
    private val STANDARD = intArrayOf(
        16, 11, 12, 14, 12, 10, 16, 14, 13, 14, 18, 17, 16, 19, 24, 40, 26, 24, 22, 22, 24, 49, 35, 37, 29, 40, 58, 51, 61, 60, 57, 51,
        56, 55, 64, 72, 92, 78, 64, 68, 87, 69, 55, 56, 80, 109, 81, 87, 95, 98, 103, 104, 103, 62, 77, 113, 121, 112, 100, 120, 92, 101, 103, 99,
    )

    fun read(file: File): List<Pair<String, String>> =
        parse(file.inputStream().use { input -> ByteArray(1024 * 1024).let { it.copyOf(maxOf(0, input.read(it))) } })

    internal fun parse(bytes: ByteArray): List<Pair<String, String>> {
        fun byte(at: Int) = bytes[at].toInt() and 0xff
        fun short(at: Int) = byte(at) shl 8 or byte(at + 1)
        if (bytes.size < 4 || short(0) != 0xffd8) return emptyList()
        var quality: Int? = null
        var encoding: String? = null
        var color: String? = null
        var at = 2
        while (at + 4 <= bytes.size && byte(at) == 0xff) {
            val marker = byte(at + 1)
            val end = at + 2 + short(at + 2)
            if (marker == 0xda || end > bytes.size) break
            val body = at + 4
            when {
                // The first table is number 0, 8 bits per value.
                marker == 0xdb && quality == null && byte(body) == 0 && end - body >= 65 ->
                    quality = quality(IntArray(64) { byte(body + 1 + it) })
                marker in 0xc0..0xc2 && end - body >= 6 -> {
                    encoding = if (marker == 0xc2) "progressive" else "baseline"
                    val parts = byte(body + 5)
                    color = when {
                        parts == 1 -> "black and white"
                        parts != 3 || end - body < 15 -> null
                        else -> when (byte(body + 7)) {
                            0x11 -> "full (4:4:4)"
                            0x21 -> "half (4:2:2)"
                            0x22 -> "quarter (4:2:0)"
                            else -> null
                        }
                    }
                }
            }
            at = end
        }
        return listOf("JPEG quality" to quality?.let { "about $it of 100" }, "JPEG encoding" to encoding, "Color detail" to color)
            .mapNotNull { (name, value) -> value?.let { name to it } }
    }

    /** The usual scale is a percentage of the standard table; cameras with tables of their own get the nearest match. */
    internal fun quality(table: IntArray): Int {
        val scale = table.indices.sumOf { table[it] * 100.0 / STANDARD[it] } / table.size
        return (if (scale <= 100) (200 - scale) / 2 else 5000 / scale).roundToInt().coerceIn(1, 100)
    }
}
