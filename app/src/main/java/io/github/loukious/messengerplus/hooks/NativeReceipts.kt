package io.github.loukious.messengerplus.hooks

import io.github.loukious.messengerplus.core.L
import kotlin.concurrent.thread

/**
 * Marks encrypted chats as read with `read-self`, the type Messenger itself uses
 * in chats whose read receipts are off. It reaches the account's own devices only.
 * The patch is in cpp/receipt_patch.h, for libstartup.so.
 *
 * Delivery receipts can't be held back the same way: the server waits for them.
 * After about ten unconfirmed messages it stops sending new ones.
 */
internal object NativeReceipts {
    private const val TAG = "MPlus.Privacy"
    private const val NOT_LOADED = 1
    private val RESULTS = listOf(
        "installed", "libstartup.so never loaded", "code not found in this version", "code is ambiguous",
        "no memory within reach", "code can't be changed", "needs a 64-bit ARM device",
    )

    private external fun installReadSelf(): Int

    /** True once reads in encrypted chats can no longer show up as "seen". */
    @Volatile var readsAreSilent = false
        private set

    /** Works in the background: Messenger loads the library some time after start. */
    fun start() {
        thread(name = "mplus-receipts", isDaemon = true) {
            runCatching {
                System.loadLibrary("mplus")
                readsAreSilent = apply("read patch", ::installReadSelf)
            }.onFailure { L.w(TAG, "native patch failed", it) }
        }
    }

    private fun apply(name: String, patch: () -> Int): Boolean {
        var result = patch()
        var tries = 0
        while (result == NOT_LOADED && tries++ < 600) {
            Thread.sleep(100)
            result = patch()
        }
        L.i(TAG, "$name: ${RESULTS.getOrElse(result) { "error $it" }}")
        return result == 0
    }
}
