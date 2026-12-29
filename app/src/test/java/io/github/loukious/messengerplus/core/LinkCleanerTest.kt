package io.github.loukious.messengerplus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkCleanerTest {
    private fun check(expected: String, url: String) = assertEquals(expected, LinkCleaner.clean(url))

    @Test fun followsMetasRedirects() {
        val target = "https://example.com/a?x=1&y=a%20b"
        val wrapped = "https%3A%2F%2Fexample.com%2Fa%3Fx%3D1%26y%3Da%2520b%26fbclid%3DIwAR0"
        check(target, "https://l.facebook.com/l.php?u=$wrapped&h=AT0abc&s=1")
        check(target, "https://www.facebook.com/l.php?h=AT0&u=$wrapped")
        check(target, "https://lm.facebook.com/l.php?u=$wrapped")
        check(target, "https://l.messenger.com/l.php?u=$wrapped")
        check(target, "https://l.instagram.com/?u=$wrapped&e=AT0")
        check(target, "https://www.facebook.com/flx/warn/?u=$wrapped")
        check("https://example.com/", "https://l.facebook.com/l.php?u=https%3A%2F%2Fl.facebook.com%2Fl.php%3Fu%3Dhttps%253A%252F%252Fexample.com%252F")
    }

    @Test fun onlyFollowsRealRedirectsToWebPages() {
        for (url in listOf(
            "https://example.com/l.php?u=https%3A%2F%2Fother.com",
            "https://notfacebook.com/l.php?u=https%3A%2F%2Fother.com",
            "https://www.facebook.com/sharer.php?u=https%3A%2F%2Fother.com",
            "https://l.facebook.com/l.php?u=javascript%3Aalert(1)",
            "https://l.facebook.com/l.php?u=intent%3A%2F%2Fx",
            "https://l.facebook.com/l.php?h=1",
            "https://l.facebook.com/l.php?u=%zz",
        )) check(url, url)
    }

    @Test fun removesOnlyTracking() {
        check("https://example.com/?a=1#top", "https://example.com/?a=1&fbclid=IwAR0#top")
        check("https://example.com/", "https://example.com/?fbclid=IwAR0")
        check("https://www.facebook.com/share/p/AbC/", "https://www.facebook.com/share/p/AbC/?mibextid=wwXIfr")
        check(
            "https://www.facebook.com/photo.php?fbid=1&set=a.2",
            "https://www.facebook.com/photo.php?fbid=1&set=a.2&__cft__[0]=AZX&__tn__=EH-R&ref=share",
        )
        check("https://m.facebook.com/story.php?id=2", "https://m.facebook.com/story.php?id=2&__cft__%5B0%5D=AZ&rdid=1")
        check("https://www.instagram.com/reel/x/?img_index=2", "https://www.instagram.com/reel/x/?igsh=abc==&img_index=2")
        check("https://www.threads.com/@a/post/b", "https://www.threads.com/@a/post/b?xmt=AQG&slof=1")
    }

    @Test fun leavesEverythingElse() {
        for (url in listOf(
            "https://example.com/?ref=1&igsh=2&q=%20+|x",
            "https://example.com/page?",
            "https://m.me/shop?ref=order_12",
            "https://www.facebook.com/messages/t/5?ref=order_12",
            "https://example.com/#fbclid=1",
            "fb://profile/1?fbclid=2",
            "https://name@example.com/?fbclid=1",
            "not a link",
        )) check(url, url)
    }

    @Test fun cleansLinksInsideText() {
        assertEquals(
            "Look (https://example.com/a), and https://www.facebook.com/x!\nBye",
            LinkCleaner.cleanText("Look (https://example.com/a?fbclid=1), and https://www.facebook.com/x?mibextid=2!\nBye"),
        )
        assertEquals("no link?fbclid=1", LinkCleaner.cleanText("no link?fbclid=1"))
    }

    @Test fun recognisesShareLinks() {
        for (url in listOf("https://www.facebook.com/share/p/1AbCdEfGhI/", "https://facebook.com/share/v/1AbCdEfGhI", "https://m.facebook.com/share/1AbCdEfGhI/"))
            assertTrue(url, LinkCleaner.isShare(url))
        for (url in listOf("https://www.facebook.com/sharer.php?u=x", "https://www.facebook.com/share/p/", "https://example.com/share/p/1AbCdEfGhI/"))
            assertFalse(url, LinkCleaner.isShare(url))
    }

    @Test fun acceptsOnlyRealPagesBehindShareLinks() {
        assertEquals(
            "https://www.facebook.com/someone/posts/pfbid0abc",
            LinkCleaner.shareTarget("https://www.facebook.com/someone/posts/pfbid0abc?rdid=x&share_url=https%3A%2F%2Fwww.facebook.com%2Fshare%2Fp%2F1%2F"),
        )
        for (url in listOf(
            "https://www.facebook.com/login/?next=x", "https://www.facebook.com/", "https://www.facebook.com/unsupportedbrowser",
            "https://www.facebook.com/share/p/1AbCdEfGhI/", "https://example.com/a", "/relative",
        )) assertEquals(null, LinkCleaner.shareTarget(url))
    }

    @Test fun asksForThePostItself() {
        fun check(expected: String, url: String) = assertEquals(expected, LinkCleaner.openingPost(url))
        check("https://www.facebook.com/a/posts/b?msgr_meta_ai_digest=true", "https://www.facebook.com/a/posts/b")
        check("https://www.facebook.com/share/p/1AbCdEfGhI/?msgr_meta_ai_digest=true", "https://www.facebook.com/share/p/1AbCdEfGhI/")
        check("https://www.facebook.com/story.php?id=1&msgr_meta_ai_digest=true#x", "https://www.facebook.com/story.php?id=1#x")
        val once = LinkCleaner.openingPost("https://www.facebook.com/groups/1/permalink/2/")
        check(once, once)
        for (url in listOf("https://www.facebook.com/share/v/1AbCdEfGhI/", "https://www.facebook.com/someone", "https://example.com/a/posts/b")) check(url, url)
    }

    @Test fun knowsMetasOwnPages() {
        assertTrue(LinkCleaner.isMetas("https://accountscenter.facebook.com/x"))
        assertTrue(LinkCleaner.isMetas("https://WWW.Facebook.com:443/help"))
        assertFalse(LinkCleaner.isMetas("https://facebook.com.example.org/"))
        assertFalse(LinkCleaner.isMetas("https://www.instagram.com/"))
    }
}
