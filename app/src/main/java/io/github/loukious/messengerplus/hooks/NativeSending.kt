package io.github.loukious.messengerplus.hooks

import io.github.loukious.messengerplus.core.L
import kotlin.concurrent.thread

/**
 * In encrypted chats, a file that was sent there in the last days isn't
 * uploaded again. That would also send a compressed copy again instead of the
 * original, so the patch (cpp/reuse_patch.h) makes every send a new one.
 */
internal object NativeSending {
    private const val TAG = "MPlus.Media"
    private const val NOT_LOADED = 1
    private val RESULTS = listOf(
        "off", "libstartup.so never loaded", "code not found in this version", "code is ambiguous",
        "no memory", "code can't be changed", "needs a 64-bit ARM device",
    )

    private external fun installNoReuse(): Int

    /** Works in the background: Messenger loads the library some time after start. */
    fun start() {
        thread(name = "mplus-sending", isDaemon = true) {
            runCatching {
                System.loadLibrary("mplus")
                var result = installNoReuse()
                var tries = 0
                while (result == NOT_LOADED && tries++ < 600) {
                    Thread.sleep(100)
                    result = installNoReuse()
                }
                L.i(TAG, "reuse of earlier uploads: ${RESULTS.getOrElse(result) { "error $it" }}")
            }.onFailure { L.w(TAG, "earlier uploads may be reused", it) }
        }
    }
}
