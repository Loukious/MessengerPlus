package io.github.loukious.messengerplus.hooks

import io.github.libxposed.api.XposedInterface
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * View-once photos and videos can be opened again, and nobody is told that you
 * opened them.
 *
 * Messenger marks one as used when it reports it as opened. Chats do that
 * through two "binders": the encrypted-only one passes some messages on to the
 * general one, which handles encrypted and regular chats. Both ignore anything
 * that isn't view-once.
 *
 * Messenger's older viewer doesn't use the binders. It reports by GraphQL or
 * through the mailbox, and writes the new state to the local database when it
 * closes.
 */
object ViewOnceHook : StartupHook {
    private const val TAG = "MPlus.ViewOnce"
    private const val KEY_OPENED = "viewOnce.opened"
    private const val KEY_OPENED_ENCRYPTED = "viewOnce.openedEncrypted"
    private const val KEY_ACTION = "viewOnce.action"
    private const val KEY_MAILBOX = "viewOnce.mailbox"
    private const val KEY_STATE = "viewOnce.state"
    private const val STATE_CLASS = "com.facebook.messaging.model.attachment.EphemeralMediaState"
    private const val THREAD_KEY = "com.facebook.messaging.model.threadkey.ThreadKey"
    private const val NUMBER = "java.lang.Number"
    private const val STRING = "java.lang.String"

    override val targets: List<HookTarget> = listOf(
        HookTarget(KEY_OPENED) { bridge, loader -> bridge.generalBinder().map { it.getMethodInstance(loader) } },
        HookTarget(KEY_OPENED_ENCRYPTED) { bridge, loader ->
            bridge.usersOf("MDCoreViewOnceActionSendBinder", StringMatchType.Equals)
                .filter { it.isBinder() }.map { it.getMethodInstance(loader) }
        },
        // static void (session, sender, message id, "SEEN" / "REPLAY" / "SCREENSHOT")
        HookTarget(KEY_ACTION) { bridge, loader ->
            bridge.usersOf("ExecuteEphemeralMediaAction", StringMatchType.Equals)
                .filter {
                    Modifier.isStatic(it.modifiers) && it.returnTypeName == "void" &&
                        it.paramTypeNames.size == 4 && it.paramTypeNames.takeLast(2) == listOf(STRING, STRING)
                }.map { it.getMethodInstance(loader) }
        },
        // It has no text of its own, but the general binder calls it as well.
        HookTarget(KEY_MAILBOX) { bridge, loader ->
            bridge.generalBinder().flatMap { it.invokes }.distinctBy { it.descriptor }
                .filter { it.returnTypeName == "void" && it.paramTypeNames == listOf(NUMBER, NUMBER, NUMBER, STRING, STRING, "int") }
                .map { it.getMethodInstance(loader) }
        },
        // void (session, state, chat, message ids)
        HookTarget(KEY_STATE) { bridge, loader ->
            bridge.usersOf("updated_view_state", StringMatchType.Equals)
                .filter { it.returnTypeName == "void" && it.paramTypeNames.size == 4 && it.paramTypeNames[1] == STATE_CLASS }
                .map { it.getMethodInstance(loader) }
        },
    )

    private fun DexKitBridge.usersOf(text: String, match: StringMatchType): List<MethodData> =
        findMethod { matcher { addUsingString(text, match) } }

    private fun DexKitBridge.generalBinder(): List<MethodData> =
        usersOf("openedViewOnceMessage: ", StringMatchType.StartsWith).filter { it.isBinder() }

    /** void (chat, message) */
    private fun MethodData.isBinder(): Boolean =
        returnTypeName == "void" && paramTypeNames.size == 2 && paramTypeNames[0] == THREAD_KEY

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        if (!Settings.isOn(Settings.VIEW_ONCE_UNLIMITED)) return
        fun block(key: String, label: String, detail: (List<Any?>) -> String = { "" }) {
            val methods = found[key].orEmpty()
            if (methods.isEmpty()) L.w(TAG, "$label: not found in this Messenger version")
            for (method in methods) module.hookLogged(TAG, label, method) { chain ->
                L.i(TAG, "blocked: $label${detail(chain.args)}")
                null
            }
        }
        block(KEY_OPENED, "opened report")
        block(KEY_OPENED_ENCRYPTED, "opened report, encrypted chats")
        block(KEY_ACTION, "older viewer's report") { " (${it[3]})" }
        block(KEY_MAILBOX, "older viewer's mailbox report")
        keepUnopened(module, found[KEY_STATE].orEmpty())
    }

    private fun keepUnopened(module: XposedInterface, writers: List<Method>) {
        val unseen = writers.firstOrNull()?.let { unseenState(it.parameterTypes[1]) }
            ?: return L.w(TAG, "local state: not found in this Messenger version")
        for (writer in writers) module.hookLogged(TAG, "local state", writer) { chain ->
            L.i(TAG, "local state: ${chain.args[1]} kept as $unseen")
            chain.proceed(chain.args.toTypedArray().also { it[1] = unseen })
        }
    }

    /** Null when [type] has no such state. */
    internal fun unseenState(type: Class<*>): Any? =
        type.enumConstants?.firstOrNull { (it as? Enum<*>)?.name == "UNSEEN" }
}
