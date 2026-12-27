package io.github.loukious.messengerplus.hooks

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import org.json.JSONObject
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Method

/**
 * Blocks the ads Instant Games open on their own: full-screen interstitials
 * and banners.
 *
 * A game asks for an ad by posting `{type, content: {promiseID, …}}` to a
 * native delegate, which has one `void handler(JSONObject)` per message type.
 * There are two delegates (in-process, and the :quicksilver web view process)
 * sharing one interface. Requests are answered with the delegate's own
 * "reject" method and the SDK's normal "no ad available" code, which games
 * already handle, so nothing is left waiting.
 *
 * Rewarded videos are left alone: the player starts those to earn something.
 */
object GameAdsHook {
    private const val TAG = "MPlus.Games"
    private const val KEY = "games.adRequests"

    private const val INTERSTITIAL_ANCHOR = "Invalid JSON content received by onGetInterstitialAdAsync: "
    private const val BANNER_ANCHOR = "Invalid JSON content received by onLoadBannerAdAsync: "

    private val BLOCKED_TYPES = setOf("getinterstitialadasync", "loadbanneradasync")

    val targets: List<HookTarget> = listOf(
        HookTarget(KEY) { bridge, loader ->
            val handlers = listOf(INTERSTITIAL_ANCHOR, BANNER_ANCHOR).flatMap { anchor ->
                bridge.findMethod {
                    matcher {
                        returnType = "void"
                        paramTypes("org.json.JSONObject")
                        addUsingString(anchor, StringMatchType.Equals)
                    }
                }.map { it.getMethodInstance(loader) }
            }
            // One delegate logs its banner errors under another handler's
            // name, so match by the interface method name the two share.
            val names = handlers.map { it.name }.toSet()
            handlers.map { it.declaringClass }.distinct().flatMap { delegate ->
                names.mapNotNull { name ->
                    runCatching { delegate.getDeclaredMethod(name, JSONObject::class.java) }.getOrNull()
                }
            }
        },
    )

    fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        for (handler in found[KEY].orEmpty()) {
            val name = "${handler.declaringClass.name}.${handler.name}"
            val reject = rejectMethod(handler.declaringClass)
            if (reject == null) {
                L.w(TAG, "no reject method next to $name; not hooking")
                continue
            }
            module.hookLogged(TAG, "ad request", handler, RejectAd(reject))
        }
    }

    /** The delegate's `reject(message, code, request)`, or null if it isn't unambiguous. */
    internal fun rejectMethod(delegate: Class<*>): Method? = delegate.declaredMethods.singleOrNull {
        it.returnType == Void.TYPE && it.parameterTypes.contentEquals(
            arrayOf(String::class.java, String::class.java, JSONObject::class.java),
        )
    }?.apply { isAccessible = true }

    internal fun isBlockedType(type: String?): Boolean = type in BLOCKED_TYPES

    private class RejectAd(private val reject: Method) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val request = chain.args.firstOrNull() as? JSONObject
            val type = request?.optString("type")
            if (!isBlockedType(type) || !Settings.isOn(Settings.ADS_GAMES)) return chain.proceed()
            return try {
                reject.invoke(chain.thisObject, "No ad available", "ADS_NO_FILL", request)
                L.i(TAG, "rejected $type")
                null
            } catch (t: Throwable) {
                L.w(TAG, "couldn't reject $type", t)
                chain.proceed()
            }
        }
    }
}
