package io.github.loukious.messengerplus.core

/**
 * Remembers when each chat's chat head was thrown away. The length is asked for
 * each time, so a changed setting applies to running cooldowns too. [save] gets
 * everything that is still needed after Messenger's process ends.
 */
internal class Cooldowns(
    saved: Map<String, Long>,
    private val length: () -> Long,
    private val now: () -> Long = System::currentTimeMillis,
    private val save: (Map<String, Long>) -> Unit,
) {
    private val started = HashMap(saved)

    @Synchronized
    fun start(chats: Collection<String>) {
        if (chats.isEmpty()) return
        val time = now()
        chats.forEach { started[it] = time }
        started.keys.filter { end(it) == 0L }.forEach(started::remove)
        save(HashMap(started))
    }

    @Synchronized
    fun stop(chat: String): Boolean {
        val running = end(chat) != 0L
        if (started.remove(chat) != null) save(HashMap(started))
        return running
    }

    /** When the cooldown of [chat] ends, or 0 when there is none. */
    @Synchronized
    fun end(chat: String): Long {
        val start = started[chat] ?: return 0
        val end = start + length()
        // A start in the future means that the clock was set back.
        return if (now() in start until end) end else 0
    }
}
