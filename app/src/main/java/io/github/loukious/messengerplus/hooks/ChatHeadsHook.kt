package io.github.loukious.messengerplus.hooks

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.Settings
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Method

/**
 * Brings back Messenger's own chat heads on Android 11+, where it uses system
 * bubbles instead.
 *
 * One `boolean useBubbles(FbUserSession)` decides between the two everywhere.
 * It sits next to the method that reports why bubbles are unavailable, which is
 * what the anchors find. Same idea as NeonOrbit's ChatHeadEnabler.
 */
object ChatHeadsHook : StartupHook {
    private const val TAG = "MPlus.ChatHeads"
    private const val KEY = "chatHeads.useBubbles"
    private const val SESSION = "com.facebook.auth.usersession.FbUserSession"

    override val targets: List<HookTarget> = listOf(
        HookTarget(KEY) { bridge, loader ->
            bridge.findMethod {
                matcher {
                    returnType = "java.lang.String"
                    addUsingString("unsupported_android_version", StringMatchType.Equals)
                    addUsingString("low_ram_device", StringMatchType.Equals)
                }
            }.flatMap { reason ->
                reason.getMethodInstance(loader).declaringClass.declaredMethods.filter {
                    it.returnType == java.lang.Boolean.TYPE && it.parameterTypes.singleOrNull()?.name == SESSION
                }
            }
        },
    )

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        if (!Settings.isOn(Settings.CHAT_HEADS)) return
        for (decision in found[KEY].orEmpty()) module.hookLogged(TAG, "chat heads", decision, NoBubbles)
    }

    private object NoBubbles : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? = false
    }
}
