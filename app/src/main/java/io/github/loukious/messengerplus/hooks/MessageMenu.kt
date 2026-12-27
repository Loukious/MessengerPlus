package io.github.loukious.messengerplus.hooks

import android.content.res.Resources
import io.github.loukious.messengerplus.core.L
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections

private const val THREAD_KEY = "com.facebook.messaging.model.threadkey.ThreadKey"
private const val IMMUTABLE_LIST = "com.google.common.collect.ImmutableList"

/** The long-press menu of one message, as Messenger just built it. */
internal class MessageMenu(private val menu: Any) {
    private val list = menu.javaClass.instanceFields().first { it.type.name == IMMUTABLE_LIST }
    private val items: List<*> get() = list.get(menu) as List<*>

    /** The list behind "More", with the object holding it. */
    private fun more(): Pair<Any, Field>? {
        val entry = items.filterNotNull().firstOrNull { kindOf(it) == "MORE" } ?: return null
        val more = clickListener(entry).get(entry) ?: return null
        return more.javaClass.instanceFields().singleOrNull { it.type.name == IMMUTABLE_LIST }?.let { more to it }
    }

    fun first(): Any? = items.firstOrNull()

    /**
     * Messenger draws only the first few entries and keeps the rest in the list
     * behind "More", so a new one goes there when it exists. [titleId] is a
     * made-up resource id for entries that aren't Messenger's own.
     */
    fun add(tag: String, item: Any, name: String, titleId: Int? = null) {
        val copy = Class.forName(IMMUTABLE_LIST, false, menu.javaClass.classLoader).getMethod("copyOf", Collection::class.java)
        more()?.let { (more, list) ->
            if (titleId != null) runCatching { titleField(item).setInt(item, titleId) }
                .onFailure { L.w(tag, "title not found", it) }
            list.set(more, copy.invoke(null, listOf(item) + (list.get(more) as List<*>)))
            return logOnce(tag, "$name added under More")
        }
        val before = items
        list.set(menu, copy.invoke(null, before + item))
        // The number of entries drawn.
        val shown = menu.javaClass.instanceFields().single { it.type == java.lang.Integer.TYPE }
        if (shown.getInt(menu) <= before.size) shown.setInt(menu, before.size + 1)
        logOnce(tag, "$name added in the main row")
    }

    companion object {
        private val logged: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

        private fun logOnce(tag: String, what: String) {
            if (logged.add(what)) L.i(tag, what)
        }

        private fun kindOf(entry: Any): String? =
            entry.javaClass.instanceFields().filter { it.type.isEnum }.firstNotNullOfOrNull { (it.get(entry) as? Enum<*>)?.name }

        /** The one with a method taking the pressed view. */
        fun clickListener(item: Any): Field = item.javaClass.instanceFields().filter { it.type.isInterface }
            .single { field -> field.type.methods.any { it.parameterCount >= 6 } }

        /** An entry of Messenger's own for the message in [row], with its icon, title and action. */
        fun build(factory: Any, row: Any, kind: String): Any? {
            val build = factory.javaClass.declaredMethods.single {
                it.parameterCount == 3 && it.parameterTypes[0].name == THREAD_KEY && it.parameterTypes[1].isEnum &&
                    it.parameterTypes[2].isInstance(row) && !it.returnType.isPrimitive
            }
            build.isAccessible = true
            val constant = build.parameterTypes[1].enumConstants?.first { (it as Enum<*>).name == kind }
            return build.invoke(factory, factory.fieldOfType(THREAD_KEY), constant, row)
        }

        /**
         * The entry's numbers are resource ids: icon, colours, size and title.
         * Messenger keeps most strings outside Android's resource table, so the
         * title is the one Android calls a string or doesn't know.
         */
        private fun titleField(item: Any): Field {
            val resources = checkNotNull(RestartPrompt.app).resources
            return item.javaClass.instanceFields().single { field ->
                if (field.type != java.lang.Integer.TYPE || field.getInt(item) == 0) return@single false
                try {
                    resources.getResourceTypeName(field.getInt(item)) == "string"
                } catch (_: Resources.NotFoundException) {
                    true
                }
            }
        }
    }
}

internal fun Class<*>.instanceFields(): List<Field> = generateSequence(this) { it.superclass }
    .takeWhile { it != Any::class.java }
    .flatMap { it.declaredFields.asSequence() }
    .filter { !Modifier.isStatic(it.modifiers) }
    .onEach { it.isAccessible = true }
    .toList()

internal fun Any.fieldOfType(name: String): Any? =
    javaClass.instanceFields().filter { it.type.name == name }.firstNotNullOfOrNull { it.get(this) }

/** A shallow copy; menu entries are immutable and have no copy method. */
internal fun copyOf(source: Any): Any {
    val unsafe = Class.forName("sun.misc.Unsafe")
    val instance = unsafe.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
    val copy = unsafe.getMethod("allocateInstance", Class::class.java).invoke(instance, source.javaClass)!!
    for (field in source.javaClass.instanceFields()) field.set(copy, field.get(source))
    return copy
}

/** The method of a chat row that returns its message: the one of its parts that has both ids. */
internal fun messageOfRow(row: Class<*>): Method? = if (!row.isInterface) null else row.methods.singleOrNull { getter ->
    getter.parameterCount == 0 && getter.returnType.isInterface &&
        listOf("getId", "getLoggingId").all { name -> getter.returnType.methods.any { it.name == name && it.parameterCount == 0 } }
}
