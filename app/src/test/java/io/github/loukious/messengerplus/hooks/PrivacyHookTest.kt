package io.github.loukious.messengerplus.hooks

import org.junit.Assert.assertEquals
import org.junit.Test

class PrivacyHookTest {
    private enum class AppState { UNKNOWN, FOREGROUND, BACKGROUND }
    private enum class Status { DISABLED, ACTIVE, IDLE, OFFLINE }

    @Test
    fun activeRequestBecomesIdle() {
        val args = PrivacyHook.quietPresence(listOf(AppState.FOREGROUND, null, Status.ACTIVE, 5L, "id"), "IDLE")
        assertEquals(listOf(AppState.BACKGROUND, null, Status.IDLE, 5L, "id"), args.toList())
    }

    @Test
    fun offlineAlsoReplacesIdle() {
        val args = PrivacyHook.quietPresence(listOf(AppState.BACKGROUND, Status.IDLE), "OFFLINE")
        assertEquals(listOf(AppState.BACKGROUND, Status.OFFLINE), args.toList())
    }

    @Test
    fun otherStatesAreKept() {
        val before = listOf(AppState.BACKGROUND, Status.DISABLED, Status.OFFLINE, "ACTIVE")
        assertEquals(before, PrivacyHook.quietPresence(before, "IDLE").toList())
    }

    @Test fun ownAccountComesFromTheDatabaseName() = org.junit.Assert.assertEquals(
        listOf(100012345678901L),
        NativeUnsend.accountIds(listOf("msys_database_100012345678901", "msys_database_100012345678901-wal", "msys_temp_database_file_100012345678901", "reverb_db_1.db")),
    )

    @Test fun marksSurviveBeingSaved() {
        val marks = mapOf("12" to 5L, "7" to 9L)
        org.junit.Assert.assertEquals(marks, UnsentMarks.decode(UnsentMarks.encode(marks)))
        org.junit.Assert.assertEquals(emptyMap<String, Long>(), UnsentMarks.decode("broken, 1:x"))
        val many = (1..1500L).associate { it.toString() to it }
        org.junit.Assert.assertEquals((501..1500L).toSet(), UnsentMarks.decode(UnsentMarks.encode(many)).values.toSet())
    }

    @Test fun regularChatIdsCanBeMarked() {
        val marks = mapOf("mid.\$gAAx:y_z" to 5L)
        org.junit.Assert.assertEquals(marks, UnsentMarks.decode(UnsentMarks.encode(marks)))
    }

    @Test fun databaseEventsAreReportedWithoutIds() {
        val events = listOf("att-delete|b", "kept|a", "att-kept|a", "delete|c", "lost|c", "kept|a")
        org.junit.Assert.assertEquals(listOf("a"), NativeUnsend.keptIds(events))
        org.junit.Assert.assertEquals("kept, att-kept, kept; delete, lost", NativeUnsend.describe(events))
        org.junit.Assert.assertNull(NativeUnsend.describe(listOf("delete|c")))
    }
}
