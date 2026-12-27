package io.github.loukious.messengerplus.hooks

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Stops Messenger from telling others what you are doing: online status, typing,
 * read receipts, and views of stories and Instants.
 *
 * Every hook sits on the method that sends, so what you see is unaffected
 * except where Messenger itself ties the two together (see README).
 */
object PrivacyHook : StartupHook {
    private const val TAG = "MPlus.Privacy"
    private const val KEY_ACTIVE = "privacy.isActiveStatusOn"
    private const val KEY_ACTIVE_SENDERS = "privacy.activeStatusSenders"
    private const val KEY_APP_STATE = "privacy.reportAppState"
    private const val KEY_PUBLISH = "privacy.publishPresence"
    private const val KEY_TYPING = "privacy.setTyping"
    private const val KEY_TYPING_LEGACY = "privacy.composerTextChanged"
    private const val KEY_READ = "privacy.sendRead"
    private const val KEY_STORY = "privacy.sendStorySeen"
    private const val KEY_INSTANT = "privacy.sendInstantSeen"

    private const val SETTING_SENDER = "make_user_available_when_in_foreground"
    private const val THREAD_KEY = "com.facebook.messaging.model.threadkey.ThreadKey"
    private const val COMPOSER_WATCHER =
        "com.facebook.messaging.presence.plugins.typingindicator.composertextwatcher.TypingIndicatorComposerTextWatcherImplementation"

    private const val MQTT_DELEGATE = "com.facebook.push.mqtt.service.xplat.MqttXplatServiceDelegate"
    private const val MQTT_CONFIG = "com.facebook.mqtt.service.ConnectionConfig"
    private const val PRESENCE_WRITE = "com.facebook.presence.model.upi.PresenceWriteRequest"

    override val targets: List<HookTarget> = listOf(
        // Messenger's own Active Status setting: the one no-argument check that
        // every sender of this flag calls.
        HookTarget(KEY_ACTIVE) { bridge, loader -> listOf(bridge.activeStatusCheck().getMethodInstance(loader)) },
        // The methods that pass that setting on to the server.
        HookTarget(KEY_ACTIVE_SENDERS) { bridge, loader ->
            val check = bridge.activeStatusCheck().descriptor
            val streams = bridge.usersOf("PresenceStreamRequest serialization error").map { it.declaredClassName }.distinct()
            check(streams.isNotEmpty()) { "no presence stream" }
            val stream = streams.flatMap { name ->
                bridge.findMethod { matcher { declaredClass(name); addInvoke(check) } }
            }
            check(stream.isNotEmpty()) { "the presence stream no longer asks for the setting" }
            (bridge.usersOf(SETTING_SENDER) + stream).distinctBy { it.descriptor }.map { it.getMethodInstance(loader) }
        },
        // One transport reports "app open" without asking the check above.
        HookTarget(KEY_APP_STATE) { bridge, loader ->
            bridge.usersOf("UnifiedPresenceMailboxImpl.reportUserStatus")
                .flatMap { it.invokes }
                .filter { it.paramTypeNames == listOf("com.facebook.msys.mca.MailboxCallback", "java.lang.String", "int") }
                .distinctBy { it.descriptor }
                .map { it.getMethodInstance(loader) }
        },
        // The presence stream's "publish my state now" method.
        HookTarget(KEY_PUBLISH) { bridge, loader ->
            bridge.usersOf("[presence] skipping presence reporting request because presence is disabled: app_state ")
                .map { it.getMethodInstance(loader) }
                .filter { it.parameterCount == 2 && it.parameterTypes[1].isEnum && !Modifier.isStatic(it.modifiers) }
        },
        HookTarget(KEY_TYPING) { bridge, loader ->
            bridge.usersOf("setTypingIndicatorForThreadWithThreadIdentifier")
                .filter { it.paramTypeNames == listOf("java.lang.String", "boolean") }
                .map { it.getMethodInstance(loader) }
        },
        HookTarget(KEY_TYPING_LEGACY) { _, loader ->
            val int = Int::class.javaPrimitiveType
            Class.forName(COMPOSER_WATCHER, false, loader).declaredMethods.filter {
                it.returnType == Void.TYPE &&
                    it.parameterTypes.toList() == listOf(CharSequence::class.java, int, int, int)
            }
        },
        HookTarget(KEY_READ) { bridge, loader ->
            bridge.usersOf("MDCoreMarkThreadReadStateMutationHandler")
                .filter { it.paramTypeNames == listOf(THREAD_KEY, "java.lang.Long", "kotlin.jvm.functions.Function1") }
                .flatMap { bridge.implementationsLike(it.getMethodInstance(loader), loader) }
        },
        HookTarget(KEY_STORY) { bridge, loader ->
            bridge.usersOf("MontageMarkSeenMutation")
                .filter { it.paramTypeNames == listOf("com.facebook.messaging.montage.model.MontageCard", "boolean") }
                .flatMap { bridge.implementationsLike(it.getMethodInstance(loader), loader) }
        },
        HookTarget(KEY_INSTANT) { bridge, loader ->
            bridge.usersOf("FBQuicksnapMarkSeenMutation")
                .map { it.getMethodInstance(loader) }
                .filter { it.returnType == Any::class.java }
        },
    )

