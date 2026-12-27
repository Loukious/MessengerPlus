package io.github.loukious.messengerplus.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TabsHookTest {
    enum class Tab { INBOX, PEOPLE, MONTAGE, JEWEL, MORE }

    class Configuration(@JvmField val tabs: List<Tab>, @JvmField val dropped: List<Tab>)

    @Test fun removesOnlyHiddenTabsAndKeepsTheOrder() {
        val configuration = Configuration(listOf(Tab.INBOX, Tab.PEOPLE, Tab.JEWEL, Tab.MORE), listOf(Tab.PEOPLE))
        TabsHook.changeTabs(configuration, setOf("PEOPLE", "MONTAGE"))
        assertEquals(listOf(Tab.INBOX, Tab.JEWEL, Tab.MORE), configuration.tabs)
        assertEquals("not the tab list", listOf(Tab.PEOPLE), configuration.dropped)
    }

    @Test fun chatsCanNeverBeHidden() =
        assertEquals(listOf(Tab.INBOX), TabsHook.visibleTabs(listOf(Tab.INBOX, Tab.PEOPLE), setOf("INBOX", "PEOPLE", "MONTAGE")))

    @Test fun storiesIsAddedInItsUsualPlace() {
        assertEquals(
            listOf(Tab.INBOX, Tab.PEOPLE, Tab.MONTAGE, Tab.JEWEL),
            TabsHook.visibleTabs(listOf(Tab.INBOX, Tab.PEOPLE, Tab.JEWEL), emptySet()),
        )
        assertEquals(listOf(Tab.INBOX, Tab.MONTAGE), TabsHook.visibleTabs(listOf(Tab.INBOX, Tab.JEWEL), setOf("JEWEL")))
    }

    @Test fun storiesIsNeverAddedTwice() {
        val tabs = listOf(Tab.INBOX, Tab.MONTAGE, Tab.JEWEL)
        assertEquals(tabs, TabsHook.visibleTabs(tabs, emptySet()))
    }

    @Test fun listsWithoutChatsAreNotTouched() =
        assertNull(TabsHook.visibleTabs(listOf("INBOX", 1), setOf("PEOPLE")))
}
