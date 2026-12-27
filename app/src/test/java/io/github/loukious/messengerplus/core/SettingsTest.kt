package io.github.loukious.messengerplus.core

import io.github.loukious.messengerplus.ui.ALL_TOGGLES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTest {
    @Test fun experimentsAreOffAndTrackingIsBlockedFromTheStart() {
        for (spec in ALL_TOGGLES) {
            if ("experimental" in spec.title) assertFalse(spec.key, Settings.defaultOf(spec.key))
            if (spec.key.startsWith("tracking.")) assertTrue(spec.key, Settings.defaultOf(spec.key))
            if (spec.key.startsWith("privacy.")) assertFalse(spec.key, Settings.defaultOf(spec.key))
        }
    }

    @Test fun everySwitchHasItsOwnKey() = assertEquals(ALL_TOGGLES.size, ALL_TOGGLES.map { it.key }.toSet().size)
}
