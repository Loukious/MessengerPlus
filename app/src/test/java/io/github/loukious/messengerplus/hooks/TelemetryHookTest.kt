package io.github.loukious.messengerplus.hooks

import io.github.loukious.messengerplus.core.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.URL

class TelemetryHookTest {
    private fun switchFor(address: String) = URL(address).let { TelemetryHook.switchFor(it.host, it.path) }

    @Test fun eachReportBelongsToItsSwitch() {
        assertEquals(Settings.TRACK_EVENTS, switchFor("https://graph.facebook.com/logging_client_events"))
        assertEquals(Settings.TRACK_CRASHES, switchFor("https://b-www.facebook.com/mobile/reliability_event_log_upload/?a=1"))
        assertEquals(Settings.TRACK_CRASHES, switchFor("https://b-www.facebook.com/mobile/extra_data_collector/"))
        assertEquals(Settings.TRACK_GOOGLE, switchFor("https://firebaselogging.googleapis.com/v0cc/log/batch?format=json_proto3"))
    }

    @Test fun everythingElsePasses() {
        assertNull(switchFor("https://graph.facebook.com/graphql"))
        assertNull(switchFor("https://scontent.xx.fbcdn.net/v/t1.jpg"))
        assertNull(switchFor("https://example.com/?u=/logging_client_events"))
        assertNull(TelemetryHook.switchFor(null, null))
    }
}
