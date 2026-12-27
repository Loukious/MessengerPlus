package io.github.loukious.messengerplus.hooks

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Method

/**
 * Switches off parts of Messenger that are built as plugins: units in the chat
 * list and toolbar buttons.
 *
 * The generated code that hosts plugins asks one private `boolean gate()` per
 * plugin whether it is enabled, and that gate names the plugin in a string
 * constant. Answering false puts the plugin in the state Messenger itself uses
 * for "switched off": it is never created, never fetches anything and leaves
 * no gap behind.
 *
 * Hosts size their arrays by counting enabled gates and keep the count, so an
 * answer must never change during a process. That is why settings are read once
 * in [install], and why gates are only hooked at process start.
 *
 * Friend requests, and the "growth promotion" unit that can contain them, are
 * deliberately not listed.
 */
object PluginGateHook : StartupHook {
    private const val TAG = "MPlus.Gates"

    /** Plugin names per setting; the setting doubles as the target key. */
    private val plugins: Map<String, List<String>> = mapOf(
        Settings.PROMO_FRIEND_SUGGESTIONS to listOf(
            "messaging.friending.inboxunit.itemsupplier.PeopleYouMayKnowItemSupplierImplementation",
            "messaging.friending.inboxunit.itemsprocessor.PeopleYouMayKnowItemProcessor",
            "messaging.friending.inboxthreadlistend.itemsupplier.PYMKThreadListEndItemSupplier",
            "messaging.friending.inboxthreadlistend.itemprocessor.PYMKThreadListEndItemProcessor",
        ),
        Settings.PROMO_MARKETPLACE to listOf(
            "messaging.marketplace.folder.musepromo.itemsupplier.MarketplaceInboxMusePromoItemSupplierImplementation",
            "messaging.marketplace.folder.musepromo.itemlistprocessor.MarketplaceInboxPromoItemListProcessor",
            "messaging.marketplace.marketplacefolder.threadlistqp.MarketplaceThreadlistQuickPromotionItemSupplierImplementation",
            "messaging.marketplace.marketplacefolder.threadlistqp.itemlistprocessor.MarketplaceInboxQuickPromotionItemListProcessor",
        ),
        // The row above the chats: notes, stories and who is active.
        Settings.HIDE_STATUS_ROW to listOf(
            "messaging.friendsinboxunit.inboxunit.itemsupplier.FriendsInboxUnitItemSupplierImplementation",
        ),
        // The toolbar button only; the pop-up is InstantsHook's.
        Settings.HIDE_INSTANTS to listOf(
            "messaging.inbox.tab.core.tabtoolbarbutton.quicksnapbutton.quicksnaptoolbarbutton.QuicksnapToolbarButtonImpl",
        ),
        // The toolbar button only; the floating one is MetaAiButtonHook's.
        Settings.HIDE_META_AI_BUTTON to listOf(
            "messaging.inbox.tab.core.tabtoolbarbutton.aihomebutton.aihometoolbarbutton.AiHomeButtonTabButtonImplementation",
        ),
    )

    override val targets: List<HookTarget> = plugins.map { (setting, names) ->
        HookTarget(key(setting)) { bridge, loader ->
            names.flatMap { name ->
                bridge.findMethod {
                    matcher {
                        returnType = "boolean"
                        paramCount = 0
                        addUsingString(name, StringMatchType.Equals)
                    }
                }.map { it.getMethodInstance(loader) }
            }.distinct()
        }
    }

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        for (setting in plugins.keys) {
            if (!Settings.isOn(setting)) continue
            for (gate in found[key(setting)].orEmpty()) module.hookLogged(TAG, setting, gate, ClosedGate(setting))
        }
    }

    private fun key(setting: String) = "gate.$setting"

    private class ClosedGate(private val setting: String) : Hooker {
        @Volatile private var logged = false

        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (!logged) {
                logged = true
                L.i(TAG, "closed $setting at ${chain.executable.declaringClass.name}.${chain.executable.name}")
            }
            return false
        }
    }
}
