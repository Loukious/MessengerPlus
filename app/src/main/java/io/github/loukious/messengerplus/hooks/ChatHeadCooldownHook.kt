package io.github.loukious.messengerplus.hooks

import android.content.Context
import io.github.libxposed.api.XposedInterface
import io.github.loukious.messengerplus.core.Cooldowns
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * After you throw a chat head away, new messages in that chat don't bring it
 * back for a while.
 *
 * Messenger can mute the chat heads of a single chat. It then shows the usual
 * notification instead, so the cooldown answers that the chat is muted. Opening
 * the chat as a chat head yourself ends it.
 */
object ChatHeadCooldownHook : StartupHook {
    private const val TAG = "MPlus.ChatHeads"
    private const val STORE = "mplus_chat_head_cooldowns"
    private const val KEY_MUTED = "chatHeads.isMuted"
    private const val KEY_MUTED_UNTIL = "chatHeads.mutedUntil"
    private const val KEY_MUTE = "chatHeads.mute"
    private const val KEY_REMOVED = "chatHeads.removed"
    private const val KEY_SHOWN = "chatHeads.shown"
    private const val SESSION = "com.facebook.auth.usersession.FbUserSession"
    private const val CHAT = "com.facebook.messaging.model.threadkey.ThreadKey"
    private const val LIST = "com.google.common.collect.ImmutableList"

    /** Why a chat head was removed, when you did it. Others are "clean_unread", "max_chathead_limit", ... */
    private val THROWN_AWAY = setOf("drop_to_close", "fling_to_close")

    /** Why a chat head appears, when it isn't your doing. */
    private const val NEW_MESSAGE = "message_arrival"

    override val targets: List<HookTarget> = listOf(
        HookTarget(KEY_MUTED) { bridge, loader -> muteMethods(bridge, loader, java.lang.Boolean.TYPE, SESSION, CHAT) },
        HookTarget(KEY_MUTED_UNTIL) { bridge, loader -> muteMethods(bridge, loader, java.lang.Long.TYPE, CHAT) },
        HookTarget(KEY_MUTE) { bridge, loader -> muteMethods(bridge, loader, Void.TYPE, CHAT, "long") },
        // static void (controller, removed chat heads, reason)
        HookTarget(KEY_REMOVED) { bridge, loader ->
            bridge.findMethod {
                matcher {
                    modifiers = Modifier.STATIC
                    returnType = "void"
                    paramTypes(null, LIST, "java.lang.String")
                    addUsingString("Chat head removal requested, reason:", StringMatchType.Equals)
                }
            }.map { it.getMethodInstance(loader) }
        },
        // void (message, chat, reason, number of chat heads, are they hidden)
        HookTarget(KEY_SHOWN) { bridge, loader ->
            bridge.findMethod {
                matcher {
                    returnType = "void"
                    paramTypes(null, CHAT, "java.lang.String", "int", "boolean")
                    addUsingString("pop_source", StringMatchType.Equals)
                    addUsingString("heads_hidden", StringMatchType.Equals)
                }
            }.map { it.getMethodInstance(loader) }
        },
    )

    /** Methods of the class that stores which chats have muted chat heads. */
    private fun muteMethods(bridge: DexKitBridge, loader: ClassLoader, result: Class<*>, vararg parameters: String): List<Method> =
        bridge.findMethod {
            matcher {
                name = "<clinit>"
                addUsingString("/ch_mute_until/", StringMatchType.Equals)
            }
        }.map { it.declaredClassName }.distinct().flatMap { owner ->
            Class.forName(owner, false, loader).declaredMethods.filter { method ->
                !Modifier.isStatic(method.modifiers) && method.returnType == result &&
                    method.parameterTypes.map { it.name } == parameters.toList()
            }
        }

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        if (!Settings.isOn(Settings.CHAT_HEAD_COOLDOWN)) return
        val app = RestartPrompt.app ?: return L.w(TAG, "no application")
        val isMuted = found[KEY_MUTED].orEmpty().singleOrNull()
        val removed = found[KEY_REMOVED].orEmpty().singleOrNull()
        if (isMuted == null || removed == null) return L.w(TAG, "cooldown: not available in this Messenger version")

        val store = app.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        val saved = store.all.mapNotNull { (chat, time) -> (time as? Long)?.let { chat to it } }.toMap()
        val cooldowns = Cooldowns(saved, length = { Settings.chatHeadCooldownMinutes() * 60_000L }) { all ->
            store.edit().clear().apply { all.forEach { (chat, time) -> putLong(chat, time) } }.apply()
        }
        fun end(chat: Any?) = if (chat == null) 0 else cooldowns.end(chat.toString())

        module.hookLogged(TAG, "cooldown start", removed) { chain ->
            if (chain.args[2] in THROWN_AWAY) {
                runCatching {
                    val chats = (chain.args[1] as Iterable<*>).filterNotNull().flatMap(::chatsOf).distinct()
                    cooldowns.start(chats)
                    L.i(TAG, "cooldown: ${Settings.chatHeadCooldownMinutes()} min for ${chats.size} chat(s)")
                }.onFailure { L.w(TAG, "cooldown not started", it) }
            }
            chain.proceed()
        }
        module.hookLogged(TAG, "cooldown", isMuted) { chain ->
            if (end(chain.args[1]) == 0L) return@hookLogged chain.proceed()
            L.i(TAG, "cooldown: chat head held back")
            true
        }
        // The chat's own notification settings say until when chat heads are off, and can turn them on again.
        for (until in found[KEY_MUTED_UNTIL].orEmpty()) module.hookLogged(TAG, "cooldown time", until) { chain ->
            val own = chain.proceed() as Long
            if (own == -1L) own else maxOf(own, end(chain.args[0]))
        }
        for (mute in found[KEY_MUTE].orEmpty()) module.hookLogged(TAG, "cooldown reset", mute) { chain ->
            if (chain.args[1] == 0L) chain.args[0]?.let { cooldowns.stop(it.toString()) }
            chain.proceed()
        }
        for (shown in found[KEY_SHOWN].orEmpty()) module.hookLogged(TAG, "cooldown end", shown) { chain ->
            val chat = chain.args[1]
            if (chat != null && chain.args[2] != NEW_MESSAGE && cooldowns.stop(chat.toString())) L.i(TAG, "cooldown: ended, chat opened")
            chain.proceed()
        }
    }

    /** The chat of a chat head view. A second field holds the same chat while it loads. */
    private fun chatsOf(head: Any): List<String> = head.javaClass.declaredFields
        .filter { !Modifier.isStatic(it.modifiers) && it.type.name == CHAT }
        .mapNotNull { field -> field.apply { isAccessible = true }.get(head)?.toString() }
}
