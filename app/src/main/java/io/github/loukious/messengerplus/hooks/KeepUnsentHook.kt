package io.github.loukious.messengerplus.hooks

import android.graphics.drawable.Drawable
import io.github.libxposed.api.XposedInterface
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Keeps messages that others unsend (see [NativeUnsend]) and marks them in the chat. */
object KeepUnsentHook : StartupHook {
    private const val TAG = "MPlus.Unsend"
    private const val KEY_RENDER = "unsend.renderMessage"
    private const val KEY_RENDER_CALLERS = "unsend.renderCallers"
    private const val KEY_WRAPPER = "unsend.wrapperBuilder"

    override val targets: List<HookTarget> = listOf(
        // Builds the row of any message: (context, .., row, .., .., index) -> component.
        HookTarget(KEY_RENDER) { bridge, loader ->
            bridge.findMethod { matcher { addUsingString("RenderMessageOrchestrator.renderMessage", StringMatchType.Equals) } }
                .map { it.getMethodInstance(loader) }.filter { Modifier.isStatic(it.modifiers) && it.parameterCount == 6 }
        },
        HookTarget(KEY_RENDER_CALLERS) { bridge, loader ->
            bridge.findMethod { matcher { addUsingString("RenderMessageOrchestrator.renderMessage", StringMatchType.Equals) } }
                .flatMap { it.callers }.distinctBy { it.descriptor }.filter { it.isMethod }
                .mapNotNull { runCatching { it.getMethodInstance(loader) }.getOrNull() }
        },
        // Litho's Wrapper.create(context), which returns a builder.
        HookTarget(KEY_WRAPPER) { bridge, loader ->
            bridge.findMethod { matcher { addUsingString("Wrapper", StringMatchType.Equals) } }
                .map { it.getMethodInstance(loader) }
                .filter { Modifier.isStatic(it.modifiers) && it.parameterCount == 1 && drawableSetters(it.returnType).isNotEmpty() }
        },
    )

    private fun drawableSetters(builder: Class<*>): List<Method> = generateSequence<Class<*>>(builder) { it.superclass }
        .flatMap { it.declaredMethods.asSequence() }
        .filter { it.returnType == Void.TYPE && it.parameterTypes.singleOrNull() == Drawable::class.java }.toList()

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        if (!Settings.isOn(Settings.KEEP_UNSENT)) return
        NativeUnsend.start(RestartPrompt.app ?: return)
        // Android may have compiled the hooked method into these.
        for (caller in found[KEY_RENDER_CALLERS].orEmpty()) runCatching { module.deoptimize(caller) }
        runCatching { mark(module, found[KEY_RENDER].orEmpty().single(), found[KEY_WRAPPER].orEmpty().single()) }
            .onSuccess { L.i(TAG, "marks: ready") }
            .onFailure { L.w(TAG, "kept messages can't be marked in this version", it) }
    }

    /** Wraps the rows of messages, so that every kind of message can get the same mark. */
    private fun mark(module: XposedInterface, render: Method, wrap: Method) {
        val component = render.returnType
        val builder = wrap.returnType
        val content = builder.declaredMethods.single { it.returnType == Void.TYPE && it.parameterTypes.singleOrNull() == component }
        val build = builder.declaredMethods.first { it.parameterCount == 0 && !it.isBridge && component.isAssignableFrom(it.returnType) }
        // Background and foreground; the mark is made to work as either.
        val draw = drawableSetters(builder).last()
        // The row's message is the one of its parts that has both ids.
        val rowAt = render.parameterTypes.indexOfFirst { messageOfRow(it) != null }
        val message = checkNotNull(messageOfRow(render.parameterTypes[rowAt])) { "no message" }
        val id = message.returnType.getMethod("getId")
        val contextAt = render.parameterTypes.indexOfFirst { wrap.parameterTypes[0].isAssignableFrom(it) }
        check(contextAt >= 0) { "no context" }
        listOf(content, build, draw, wrap).forEach { it.isAccessible = true }

        module.hookLogged(TAG, KEY_RENDER, render) { chain ->
            val row = chain.proceed()
            if (row == null) return@hookLogged null
            runCatching {
                val shownId = id.invoke(message.invoke(chain.args[rowAt])) as? String
                if (shownId.isNullOrEmpty()) return@hookLogged row
                wrap.invoke(null, chain.args[contextAt]).let {
                    content.invoke(it, row)
                    draw.invoke(it, UnsentMark(shownId))
                    build.invoke(it)
                }
            }.onFailure { L.w(TAG, "message not marked", it) }.getOrDefault(row)
        }
    }
}
