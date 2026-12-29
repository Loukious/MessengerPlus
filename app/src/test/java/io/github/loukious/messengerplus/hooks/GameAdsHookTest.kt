package io.github.loukious.messengerplus.hooks

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("UNUSED_PARAMETER")
class GameAdsHookTest {
    class Delegate {
        fun request(message: JSONObject) {}
        fun reject(message: String, code: String, request: JSONObject) {}
        fun other(a: String, b: String) {}
    }

    class Ambiguous {
        fun one(a: String, b: String, c: JSONObject) {}
        fun two(a: String, b: String, c: JSONObject) {}
    }

    @Test fun findsTheRejectMethodByShape() =
        assertEquals("reject", GameAdsHook.rejectMethod(Delegate::class.java)?.name)

    @Test fun refusesToGuessBetweenTwoCandidates() =
        assertNull(GameAdsHook.rejectMethod(Ambiguous::class.java))

    class Page {
        val answers = mutableListOf<Pair<String, Any>>()
        fun resolve(promise: String, value: Any) { answers += promise to value }
        fun reject(promise: String, message: String, code: String) {}
    }

    @Suppress("unused")
    class PageDelegate(private val context: Any, private val page: Page, private val samePage: Page)

    class TwoPages {
        class Other { fun resolve(promise: String, value: Any) {}; fun reject(a: String, b: String, c: String) {} }
        @Suppress("unused") private val page = Page()
        @Suppress("unused") private val other = Other()
    }

    @Test fun answersThroughTheDelegateOrItsPage() {
        val own = Page()
        GameAdsHook.answerOf(Page::class.java)!!.send(own, "1", JSONObject())
        assertEquals("1", own.answers.single().first)
        val held = Page()
        GameAdsHook.answerOf(PageDelegate::class.java)!!.send(PageDelegate(Any(), held, held), "2", JSONObject())
        assertEquals("2", held.answers.single().first)
        assertNull(GameAdsHook.answerOf(TwoPages::class.java))
        assertNull(GameAdsHook.answerOf(Delegate::class.java))
    }

    @Test fun ourRewardVideoIsFollowedToTheReward() {
        val got = GameAdsHook.rewardAnswer("getrewardedvideoasync", JSONObject().put("placementID", "p"))!!
        assertEquals("p", got.getString("placementID"))
        val ad = JSONObject().put("adInstanceID", got.getString("adInstanceID"))
        assertFalse(GameAdsHook.rewardAnswer("loadadasync", ad)!!.has("completed"))
        assertTrue(GameAdsHook.rewardAnswer("showadasync", ad)!!.getBoolean("completed"))
    }

    @Test fun otherAdsAreLeftAlone() {
        val real = JSONObject().put("adInstanceID", "123")
        assertNull(GameAdsHook.rewardAnswer("loadadasync", real))
        assertNull(GameAdsHook.rewardAnswer("showadasync", real))
        assertNull(GameAdsHook.rewardAnswer("getinterstitialadasync", real))
        assertNull(GameAdsHook.rewardAnswer("showadasync", null))
    }

    @Test fun onlyAdsTheGameOpensItselfAreBlocked() {
        assertTrue(GameAdsHook.isBlockedType("getinterstitialadasync"))
        assertTrue(GameAdsHook.isBlockedType("loadbanneradasync"))
        for (type in listOf("getrewardedvideoasync", "loadadasync", "showadasync", "quit", null)) {
            assertFalse("$type", GameAdsHook.isBlockedType(type))
        }
    }
}
