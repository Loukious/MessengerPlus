@file:Suppress("DEPRECATION")

package io.github.loukious.messengerplus.hooks

import android.app.Application
import android.preference.EditTextPreference
import android.preference.Preference
import android.preference.PreferenceActivity
import android.preference.PreferenceCategory
import android.preference.PreferenceScreen
import io.github.libxposed.api.XposedInterface
import io.github.loukious.messengerplus.core.L
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/**
 * Repairs the gatekeeper editor in Messenger's internal menu.
 *
 * It lists some names twice, the second time for a store that doesn't have
 * them, and crashes when it looks those up. Such rows are left out. Its search
 * wants three characters; here one is enough, and none lists everything.
 */
internal object GatekeeperEditor {
    private const val TAG = "MPlus.Internal"
    private const val EDITOR = "com.facebook.abtest.gkprefs.GkSettingsListActivityLike"

    /** Stands in for a row that Messenger can't make. */
    private class Unknown(app: Application) : Preference(app)

    /** What an open editor was searched for. */
    private val searches = WeakHashMap<Any, String>()

    fun install(module: XposedInterface, app: Application) {
        val editor = Class.forName(EDITOR, false, app.classLoader)
        // (name, sessionless) -> its row; (editor) -> builds the whole screen.
        val row = editor.declaredMethods.single {
            it.returnType == Preference::class.java &&
                it.parameterTypes.contentEquals(arrayOf(String::class.java, java.lang.Boolean.TYPE))
        }.apply { isAccessible = true }
        val build = editor.declaredMethods.single {
            Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(editor))
        }.apply { isAccessible = true }

        module.hookLogged(TAG, "gatekeeper row", row) { chain ->
            try {
                chain.proceed()
            } catch (_: IllegalArgumentException) {
                Unknown(app)
            }
        }
        module.hookLogged(TAG, "gatekeeper list", build) { chain ->
            val result = chain.proceed()
            chain.args[0]?.let { open ->
                runCatching { improve(open, row, build) }.onFailure { L.w(TAG, "gatekeeper search stays as Messenger made it", it) }
            }
            result
        }
    }

    private fun improve(editor: Any, row: Method, build: Method) {
        val activity = activityOf(editor)
        val screen = activity.preferenceScreen ?: return
        val all = (0 until screen.preferenceCount).map(screen::getPreference)
        all.filterIsInstance<Unknown>().forEach(screen::removePreference)
        val search = all.firstNotNullOf { it as? EditTextPreference }
        val names = names(editor)
        if (names.isEmpty()) return L.w(TAG, "no gatekeeper names found; Messenger does the search")
        search.setOnPreferenceChangeListener { _, value ->
            searches[editor] = value.toString().trim()
            build.invoke(null, editor)
            false
        }
        val text = searches[editor]
        if (text == null) {
            search.summary = "Tap to search, or leave it empty to list all"
            return
        }
        search.text = text
        search.summary = text.ifEmpty { "All gatekeepers" }
        val rows = matching(names, text)
            .flatMap { name -> listOf(false, true).map { row.invoke(editor, name, it) as Preference } }
            .filter { it !is Unknown }
        L.i(TAG, "gatekeeper search: ${rows.size} rows for ${names.distinct().size} names")
        val heading = PreferenceCategory(activity).apply { title = if (rows.isEmpty()) "Nothing found" else "${rows.size} found" }
        // The results go between the search field and the rest.
        arrange(screen, listOf(search, heading) + rows + all.filter { it !== search && it !is Unknown })
    }

    private fun arrange(screen: PreferenceScreen, rows: List<Preference>) {
        screen.removeAll()
        rows.forEachIndexed { index, preference ->
            preference.order = index
            screen.addPreference(preference)
        }
    }

    internal fun matching(names: List<String>, text: String): List<String> =
        names.distinct().filter { it.contains(text, ignoreCase = true) }.sorted()

    private fun activityOf(editor: Any): PreferenceActivity =
        generateSequence<Class<*>>(editor.javaClass) { it.superclass }.flatMap { it.declaredFields.asSequence() }
            .filter { !Modifier.isStatic(it.modifiers) }
            .firstNotNullOf { field -> field.isAccessible = true; field.get(editor) as? PreferenceActivity }

    /** Every name, from the lists that Messenger's own search goes through. They sit behind lazy references. */
    private fun names(editor: Any): List<String> = editor.javaClass.declaredFields
        .filter { !Modifier.isStatic(it.modifiers) }
        .mapNotNull { field ->
            field.isAccessible = true
            val lazy = field.get(editor) ?: return@mapNotNull null
            referenceMethod(field.type)?.invoke(lazy)
        }
        .flatMap { source -> listMethod(source.javaClass)?.invoke(source) as? List<*> ?: emptyList<Any>() }
        .filterIsInstance<String>()

    /** A lazy reference is an interface that only offers its value, in Messenger's case under two names. */
    internal fun referenceMethod(type: Class<*>): Method? {
        if (!type.isInterface) return null
        val methods = type.methods.filter { Modifier.isAbstract(it.modifiers) }
        return methods.firstOrNull()?.takeIf { methods.all { it.parameterCount == 0 && it.returnType == Any::class.java } }
    }

    /** A list of names offers three things: the names, a checksum and how many there are. */
    internal fun listMethod(type: Class<*>): Method? = (listOf(type) + interfacesOf(type)).firstNotNullOfOrNull { candidate ->
        val methods = candidate.declaredMethods.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }
        val isList = methods.size == 3 && methods.all { it.parameterCount == 0 } &&
            methods.map { it.returnType }.toSet() == setOf(ArrayList::class.java, String::class.java, Integer.TYPE)
        if (isList) methods.single { it.returnType == ArrayList::class.java }.apply { isAccessible = true } else null
    }

    private fun interfacesOf(type: Class<*>): Set<Class<*>> =
        generateSequence(type) { it.superclass }.flatMap { it.interfaces.asSequence() }.flatMap { listOf(it) + interfacesOf(it) }.toSet()
}
