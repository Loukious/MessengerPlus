package io.github.loukious.messengerplus.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class MessengerVersionsTest {
    private fun status(version: String?) = MessengerVersions.classify(version).status

    @Test fun classifiesAgainstTheTestedMajor() {
        assertEquals(MessengerVersionStatus.TESTED, status("591.1.0.72.94"))
        assertEquals(MessengerVersionStatus.TESTED, status("591.0.0.1.1"))
        assertEquals(MessengerVersionStatus.NEWER, status("592.0.0.1.1"))
        assertEquals(MessengerVersionStatus.OLDER, status("580.0.0.1.1"))
    }

    @Test fun unreadableVersionsAreUnknown() {
        for (version in listOf(null, "", "  ", "dev-build", "0.1")) {
            assertEquals("$version", MessengerVersionStatus.UNKNOWN, status(version))
        }
    }

    @Test fun clonesInTheScopeAreFound() {
        val own = "io.github.loukious.messengerplus"
        val orca = MessengerVersions.MESSENGER_PACKAGE
        assertEquals(listOf(orca), MessengerVersions.candidates(emptyList(), emptyList(), own))
        assertEquals(listOf("com.facebook.orcb", orca), MessengerVersions.candidates(listOf("com.facebook.orcb"), listOf(orca), own))
        assertEquals(listOf(orca, "my.clone"), MessengerVersions.candidates(listOf("my.clone", orca), emptyList(), own))
        assertEquals(listOf(orca, "my.clone"), MessengerVersions.candidates(listOf("com.facebook.katana", own), listOf("my.clone"), own))
    }
}
