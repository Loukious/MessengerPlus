package io.github.loukious.messengerplus.core

import android.content.Context
import io.github.loukious.messengerplus.BuildConfig
import java.lang.reflect.Method

/**
 * Discovery results, kept in Messenger's own storage. A DexKit scan is needed
 * once per Messenger build; later launches install hooks from here before the
 * app draws anything.
 */
object MethodCache {
    private const val TAG = "MPlus.Cache"
    private const val PREFS = "mplus_discovery_cache"
    private const val KEY_HOST = "hostVersion"
    private const val KEY_INSTALLED = "hostInstalledAt"
    private const val KEY_MODULE = "moduleVersion"
    private const val KEY_SCHEMA = "schema"
    private const val KEY_TARGETS = "targets"

    /** Bump when a target's query changes without a new module versionCode. */
    private const val SCHEMA = 36

    /** Cached methods for this Messenger + module version, or null to scan again. */
    fun load(context: Context, loader: ClassLoader): Map<String, List<Method>>? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val host = HostVersion.code(context)
        if (host <= 0 || prefs.getInt(KEY_HOST, -1) != host ||
            prefs.getLong(KEY_INSTALLED, -1) != HostVersion.installedAt(context) ||
            prefs.getInt(KEY_MODULE, -1) != BuildConfig.VERSION_CODE ||
            prefs.getInt(KEY_SCHEMA, -1) != SCHEMA
        ) return null
        val methods = prefs.getString(KEY_TARGETS, null)?.let { decode(it, loader) }
        if (methods == null) L.w(TAG, "stale or malformed cache; scanning again")
        return methods
    }

    fun store(context: Context, methods: Map<String, List<Method>>) {
        val host = HostVersion.code(context)
        if (host <= 0) {
            L.w(TAG, "unknown Messenger version; not caching")
            return
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear()
            .putInt(KEY_HOST, host)
            .putLong(KEY_INSTALLED, HostVersion.installedAt(context))
            .putInt(KEY_MODULE, BuildConfig.VERSION_CODE)
            .putInt(KEY_SCHEMA, SCHEMA)
            .putString(KEY_TARGETS, encode(methods))
            .apply()
    }

    /** One line per target: `key=Class#method:param,param|Class#method:`. */
    internal fun encode(methods: Map<String, List<Method>>): String =
        methods.entries.joinToString("\n") { (key, list) ->
            key + "=" + list.joinToString("|") { m ->
                "${m.declaringClass.name}#${m.name}:${m.parameterTypes.joinToString(",") { it.name }}"
            }
        }

    /** Null when anything no longer resolves: half a target must not be hooked. */
    internal fun decode(text: String, loader: ClassLoader): Map<String, List<Method>>? = runCatching {
        text.lineSequence().filter { it.isNotEmpty() }.associate { line ->
            val key = line.substringBefore('=', "")
            require(key.isNotEmpty())
            key to line.substringAfter('=').split('|').filter { it.isNotEmpty() }.map { resolve(it, loader) }
        }
    }.getOrNull()

    private fun resolve(spec: String, loader: ClassLoader): Method {
        val hash = spec.indexOf('#')
        val colon = spec.indexOf(':', hash)
        require(hash > 0 && colon > hash)
        val params = spec.substring(colon + 1).split(',').filter { it.isNotEmpty() }
            .map { PRIMITIVES[it] ?: Class.forName(it, false, loader) }
        return Class.forName(spec.substring(0, hash), false, loader)
            .getDeclaredMethod(spec.substring(hash + 1, colon), *params.toTypedArray())
    }

    private val PRIMITIVES: Map<String, Class<*>> = listOf(
        java.lang.Boolean.TYPE, java.lang.Byte.TYPE, java.lang.Short.TYPE, java.lang.Integer.TYPE,
        java.lang.Long.TYPE, java.lang.Float.TYPE, java.lang.Double.TYPE, java.lang.Character.TYPE,
    ).associateBy { it.name }
}
