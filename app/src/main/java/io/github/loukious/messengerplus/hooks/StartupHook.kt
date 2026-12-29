package io.github.loukious.messengerplus.hooks

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import java.lang.reflect.Executable
import java.lang.reflect.Method

/** A main-process feature whose hooks must be in place before Messenger builds its UI. */
interface StartupHook {
    val targets: List<HookTarget>

    /** [found] maps target keys to methods; hooks only what the settings ask for. */
    fun install(module: XposedInterface, found: Map<String, List<Method>>)
}

/** Hooks [method]; a failure is logged and never stops the other hooks. */
internal fun XposedInterface.hookLogged(tag: String, label: String, method: Executable, hooker: Hooker) {
    val name = "${method.declaringClass.name}.${method.name}"
    runCatching { hook(method).intercept(hooker) }
        .onSuccess { L.i(tag, "hooked $label: $name") }
        .onFailure { L.w(tag, "hook failed for $label: $name", it) }
}
