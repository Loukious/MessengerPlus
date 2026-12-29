package io.github.loukious.messengerplus.hooks

import android.content.res.Configuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InternalScreensTest {
    @Test fun gatekeeperSearchTakesAnyLength() {
        val names = listOf("zero_rating", "android_b", "android_b", "fb_app")
        assertEquals(listOf("android_b", "fb_app", "zero_rating"), GatekeeperEditor.matching(names, ""))
        assertEquals(listOf("zero_rating"), GatekeeperEditor.matching(names, "Z"))
        assertEquals(emptyList<String>(), GatekeeperEditor.matching(names, "q"))
    }

    private interface Names { fun a(): ArrayList<String>; fun b(): String; fun c(): Int }
    private class Store : Names {
        override fun a() = arrayListOf("x")
        override fun b() = "checksum"
        override fun c() = 1
        @Suppress("unused") fun other() = Unit
    }
    // As in Messenger: each interface declares the value again, one of them under a second name.
    private interface Base { fun get(): Any }
    private interface Middle : Base { fun value(): Any; override fun get(): Any }
    private interface Lazy : Middle, Base { override fun get(): Any }
    private class LazyStore : Lazy {
        override fun get() = Store()
        override fun value() = get()
    }

    @Test fun findsTheNamesBehindAReference() {
        assertEquals(listOf("x"), GatekeeperEditor.listMethod(Store::class.java)?.invoke(Store()))
        assertNull(GatekeeperEditor.listMethod(String::class.java))
        val source = GatekeeperEditor.referenceMethod(Lazy::class.java)!!.invoke(LazyStore())!!
        assertEquals(listOf("x"), GatekeeperEditor.listMethod(source.javaClass)?.invoke(source))
        assertNull(GatekeeperEditor.referenceMethod(List::class.java))
    }

    @Test fun onlyInternalScreensAreRepainted() {
        for (screen in listOf(
            "com.facebook.abtest.gkprefs.GkSettingsListActivity",
            "com.facebook.quickpromotion.debug.QuickPromotionSettingsActivity", "com.facebook.messaging.internalprefs.MessengerMqttActivity",
        )) assertTrue(screen, InternalTheme.isInternal(screen))
        for (screen in listOf(
            "com.facebook.messenger.neue.MainActivity", "com.facebook.payments.p2p.messenger.core.prefs.PaymentsPreferenceActivity",
        )) assertFalse(screen, InternalTheme.isInternal(screen))
    }

    @Test fun knowsDarkModeAndDarkText() {
        assertTrue(InternalTheme.isNight(Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL))
        assertFalse(InternalTheme.isNight(Configuration.UI_MODE_NIGHT_NO or Configuration.UI_MODE_TYPE_NORMAL))
        assertTrue(InternalTheme.isDark(0xde000000.toInt()))
        assertFalse(InternalTheme.isDark(0xffffffff.toInt()))
        assertFalse(InternalTheme.isDark(0xff0a7cff.toInt()))
    }

    private val configs = "v2,abc:def,4\n*_9,,9\n_1,,c\n_3,\n*_58766,-1,e58e\n_0,,6\n_2,2,a\n*_7,,1\nEND"

    @Test fun settingsWithoutANameGetTheirNumber() =
        assertEquals(listOf("9:_9:1:_1:3:_3", "58766:_58766:0:_0:2:_2", "7:_7"), MobileConfigNames.mapping(configs.lineSequence()))

    @Test fun settingsGetTheirRealNameOrAHint() {
        val labels = MobileConfigNames.labels("9=real_name\t1=is_enabled\n58766~reels player, story tile\t2~story tile\n7~\t0~x\n\nbad".lineSequence())
        assertEquals(
            listOf("9:real_name:1:is_enabled:3:_3", "58766:_58766 (reels player, story tile):0:_0:2:_2 (story tile)", "7:_7"),
            MobileConfigNames.mapping(configs.lineSequence(), labels),
        )
    }

    @Test fun shippedLabelsAreReadable() {
        val text = MobileConfigNames::class.java.getResourceAsStream("/mobileconfig/names.txt")!!.bufferedReader().readText().trim()
        assertFalse(':' in text) // Messenger separates names with it.
        assertEquals(text.lines().size, MobileConfigNames.labels(text.lineSequence()).size)
    }
}
