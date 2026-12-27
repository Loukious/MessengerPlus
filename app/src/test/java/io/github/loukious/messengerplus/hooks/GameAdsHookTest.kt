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

    @Test fun onlyAdsTheGameOpensItselfAreBlocked() {
        assertTrue(GameAdsHook.isBlockedType("getinterstitialadasync"))
        assertTrue(GameAdsHook.isBlockedType("loadbanneradasync"))
        for (type in listOf("getrewardedvideoasync", "loadadasync", "showadasync", "quit", null)) {
            assertFalse("$type", GameAdsHook.isBlockedType(type))
        }
    }
}
