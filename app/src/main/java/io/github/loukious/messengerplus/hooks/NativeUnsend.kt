package io.github.loukious.messengerplus.hooks

import android.app.Application
import io.github.loukious.messengerplus.core.L
import kotlin.concurrent.thread

/**
 * Keeps messages that others unsend; those the account itself unsends, here or
 * on another device, still disappear. In encrypted chats a patch skips the step
 * that deletes the original (cpp/unsend_patch.h). In regular chats, rules on
 * Messenger's database connections skip the write (cpp/unsend_rules.h).
 */
internal object NativeUnsend {
    private const val TAG = "MPlus.Unsend"
    private const val NOT_LOADED = 1
    private val RESULTS = listOf(
        "installed", "libstartup.so never loaded", "code not found in this version", "code is ambiguous",
        "no memory within reach", "code can't be changed", "needs a 64-bit ARM device",
    )

    /** With an [ownId] of 0 the patch leaves everything to Messenger. */
    private external fun install(ownId: Long): Int
    private external fun kept(): Long

    /** The database id of message [number], counted from 0; only the last 64 are known. */
    private external fun keptPk(number: Long): Long

    private external fun installRules(): Int

    /** Database connections that have the rules. */
    private external fun connections(): Int
    private external fun noted(): Long

    /** `what|message id` of event [number], counted from 0; only the last 64 are known. */
    private external fun note(number: Long): String

    /** Works in the background: Messenger loads the library some time after start. */
    fun start(app: Application) {
        thread(name = "mplus-unsend", isDaemon = true) {
            runCatching {
                System.loadLibrary("mplus")
                var result = install(ownId(app))
                var tries = 0
                while (result == NOT_LOADED && tries++ < 600) {
                    Thread.sleep(100)
                    result = install(ownId(app))
                }
                L.i(TAG, "encrypted chats: ${RESULTS.getOrElse(result) { "error $it" }}")
                val rules = installRules()
                L.i(TAG, "regular chats: ${RESULTS.getOrElse(rules) { "error $it" }}")
                if (result == 0 || rules == 0) report(app)
            }.onFailure { L.w(TAG, "patch failed", it) }
        }
    }

    private fun report(app: Application) {
        var id = 0L
        var seen = 0L
        var seenNotes = 0L
        var connected = 0
        while (true) {
            // The account can change, or its database appear after a login.
            ownId(app).takeIf { it != id }?.let {
                id = it
                install(it)
                UnsentMarks.load(app, it)
                L.i(TAG, if (it == 0L) "own account not known yet; nothing is kept" else "own account known")
            }
            Thread.sleep(1000)
            if (connections() != connected) {
                connected = connections()
                L.i(TAG, "regular chats: rules on $connected connections")
            }
            val now = kept()
            val notes = noted()
            val events = (maxOf(seenNotes, notes - 64) until notes).map(::note)
            val ids = UnsentMarks.add((maxOf(seen, now - 64) until now).map { keptPk(it).toString() } + keptIds(events))
            seen = now
            seenNotes = notes
            describe(events)?.let { L.i(TAG, "regular chats: $it") }
            if (ids.isEmpty()) continue
            L.i(TAG, "unsent messages kept: ${ids.size}")
            if (RestartPrompt.activity != null) {
                MediaSaver.toast(app, if (ids.size == 1) "Someone unsent a message. It was kept" else "${ids.size} unsent messages were kept")
            }
        }
    }

    internal fun keptIds(events: List<String>): List<String> =
        events.filter { it.startsWith("kept|") }.map { it.substringAfter('|') }.distinct()

    /** What happened to each unsent message, in order and without its id. */
    internal fun describe(events: List<String>): String? = events.groupBy({ it.substringAfter('|') }, { it.substringBefore('|') })
        .values.filter { "kept" in it || "lost" in it }.joinToString("; ") { it.joinToString() }.ifEmpty { null }

    /** Messenger names each account's database after its id; the active one was written last. */
    fun ownId(app: Application): Long {
        val names = app.getDatabasePath("x").parentFile?.list().orEmpty()
        return accountIds(names.asList()).maxByOrNull { id ->
            listOf("", "-wal").maxOf { app.getDatabasePath("msys_database_$id$it").lastModified() }
        } ?: 0
    }

    internal fun accountIds(names: List<String>): List<Long> =
        names.mapNotNull { Regex("msys_database_([0-9]{4,19})").matchEntire(it)?.groupValues?.get(1)?.toLongOrNull() }
}
