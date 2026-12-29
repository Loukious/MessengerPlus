package io.github.loukious.messengerplus.core

import android.os.Handler
import android.os.Looper
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Finds the real address behind a `facebook.com/share/...` link. Its code is
 * made for whoever shared it, and only Facebook knows where it leads. It is
 * asked without your login, so it doesn't learn who wants to know.
 */
internal object ShareLinks {
    private const val TAG = "MPlus.Links"
    private const val TIMEOUT_MS = 1_500

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newCachedThreadPool { Thread(it, "MPlus-links").apply { isDaemon = true } }
    private val known = ConcurrentHashMap<String, String>()

    /** The real address, if it was found before. */
    fun known(url: String): String? = known[url]

    /**
     * Looks up [urls] and calls [done] on the main thread, after [limitMs] at
     * the latest. What was found by then is in [known].
     */
    fun find(urls: Collection<String>, limitMs: Long = 10_000, done: () -> Unit) {
        val called = AtomicBoolean()
        val finish = Runnable { if (called.compareAndSet(false, true)) done() }
        main.postDelayed(finish, limitMs)
        worker.execute {
            for (url in urls) if (known[url] == null) {
                runCatching { ask(url) }
                    .onSuccess { target ->
                        if (target != null) known[url] = target
                        L.i(TAG, if (target != null) "found the address behind a share link" else "a share link leads nowhere usable")
                    }
                    .onFailure { L.w(TAG, "share link not looked up: ${it.javaClass.simpleName}") }
            }
            main.removeCallbacks(finish)
            main.post(finish)
        }
    }

    private fun ask(url: String): String? {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "HEAD"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            // Facebook only redirects clients that don't claim to be a phone's browser.
            connection.setRequestProperty("User-Agent", "LinkResolver/1.0")
            if (connection.responseCode !in 300..399) return null
            return connection.getHeaderField("Location")?.let(LinkCleaner::shareTarget)
        } finally {
            connection.disconnect()
        }
    }
}
