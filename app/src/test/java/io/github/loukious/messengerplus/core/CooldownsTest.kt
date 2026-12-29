package io.github.loukious.messengerplus.core

import io.github.loukious.messengerplus.ui.minutesText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CooldownsTest {
    private var time = 1_000L
    private var length = 100L
    private var stored = emptyMap<String, Long>()

    private fun cooldowns() = Cooldowns(stored, { length }, { time }) { stored = it }

    @Test fun onlyTheClosedChatCoolsDownAndOnlyForAWhile() {
        val cooldowns = cooldowns()
        cooldowns.start(listOf("a"))
        assertEquals(1_100, cooldowns.end("a"))
        assertEquals(0, cooldowns.end("b"))
        time = 1_099
        assertEquals(1_100, cooldowns.end("a"))
        time = 1_100
        assertEquals(0, cooldowns.end("a"))
    }

    @Test fun closingAgainStartsOver() {
        val cooldowns = cooldowns()
        cooldowns.start(listOf("a"))
        time = 1_050
        cooldowns.start(listOf("a"))
        assertEquals(1_150, cooldowns.end("a"))
    }

    @Test fun survivesARestartOfMessenger() {
        cooldowns().start(listOf("a", "b"))
        assertEquals(1_100, cooldowns().end("b"))
    }

    @Test fun openingTheChatEndsIt() {
        val cooldowns = cooldowns()
        cooldowns.start(listOf("a"))
        assertTrue(cooldowns.stop("a"))
        assertFalse(cooldowns.stop("a"))
        assertEquals(0, cooldowns().end("a"))
    }

    @Test fun aNewLengthAppliesAtOnce() {
        val cooldowns = cooldowns()
        cooldowns.start(listOf("a"))
        time = 1_150
        assertEquals(0, cooldowns.end("a"))
        length = 200
        assertEquals(1_200, cooldowns.end("a"))
    }

    @Test fun aClockSetBackDoesNotExtendIt() {
        val cooldowns = cooldowns()
        cooldowns.start(listOf("a"))
        time = 500
        assertEquals(0, cooldowns.end("a"))
    }

    @Test fun finishedOnesAreNotKept() {
        val cooldowns = cooldowns()
        cooldowns.start(listOf("a"))
        time = 2_000
        cooldowns.start(listOf("b"))
        assertEquals(setOf("b"), stored.keys)
    }

    @Test fun namesTimes() {
        assertEquals("1 minute", minutesText(1))
        assertEquals("1 hour", minutesText(60))
        assertEquals("1 hour 30 minutes", minutesText(90))
        assertEquals("24 hours", minutesText(1440))
    }
}
