package io.github.loukious.messengerplus.hooks

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Method

/**
 * Hides the floating "Ask Meta AI" button over the chat list.
 *
 * It shares its corner with Instants: Messenger shows it when Instants aren't
 * there, so hiding those makes it appear. The inbox updates it through one
 * static `void update(inboxFragment, boolean forceHidden)`; always passing true
 * takes Messenger's own path for hiding it.
 *
 * Every screen that has the button (stories, archive, message requests, ...)
 * uses one component, which is also made to render nothing.
 */
object MetaAiButtonHook : StartupHook {
    private const val TAG = "MPlus.MetaAi"
    private const val KEY = "metaAi.updateButton"
    private const val KEY_COMPONENT = "metaAi.renderButton"

    override val targets: List<HookTarget> = listOf(
        HookTarget(KEY) { bridge, loader ->
            bridge.findMethod {
                matcher {
                    returnType = "void"
                    paramTypes(null, "boolean")
                    addUsingString("MetaAiFabInbox", StringMatchType.Equals)
                }
            }.map { it.getMethodInstance(loader) }
        },
        HookTarget(KEY_COMPONENT) { bridge, loader ->
            bridge.findMethod {
                matcher {
                    name = "render"
                    paramCount = 1
                    addUsingString("AiFabComponent", StringMatchType.Equals)
                }
            }.map { it.getMethodInstance(loader) }.filter { !it.returnType.isPrimitive }
        },
    )

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        if (!Settings.isOn(Settings.HIDE_META_AI_BUTTON)) return
        for (update in found[KEY].orEmpty()) module.hookLogged(TAG, "Meta AI button", update, ForceHidden)
        for (render in found[KEY_COMPONENT].orEmpty()) module.hookLogged(TAG, "Meta AI button component", render, DrawNothing)
    }

    /** Null is how a component says it has nothing to show. */
    private object DrawNothing : Hooker {
        @Volatile private var logged = false

        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (!logged) {
                logged = true
                L.i(TAG, "button component drew nothing")
            }
            return null
        }
    }

    private object ForceHidden : Hooker {
        @Volatile private var logged = false

        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (!logged) {
                logged = true
                L.i(TAG, "button kept hidden")
            }
            return chain.proceed(arrayOf(chain.args[0], true))
        }
    }
}