    private fun DexKitBridge.activeStatusCheck() = usersOf(SETTING_SENDER)
        .also { check(it.isNotEmpty()) { "no presence senders" } }
        .map { sender ->
            sender.invokes
                .filter { it.returnTypeName == "boolean" && it.paramTypeNames.isEmpty() && !Modifier.isStatic(it.modifiers) }
                .associateBy { it.descriptor }
        }
        .reduce { common, next -> common.filterKeys { it in next } }
        .values.also { check(it.size == 1) { "ambiguous: ${it.map { m -> m.descriptor }}" } }
        .single()

    private fun DexKitBridge.usersOf(text: String) =
        findMethod { matcher { addUsingString(text, StringMatchType.Equals) } }

    /** [method] and the same interface method in every other class implementing it. */
    private fun DexKitBridge.implementationsLike(method: Method, loader: ClassLoader): List<Method> {
        val contracts = method.declaringClass.interfaces.filter { type ->
            type.declaredMethods.any { sameSignature(it, method) }
        }
        return findMethod {
            matcher {
                name = method.name
                returnType = method.returnType.name
                paramTypes(*method.parameterTypes.map { it.name }.toTypedArray())
            }
        }.mapNotNull { runCatching { it.getMethodInstance(loader) }.getOrNull() }
            .filter { found ->
                !Modifier.isAbstract(found.modifiers) &&
                    (found == method || contracts.any { it.isAssignableFrom(found.declaringClass) })
            }
    }

