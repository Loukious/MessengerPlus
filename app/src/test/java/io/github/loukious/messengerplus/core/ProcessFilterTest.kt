package io.github.loukious.messengerplus.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessFilterTest {
    private val host = "com.facebook.orca"

    @Test fun allOfMessengersProcessesAreHooked() {
        assertTrue(ProcessFilter.isHooked(host, host))
        for (suffix in listOf(":quicksilver", ":fbns", ":notification", ":background_e2ee", ":bsod")) {
            assertTrue(suffix, ProcessFilter.isHooked(host + suffix, host))
        }
    }

    @Test fun othersAreNot() {
        assertFalse(ProcessFilter.isHooked("com.facebook.orcalite", host))
        assertFalse(ProcessFilter.isHooked(null, host))
    }

    @Test fun clonesUseTheirOwnPackageName() {
        assertTrue(ProcessFilter.isHooked("com.example.clone", "com.example.clone"))
        assertFalse(ProcessFilter.isHooked(host, "com.example.clone"))
    }
}
