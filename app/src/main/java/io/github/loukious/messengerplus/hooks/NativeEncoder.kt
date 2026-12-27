package io.github.loukious.messengerplus.hooks

import io.github.loukious.messengerplus.core.L

/**
 * Messenger's voice recorder always creates its Opus encoder in the mode for
 * phone calls, which filters low frequencies. The patch (cpp/encoder_patch.h)
 * selects the mode for faithful audio instead. Without it, voice messages still
 * get every other improvement.
 */
internal object NativeEncoder {
    private const val TAG = "MPlus.Media"
    private val RESULTS = listOf(
        "installed", "library not loaded", "code not found in this version", "code is ambiguous",
        "no memory", "code can't be changed", "needs a 64-bit ARM device",
    )

    private external fun install(): Int
    private var tried = false

    /** Call while the recorder's library is loaded, before it creates an encoder. */
    @Synchronized
    fun useAudioMode() {
        if (tried) return
        tried = true
        runCatching {
            System.loadLibrary("mplus")
            val result = install()
            L.i(TAG, "encoder audio mode: ${RESULTS.getOrElse(result) { "error $it" }}")
        }.onFailure { L.w(TAG, "encoder audio mode failed", it) }
    }
}
