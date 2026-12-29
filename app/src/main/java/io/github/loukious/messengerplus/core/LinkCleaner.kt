package io.github.loukious.messengerplus.core

import java.net.URLDecoder
import java.util.Locale

/**
 * Takes Meta's tracking out of web addresses: the redirect through l.php, and
 * the details added to an address that only say who shared or clicked it.
 * Everything else in the address keeps its exact spelling.
 */
internal object LinkCleaner {
    private class Address(val start: String, val host: String, val path: String, val query: String?, val fragment: String)

    private val ADDRESS = Regex("(https?://([^/?#]*))([^?#]*)(?:\\?([^#]*))?(#.*)?", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val IN_TEXT = Regex("https?://[^\\s<>\"]+", RegexOption.IGNORE_CASE)
    private const val AFTER_ADDRESS = ".,;:!?)]}'"

    private val META = listOf("facebook.com", "fb.com", "messenger.com", "meta.com")
    private val REDIRECTS = setOf("l.instagram.com", "l.threads.net", "l.threads.com", "l.messenger.com", "l.facebook.com", "lm.facebook.com")

    /** Added to links that lead out of Meta's apps. */
    private val EVERYWHERE = setOf("fbclid", "fb_action_ids", "fb_action_types", "fb_source", "fb_ref", "igshid")
    private val FACEBOOK = setOf(
        "mibextid", "rdid", "share_url", "sfnsn", "paipv", "eav", "wtsid", "extid", "ref", "refsrc", "refid", "ref_src", "fref", "hc_ref",
        "hc_location", "acontext", "notif_id", "notif_t", "ref_notif_type", "_rdr", "_rdc",
    )
    private val FACEBOOK_STARTS = listOf("__cft__", "__tn__", "__xts__", "__eep__")
    private val SHARE = Regex("/share/(?:[a-z]/)?[A-Za-z0-9_-]{6,}/?")
    private val NOT_SHARED = setOf("share", "login", "login.php", "checkpoint", "consent", "unsupportedbrowser")
    private val POST = Regex("^/share/(?:p/)?[A-Za-z0-9_-]{6,}/?$|/posts/|/permalink/|^/(?:permalink|story)\\.php$")
    private const val OPENS_POST = "msgr_meta_ai_digest"
    private val INSTAGRAM = setOf("igsh", "ig_rid", "ig_mid")
    private val THREADS = setOf("igsh", "xmt", "slof")

    fun clean(url: String): String {
        val target = unwrap(url)
        val address = parse(target) ?: return target
        val query = address.query ?: return target
        val parts = query.split('&')
        val kept = parts.filterNot { isTracking(address, name(it)) }
        if (kept.size == parts.size) return target
        return address.start + address.path + (if (kept.isEmpty()) "" else kept.joinToString("&", "?")) + address.fragment
    }

    /** An address within a text. */
    class Found(val start: Int, val url: String)

    fun findIn(text: String): List<Found> = IN_TEXT.findAll(text)
        .map { Found(it.range.first, it.value.trimEnd { c -> c in AFTER_ADDRESS }) }.toList()

    /** Changes the addresses within a text. */
    fun cleanText(text: String, change: (String) -> String = ::clean): String {
        val result = StringBuilder(text)
        for (found in findIn(text).asReversed()) result.replace(found.start, found.start + found.url.length, change(found.url))
        return result.toString()
    }

    /** `facebook.com/share/<code>`, where the code belongs to whoever shared it. */
    fun isShare(url: String): Boolean = parse(url)?.let { isWithin(it.host, "facebook.com") && SHARE.matches(it.path) } ?: false

    /** [location] cleaned, or null when a share link didn't lead to a page of its own. */
    fun shareTarget(location: String): String? {
        val target = clean(location)
        val address = parse(target) ?: return null
        val page = address.path.trim('/').substringBefore('/')
        val usable = isWithin(address.host, "facebook.com") && page.isNotEmpty() && page !in NOT_SHARED
        return target.takeIf { usable }
    }

    /**
     * Facebook may put a post on top of your feed instead of opening it. It
     * makes an exception for the posts Messenger's digest links to.
     */
    fun openingPost(url: String): String {
        val address = parse(url) ?: return url
        if (!isWithin(address.host, "facebook.com") || !POST.containsMatchIn(address.path)) return url
        val parts = address.query?.split('&')?.filter { it.isNotEmpty() && name(it) != OPENS_POST }.orEmpty() + "$OPENS_POST=true"
        return address.start + address.path + parts.joinToString("&", "?") + address.fragment
    }

    /** Where a redirect of Meta's leads, or [url] itself. */
    fun unwrap(url: String): String {
        var current = url
        repeat(5) {
            val address = parse(current) ?: return current
            if (!isRedirect(address)) return current
            val target = address.query?.split('&')?.firstOrNull { name(it) == "u" }?.substringAfter('=', "")?.let(::decode)
            if (target == null || parse(target) == null) return current
            current = target
        }
        return current
    }

    /** Pages that may need the login of the app. */
    fun isMetas(url: String): Boolean = parse(url)?.let { address -> META.any { isWithin(address.host, it) } } ?: false

    fun isWeb(url: String): Boolean = parse(url) != null

    private fun isRedirect(address: Address): Boolean {
        val path = address.path.trimEnd('/')
        if (address.host in REDIRECTS) return path.isEmpty() || path == "/l.php"
        return META.any { isWithin(address.host, it) } && (path == "/l.php" || path == "/flx/warn")
    }

    private fun isTracking(address: Address, name: String): Boolean {
        if (name in EVERYWHERE) return true
        val host = address.host
        return when {
            // In links to a chat, `ref` tells a business's bot what you came for.
            isWithin(host, "facebook.com") && !address.path.startsWith("/messages") ->
                name in FACEBOOK || FACEBOOK_STARTS.any(name::startsWith)
            isWithin(host, "fb.watch") || isWithin(host, "messenger.com") -> name == "mibextid"
            isWithin(host, "instagram.com") -> name in INSTAGRAM
            isWithin(host, "threads.net") || isWithin(host, "threads.com") -> name in THREADS
            else -> false
        }
    }

    private fun isWithin(host: String, domain: String) = host == domain || host.endsWith(".$domain")

    private fun name(part: String) = decode(part.substringBefore('='))?.lowercase(Locale.ROOT).orEmpty()

    private fun decode(text: String): String? = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrNull()

    private fun parse(url: String): Address? {
        val (start, authority, path, query, fragment) = (ADDRESS.matchEntire(url) ?: return null).destructured
        val host = authority.substringBefore(':').trimEnd('.').lowercase(Locale.ROOT)
        // A name before an @ is only used to disguise the real address.
        if (host.isEmpty() || '@' in authority) return null
        return Address(start, host, path, if ('?' in url.substringBefore('#')) query else null, fragment)
    }
}