    internal fun sameSignature(a: Method, b: Method): Boolean =
        a.name == b.name && a.returnType == b.returnType && a.parameterTypes.contentEquals(b.parameterTypes)

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        fun hook(setting: String, key: String, hooker: Hooker) {
            if (!Settings.isOn(setting)) return
            for (method in found[key].orEmpty()) module.hookLogged(TAG, key, method, hooker)
        }
        if (Settings.isOn(Settings.HIDE_ONLINE)) hideOnline(module, found)
        hook(Settings.HIDE_TYPING, KEY_TYPING, NeverTyping)
        hook(Settings.HIDE_TYPING, KEY_TYPING_LEGACY, Skip("typing (older sender)", once = true))
        hook(Settings.HIDE_SEEN, KEY_READ, SilentRead)
        if (Settings.isOn(Settings.HIDE_SEEN) && Settings.isOn(Settings.READ_SILENTLY)) NativeReceipts.start()
        hook(Settings.HIDE_STORY_SEEN, KEY_STORY, Skip("story view"))
        if (Settings.isOn(Settings.HIDE_INSTANT_SEEN)) {
            for (send in found[KEY_INSTANT].orEmpty()) {
                // A suspend function: Unit is its "finished" answer.
                val unit = runCatching {
                    Class.forName("kotlin.Unit", false, send.declaringClass.classLoader).getField("INSTANCE").get(null)
                }.onFailure { L.w(TAG, "no kotlin.Unit; Instants views are not hidden", it) }.getOrNull() ?: continue
                module.hookLogged(TAG, KEY_INSTANT, send, Skip("Instants view", unit))
            }
        }
    }

    /**
     * Others see you as offline while you still see them: only what is sent
     * changes. If any sender is missing in this Messenger version, its Active
     * Status is treated as off altogether, which hides both directions.
     */
    private fun hideOnline(module: XposedInterface, found: Map<String, List<Method>>) {
        val loader = found.values.flatten().firstOrNull()?.declaringClass?.classLoader ?: return
        for (method in found[KEY_APP_STATE].orEmpty()) module.hookLogged(TAG, KEY_APP_STATE, method, AlwaysInBackground)
        val checks = found[KEY_ACTIVE].orEmpty()
        val senders = found[KEY_ACTIVE_SENDERS].orEmpty()
        val selective = runCatching {
            check(checks.isNotEmpty() && senders.isNotEmpty()) { "senders not found" }
            val config = Class.forName(MQTT_CONFIG, false, loader)
            val chatOn = config.getDeclaredField("chatOnEnabled").apply { isAccessible = true }
            val builders = Class.forName(MQTT_DELEGATE, false, loader).declaredMethods.filter { it.returnType == config }
            check(builders.isNotEmpty()) { "no MQTT configuration" }
            val writes = Class.forName(PRESENCE_WRITE, false, loader).declaredConstructors
                .filter { ctor -> ctor.parameterTypes.count { it.isEnum } >= 3 }
            check(writes.isNotEmpty()) { "no presence request" }

            for (write in writes) module.hook(write).intercept(AppearIdle(write))
            for (builder in builders) module.hook(builder).intercept(ChatOff(chatOn))
            for (sender in senders) module.hook(sender).intercept(SendingScope)
            for (publish in found[KEY_PUBLISH].orEmpty()) {
                publish.isAccessible = true
                module.hookLogged(TAG, KEY_PUBLISH, publish, StatusResend.Capture(publish))
            }
            for (status in checks) module.hook(status).intercept(OffWhileSending)
        }
        selective.onSuccess {
            L.i(TAG, "online status hidden as ${Settings.statusMode()}; others stay visible (${senders.size} senders)")
            StatusResend.watch()
        }
            .onFailure {
                L.w(TAG, "can't hide only your own status; turning Active Status off", it)
                for (status in checks) module.hookLogged(TAG, KEY_ACTIVE, status, ActiveStatusOff)
            }
    }

    /** Set while a method that reports the setting to the server is running. */
    private val sending = ThreadLocal<Int>()

    private object SendingScope : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val depth = sending.get() ?: 0
            sending.set(depth + 1)
            try {
                return chain.proceed()
            } finally {
                if (depth == 0) sending.remove() else sending.set(depth)
            }
        }
    }

    private object OffWhileSending : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (sending.get() == null) return chain.proceed()
            L.i(TAG, "sent: active status off")
            return false
        }
    }

    /** The MQTT connection announces whether you are available. */
    private class ChatOff(private val chatOn: java.lang.reflect.Field) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val config = chain.proceed() ?: return null
            runCatching { chatOn.setBoolean(config, false) }
                .onSuccess { L.i(TAG, "sent: MQTT connection as unavailable") }
                .onFailure { L.w(TAG, "MQTT connection still announces you", it) }
            return config
        }
    }

    /** Presence stream requests keep the stream, but never say you are here. */
    private class AppearIdle(private val ctor: Constructor<*>) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val mode = Settings.statusMode()
            val args = quietPresence(chain.args, mode)
            L.i(TAG, "sent: status $mode")
            check(args.size == ctor.parameterCount)
            return chain.proceed(args)
        }
    }

    /**
     * FOREGROUND becomes BACKGROUND; ACTIVE and IDLE become [status]. DISABLED
     * is kept: it belongs to turning Active Status off in Messenger.
     */
    internal fun quietPresence(args: List<Any?>, status: String): Array<Any?> = args.map { arg ->
        val replacement = when ((arg as? Enum<*>)?.name) {
            "FOREGROUND" -> "BACKGROUND"
            "ACTIVE", "IDLE" -> status
            else -> null
        }
        if (replacement == null) arg
        else (arg as Enum<*>).declaringJavaClass.enumConstants?.firstOrNull { it.name == replacement } ?: arg
    }.toTypedArray()

    private object ActiveStatusOff : Hooker {
        @Volatile private var logged = false

        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (!logged) {
                logged = true
                L.i(TAG, "active status answered: off")
            }
            return false
        }
    }

    private object AlwaysInBackground : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (chain.args[2] != 0) L.i(TAG, "blocked: app open report")
            return chain.proceed(arrayOf(chain.args[0], chain.args[1], 0))
        }
    }

    /** Callers use the returned future, so the call goes through as "not typing". */
    private object NeverTyping : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (chain.args[1] == true) L.i(TAG, "blocked: typing")
            return chain.proceed(arrayOf(chain.args[0], false))
        }
    }

    /**
     * Blocks marking a chat as read, unless the native patch makes sure that an
     * encrypted chat only reports it to the user's own devices.
     */
    private object SilentRead : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (NativeReceipts.readsAreSilent && isEncrypted(chain.args[0])) {
                L.i(TAG, "marked as read without seen")
                return chain.proceed()
            }
            L.i(TAG, "blocked: read receipt")
            return null
        }
    }

    /** By the thread key's kind, an enum whose constant names are kept. */
    internal fun isEncrypted(threadKey: Any?): Boolean = threadKey?.javaClass?.declaredFields.orEmpty()
        .filter { it.type.isEnum && !Modifier.isStatic(it.modifiers) }
        .any { field ->
            field.isAccessible = true
            (field.get(threadKey) as? Enum<*>)?.name.orEmpty().startsWith("ADVANCED_CRYPTO_")
        }

    private class Skip(
        private val what: String,
        private val answer: Any? = null,
        private val once: Boolean = false,
    ) : Hooker {
        @Volatile private var logged = false

        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (!once || !logged) {
                logged = true
                L.i(TAG, "blocked: $what")
            }
            return answer
        }
    }
}
