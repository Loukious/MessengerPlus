package io.github.loukious.messengerplus.hooks

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Removes the Stories and Instants buttons from the row of opened chat heads.
 *
 * Both are one button class, told apart by an enum with the constants MONTAGE
 * (stories) and QUICKSNAP (Instants). The chat head controller has one static
 * `void addButton(controller)` for each, which already does nothing when the
 * feature is unavailable, so skipping it leaves no gap.
 */
object ChatHeadButtonsHook : StartupHook {
    private const val TAG = "MPlus.ChatHeads"
    private const val KEY_STORIES = "chatHeads.addStories"
    private const val KEY_INSTANTS = "chatHeads.addInstants"
    private const val CONTROLLER_ANCHOR = "ChatHeadQuicksnapButtonInit"

    /** Only the Instants method logs its impression, under this type. */
    private const val INSTANTS_ANCHOR = "quicksnap"

    override val targets: List<HookTarget> = listOf(
        HookTarget(KEY_INSTANTS) { bridge, loader -> addMethods(bridge, loader, instants = true) },
        HookTarget(KEY_STORIES) { bridge, loader -> addMethods(bridge, loader, instants = false) },
    )

    private fun addMethods(bridge: DexKitBridge, loader: ClassLoader, instants: Boolean): List<Method> {
        val controller = bridge.findMethod {
            matcher { addUsingString(CONTROLLER_ANCHOR, StringMatchType.Equals) }
        }.map { it.declaredClassName }.distinct().single()
        val kinds = bridge.findMethod {
            matcher {
                name = "<clinit>"
                addUsingString("MONTAGE", StringMatchType.Equals)
                addUsingString("QUICKSNAP", StringMatchType.Equals)
            }
        }.map { it.declaredClassName }.distinct()
        val adders = kinds.flatMap { kind ->
            bridge.findMethod {
                matcher {
                    declaredClass(controller)
                    modifiers = Modifier.STATIC
                    returnType = "void"
                    paramTypes(controller)
                    addInvoke {
                        name = "<init>"
                        paramTypes("android.content.Context", "com.facebook.auth.usersession.FbUserSession", kind)
                    }
                }
            }
        }.distinctBy { it.descriptor }
        // Anything but one method per button means the anchors no longer fit.
        check(adders.size == 2) { "expected 2 button methods, found ${adders.map { it.descriptor }}" }
        val (forInstants, forStories) = adders.partition { INSTANTS_ANCHOR in it.usingStrings }
        check(forInstants.size == 1) { "can't tell the two buttons apart" }
        return (if (instants) forInstants else forStories).map { it.getMethodInstance(loader) }
    }

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        for ((setting, key) in listOf(
            Settings.CHAT_HEADS_HIDE_STORIES to KEY_STORIES,
            Settings.CHAT_HEADS_HIDE_INSTANTS to KEY_INSTANTS,
        )) {
            if (!Settings.isOn(setting)) continue
            for (add in found[key].orEmpty()) module.hookLogged(TAG, key, add, Skip(key))
        }
    }

    private class Skip(private val key: String) : Hooker {
        @Volatile private var logged = false

        override fun intercept(chain: XposedInterface.Chain): Any? {
            if (!logged) {
                logged = true
                L.i(TAG, "skipped $key")
            }
            return null
        }
    }
}
