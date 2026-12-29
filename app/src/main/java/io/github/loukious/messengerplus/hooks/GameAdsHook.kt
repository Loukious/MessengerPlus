package io.github.loukious.messengerplus.hooks

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import org.json.JSONObject
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.UUID

/**
 * Blocks the ads in Instant Games. Reward videos count as watched.
 *
 * A game asks for an ad by posting `{type, content: {promiseID, …}}` to a
 * native delegate, which has one `void handler(JSONObject)` per message type.
 * There are two delegates (in-process, and the :quicksilver web view process)
 * sharing one interface. Every request is answered here, so no ad is loaded
 * and nothing is left waiting:
 *
 * - Interstitials and banners get the SDK's normal "no ad available" through
 *   the delegate's own "reject" method. Games already handle that.
 * - A reward video is three requests: get, load and show. Facebook's
 *   fbinstant.js gives the game its reward when "show" is answered without an
 *   error. The made-up ad id tells our reward videos from real ones.
 */
object GameAdsHook {
    private const val TAG = "MPlus.Games"
    private const val KEY = "games.adRequests"

    private const val INTERSTITIAL_ANCHOR = "Invalid JSON content received by onGetInterstitialAdAsync: "
    private const val BANNER_ANCHOR = "Invalid JSON content received by onLoadBannerAdAsync: "

    /** The two delegates name this one differently. */
    private val REWARD_ANCHORS = listOf(
        "Invalid JSON content received by onGetRewardedVideoAsync: ",
        "Invalid JSON content received by onRewardedVideoAsync: ",
        "Invalid JSON content received by onLoadAdAsync: ",
        "Invalid JSON content received by onShowAdAsync: ",
    )

    private val BLOCKED_TYPES = setOf("getinterstitialadasync", "loadbanneradasync")
    private const val GET_REWARDED = "getrewardedvideoasync"
    private const val LOAD = "loadadasync"
    private const val SHOW = "showadasync"
    private const val OUR_AD = "mplus_"

    val targets: List<HookTarget> = listOf(
        HookTarget(KEY) { bridge, loader ->
            val handlers = (listOf(INTERSTITIAL_ANCHOR, BANNER_ANCHOR) + REWARD_ANCHORS).flatMap { anchor ->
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
            val answer = answerOf(handler.declaringClass)
            if (answer == null) L.w(TAG, "no way to answer next to $name; reward videos stay")
            module.hookLogged(TAG, "ad request", handler, AnswerAd(reject, answer))
        }
    }

    /** The delegate's `reject(message, code, request)`, or null if it isn't unambiguous. */
    internal fun rejectMethod(delegate: Class<*>): Method? = delegate.declaredMethods.singleOrNull {
        it.returnType == Void.TYPE && it.parameterTypes.contentEquals(
            arrayOf(String::class.java, String::class.java, JSONObject::class.java),
        )
    }?.apply { isAccessible = true }

    /** The method that answers a promise, and the field of the delegate that holds its owner (null: the delegate itself). */
    internal class Answer(private val owner: Field?, val method: Method) {
        fun send(delegate: Any, promise: String, value: JSONObject) {
            method.invoke(if (owner == null) delegate else owner.get(delegate), promise, value)
        }
    }

    /** `resolve(promiseID, value)` sits beside `reject(promiseID, message, code)`. Null if it isn't unambiguous. */
    internal fun answerOf(delegate: Class<*>): Answer? {
        resolveMethod(delegate)?.let { return Answer(null, it) }
        return delegate.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }
            .mapNotNull { field -> resolveMethod(field.type)?.let { Answer(field.apply { isAccessible = true }, it) } }
            .distinctBy { it.method }.singleOrNull()
    }

    private fun resolveMethod(type: Class<*>): Method? {
        fun only(vararg parameters: Class<*>) = type.declaredMethods.singleOrNull {
            it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers) && it.parameterTypes.contentEquals(parameters)
        }
        val text = String::class.java
        return if (only(text, text, text) == null) null else only(text, Any::class.java)?.apply { isAccessible = true }
    }

    internal fun isBlockedType(type: String?): Boolean = type in BLOCKED_TYPES

    /** What a reward video that was watched would answer, or null if this isn't about one of ours. */
    internal fun rewardAnswer(type: String?, content: JSONObject?): JSONObject? {
        if (content == null) return null
        val ad = when (type) {
            GET_REWARDED -> OUR_AD + UUID.randomUUID()
            LOAD, SHOW -> content.optString("adInstanceID").takeIf { it.startsWith(OUR_AD) } ?: return null
            else -> return null
        }
        val answer = JSONObject().put("adInstanceID", ad)
        content.optString("placementID").takeIf { it.isNotEmpty() }?.let { answer.put("placementID", it) }
        // Facebook's own code ignores these; games that bring their own may read them.
        if (type == SHOW) for (key in listOf("success", "completed", "didComplete", "watched", "rewarded")) answer.put(key, true)
        return answer
    }

    private class AnswerAd(private val reject: Method, private val answer: Answer?) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val request = chain.args.firstOrNull() as? JSONObject ?: return chain.proceed()
            val type = request.optString("type")
            if (!Settings.isOn(Settings.ADS_GAMES)) return chain.proceed()
            return try {
                if (isBlockedType(type)) {
                    reject.invoke(chain.thisObject, "No ad available", "ADS_NO_FILL", request)
                    L.i(TAG, "rejected $type")
                    return null
                }
                val content = request.optJSONObject("content")
                val promise = content?.optString("promiseID").orEmpty()
                val value = if (answer == null || promise.isEmpty()) null else rewardAnswer(type, content)
                if (value == null) return chain.proceed()
                answer!!.send(chain.thisObject!!, promise, value)
                L.i(TAG, if (type == SHOW) "reward given without the video" else "answered $type")
                null
            } catch (t: Throwable) {
                L.w(TAG, "couldn't answer $type", t)
                chain.proceed()
            }
        }
    }
}
