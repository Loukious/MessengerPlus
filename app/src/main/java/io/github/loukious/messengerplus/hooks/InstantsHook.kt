package io.github.loukious.messengerplus.hooks

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Hides Instants ("QuickSnap" internally): the pile that pops up in a corner of
 * the chat list, and its copies on the Friends and Stories screens and in the
 * status row.
 *
 * Each of those places is a constant of one enum, and all of them ask the same
 * static `boolean isShown(place, state, eligible)`. Messenger's own "hide
 * Instants" preferences are only one input to that state, and are ignored on
 * accounts without the newer Instants settings, so hooking those isn't enough.
 *
 * Only the answer changes: nothing is saved or sent. Instants notifications
 * aren't one of the places and still arrive.
 */
object InstantsHook : StartupHook {
    private const val TAG = "MPlus.Instants"
    private const val KEY = "instants.isShown"

    override val targets: List<HookTarget> = listOf(
        HookTarget(KEY) { bridge, loader ->
            bridge.findMethod {
                matcher {
                    name = "<clinit>"
                    addUsingString("INBOX_TAB_CORNER_PEEK", StringMatchType.Equals)
                    addUsingString("PEOPLE_TAB_CORNER_PEEK", StringMatchType.Equals)
                }
            }.map { it.declaredClassName }.distinct().flatMap { places ->
                bridge.findMethod {
                    matcher {
                        modifiers = Modifier.STATIC
                        returnType = "boolean"
                        paramTypes(places, null, "boolean")
                    }
                }.map { it.getMethodInstance(loader) }
            }
        },
    )

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        if (!Settings.isOn(Settings.HIDE_INSTANTS)) return
        for (check in found[KEY].orEmpty()) module.hookLogged(TAG, "instants", check, NotShown)
    }

    private object NotShown : Hooker {
        @Volatile private var logged = false

        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (!logged) {
                logged = true
                L.i(TAG, "hid ${chain.args[0]}")
            }
            return false
        }
    }
}
