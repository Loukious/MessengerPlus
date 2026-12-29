package io.github.loukious.messengerplus.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ViewOnceHookTest {
    private enum class State { UNKNOWN, PERMANENT, UNSEEN, SEEN, REPLAYED, EXPIRED }
    private enum class Other { FRESH, VIEWED }

    @Test fun findsTheUnopenedState() = assertEquals(State.UNSEEN, ViewOnceHook.unseenState(State::class.java))

    @Test fun otherTypesHaveNoUnopenedState() {
        assertNull(ViewOnceHook.unseenState(Other::class.java))
        assertNull(ViewOnceHook.unseenState(String::class.java))
    }
}
