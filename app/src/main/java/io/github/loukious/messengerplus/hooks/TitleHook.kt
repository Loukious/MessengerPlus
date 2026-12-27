package io.github.loukious.messengerplus.hooks

import android.annotation.SuppressLint
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/**
 * Holding the "messenger" title above the chats opens the module's settings.
 *
 * The title is a component of Messenger's UI framework (Litho) that draws one
 * image and takes a "style" from its parent. The framework has a function that
 * adds a long press to a style; it is called on the title's before it draws.
 */
object TitleHook : StartupHook {
    private const val TAG = "MPlus.Title"
    private const val KEY_TITLE = "title.render"
    private const val KEY_STYLE = "title.onLongClick"
    private const val FUNCTION = "kotlin.jvm.functions.Function1"

    override val targets: List<HookTarget> = listOf(
        // The only component that names both versions of the image.
        HookTarget(KEY_TITLE) { bridge, loader ->
            val images = listOf("messenger_wordmark__light", "messenger_wordmark__dark").map(::imageId)
            check(images.none { it == 0 }) { "no title image" }
            bridge.findMethod { matcher { name = "<clinit>"; usingNumbers(images) } }.map { it.className }.distinct()
                .flatMap { Class.forName(it, false, loader).declaredMethods.toList() }
                .filter { it.name == "render" && it.parameterCount == 1 && !it.isBridge }
        },
        // `static Style name(Style, Function1)`, by the enum constant it uses.
        HookTarget(KEY_STYLE) { bridge, loader ->
            bridge.findMethod {
                matcher { name = "<clinit>"; usingStrings(listOf("ON_LONG_CLICK", "ON_INTERCEPT_TOUCH"), StringMatchType.Equals) }
            }.map { it.className }.distinct().flatMap { properties ->
                val type = Class.forName(properties, false, loader)
                val constant = type.enumConstants.orEmpty().first { (it as Enum<*>).name == "ON_LONG_CLICK" }
                val holder = type.declaredFields.first {
                    it.isAccessible = true
                    Modifier.isStatic(it.modifiers) && it.type == type && it.get(null) === constant
                }
                bridge.findMethod {
                    matcher {
                        paramTypes(null, FUNCTION)
                        addUsingField { declaredClass(properties); name = holder.name }
                    }
                }.map { it.getMethodInstance(loader) }
            }.filter { Modifier.isStatic(it.modifiers) && it.returnType == it.parameterTypes[0] }
        },
    )

    /** Clones can have another package name than their resources. */
    @SuppressLint("DiscouragedApi")
    private fun imageId(name: String): Int {
        val app = checkNotNull(RestartPrompt.app)
        val owner = runCatching { app.resources.getResourcePackageName(app.applicationInfo.icon) }.getOrDefault(app.packageName)
        // Messenger splits its images into several types: drawable, drawable.2, drawable.3…
        return (listOf("drawable") + (2..9).map { "drawable.$it" })
            .firstNotNullOfOrNull { type -> app.resources.getIdentifier(name, type, owner).takeIf { it != 0 } } ?: 0
    }

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        val addLongClick = found[KEY_STYLE]?.singleOrNull() ?: return L.w(TAG, "holding the title does nothing in this version")
        for (render in found[KEY_TITLE].orEmpty()) runCatching {
            val style = render.declaringClass.instanceFields().single { it.type == addLongClick.parameterTypes[0] }
            val empty = checkNotNull(emptyStyle(style.type)) { "no empty style" }
            module.hookLogged(TAG, KEY_TITLE, render, AddLongClick(style, empty, addLongClick))
        }.onFailure { L.w(TAG, "holding the title does nothing in this version", it) }
    }

    /** The framework keeps one style without anything in it, for others to start from. */
    internal fun emptyStyle(type: Class<*>): Any? = type.declaredFields
        .filter { Modifier.isStatic(it.modifiers) && type.isAssignableFrom(it.type) }
        .firstNotNullOfOrNull { it.isAccessible = true; it.get(null) }

    private class AddLongClick(private val style: Field, private val empty: Any, private val addLongClick: Method) : Hooker {
        /** One for all, so that the framework sees the same style each time. */
        private val action: Any = addLongClick.parameterTypes[1].let { type ->
            Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
                when (method.name) {
                    "invoke" -> true.also { open() }
                    "equals" -> self === args[0]
                    "hashCode" -> System.identityHashCode(self)
                    else -> "MessengerPlus"
                }
            }
        }
        @Volatile private var logged = false

        private fun open() {
            L.i(TAG, "title held")
            RestartPrompt.activity?.let(InAppSettings::open)
        }

        override fun intercept(chain: XposedInterface.Chain): Any? {
            val title = chain.thisObject ?: return chain.proceed()
            runCatching {
                val before = style.get(title)
                // The framework may draw the same component again.
                if (before == null || !done.containsKey(before)) {
                    val after = addLongClick.invoke(null, before ?: empty, action)
                    done[after] = true
                    style.set(title, after)
                }
                if (!logged) L.i(TAG, "title can be held")
                logged = true
            }.onFailure { if (!logged) L.w(TAG, "title left as it was", it); logged = true }
            return chain.proceed()
        }

        private val done: MutableMap<Any?, Boolean> = java.util.Collections.synchronizedMap(java.util.WeakHashMap())
    }
}
