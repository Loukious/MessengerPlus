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
 * Hides tabs of the bottom bar.
 *
 * Messenger builds a small configuration object holding the ordered list of tab
 * enum constants, whose names are not obfuscated. Hidden tabs are taken out of
 * that list, as Messenger does for tabs an account isn't eligible for.
 *
 * Stories works both ways: unless it is hidden it is added when missing.
 * Messenger itself drops a tab again if its page isn't available.
 */
object TabsHook : StartupHook {
    private const val TAG = "MPlus.Tabs"
    private const val KEY = "tabs.createConfiguration"
    private const val ANCHOR = "MessengerTabConfigurationCreator.createTabConfiguration"

    /** Never removed: Messenger expects it, and it is the chat list. */
    private const val CHATS = "INBOX"
    private const val STORIES = "MONTAGE"

    /** Tabs Messenger places after Stories. */
    private val AFTER_STORIES = setOf("AI", "MUSE", "HOMEBASE", "JEWEL", "MORE", "ME_SETTING")

    private val tabs: Map<String, Set<String>> = mapOf(
        Settings.HIDE_TAB_FRIENDS to setOf("PEOPLE", "CLOSE_FRIENDS"),
        Settings.HIDE_TAB_STORIES to setOf("MONTAGE"),
        Settings.HIDE_TAB_NOTIFICATIONS to setOf("JEWEL"),
        Settings.HIDE_TAB_META_AI to setOf("AI", "MUSE"),
    )

    override val targets: List<HookTarget> = listOf(
        HookTarget(KEY) { bridge, loader ->
            bridge.findMethod { matcher { addUsingString(ANCHOR, StringMatchType.Equals) } }
                .map { it.getMethodInstance(loader) }
                .filter { !it.returnType.isPrimitive }
        },
    )

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        val hidden = tabs.filterKeys { Settings.isOn(it) }.values.flatten().toSet()
        for (creator in found[KEY].orEmpty()) module.hookLogged(TAG, "tabs, hiding $hidden", creator, ChangeTabs(hidden))
    }

    /** [tabs] without the [hidden] ones and with Stories unless hidden; null when this isn't the tab list. */
    internal fun visibleTabs(tabs: List<*>, hidden: Set<String>): List<*>? {
        if (tabs.none { (it as? Enum<*>)?.name == CHATS }) return null
        val visible = tabs.filter { (it as? Enum<*>)?.name.let { name -> name == CHATS || name !in hidden } }
        return if (STORIES in hidden) visible else withStories(visible)
    }

    private fun withStories(tabs: List<*>): List<*> {
        val names = tabs.map { (it as? Enum<*>)?.name }
        if (STORIES in names) return tabs
        val chats = tabs[names.indexOf(CHATS)] as Enum<*>
        val stories = chats.declaringJavaClass.enumConstants?.firstOrNull { it.name == STORIES } ?: return tabs
        val at = names.indexOfFirst { it in AFTER_STORIES }.let { if (it < 0) tabs.size else it }
        return tabs.toMutableList<Any?>().apply { add(at, stories) }
    }

    /** Filters the configuration's tab list in place; returns it before and after. */
    internal fun changeTabs(configuration: Any, hidden: Set<String>): Pair<List<*>, List<*>>? {
        for (field in configuration.javaClass.declaredFields) {
            if (Modifier.isStatic(field.modifiers) || field.type != List::class.java) continue
            field.isAccessible = true
            val all = field.get(configuration) as? List<*> ?: continue
            val visible = visibleTabs(all, hidden) ?: continue
            field.set(configuration, ArrayList(visible))
            return all to visible
        }
        return null
    }

    private class ChangeTabs(private val hidden: Set<String>) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val configuration = chain.proceed() ?: return null
            runCatching { changeTabs(configuration, hidden) }
                .onSuccess { L.i(TAG, "tabs ${it?.first} -> ${it?.second}") }
                .onFailure { L.w(TAG, "tab list left as it was", it) }
            return configuration
        }
    }
}
