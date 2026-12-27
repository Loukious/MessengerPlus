package io.github.loukious.messengerplus.hooks

import io.github.loukious.messengerplus.core.L
import kotlin.concurrent.thread

/**
 * Messenger's native code records and uploads some events without going
 * through Java. The patch (cpp/telemetry_patch.h) makes every
 * function that records believe logging isn't set up, and the three that
 * upload return at once.
 */
internal object NativeTelemetry {
    private const val TAG = "MPlus.Telemetry"
    private const val UPLOADERS = 3
    private const val NOT_LOADED = -1

    /** 16 for each recorder and 1 for each uploader switched off, or a negative error. */
    private external fun install(): Int
    @Volatile private var done = false

    /** Works in the background: Messenger loads the library some time after start. */
    fun start() {
        thread(name = "mplus-telemetry", isDaemon = true) {
            var tries = 0
            while (!tryNow() && tries++ < 3000) Thread.sleep(20)
            if (!done) L.w(TAG, "native: libstartup.so never loaded")
        }
    }

    /** False while the library isn't loaded yet. */
    @Synchronized
    fun tryNow(): Boolean {
        if (done) return true
        runCatching {
            System.loadLibrary("mplus")
            val result = install()
            if (result == NOT_LOADED) return false
            val recorders = result / 16
            val uploaders = result % 16
            when {
                result < 0 -> L.w(TAG, "native: not possible in this version (error ${-result})")
                recorders > 0 && uploaders == UPLOADERS -> L.i(TAG, "native: $recorders recorders and $uploaders uploaders off")
                else -> L.w(TAG, "native: only $recorders recorders and $uploaders uploaders off")
            }
        }.onFailure { L.w(TAG, "native patch failed", it) }
        done = true
        return true
    }
}
