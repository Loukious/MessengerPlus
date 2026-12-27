package io.github.loukious.messengerplus.core

import android.content.Context
import org.luckypray.dexkit.DexKitBridge
import java.lang.reflect.Method

/**
 * A named group of hook points, found by constants that survive obfuscation
 * (plugin names, log literals). Messenger renames nearly every class per
 * release, so hooks never reference obfuscated names directly.
 */
class HookTarget(
    /** Stable key used in logs and in [MethodCache]. */
    val key: String,
    val find: (DexKitBridge, ClassLoader) -> List<Method>,
)

/** One DexKit pass over Messenger's APK. */
object Discovery {
    private const val TAG = "MPlus.Discovery"

    /** Methods per target key. A target that isn't in this build maps to an empty list. */
    fun run(context: Context, loader: ClassLoader, targets: List<HookTarget>): Map<String, List<Method>> {
        System.loadLibrary("dexkit")
        val found = search(DexKitBridge.create(context.applicationInfo.sourceDir), loader, targets)
        if (found.values.any { it.isNotEmpty() }) return found
        // A patched APK can hold a loader only, with Messenger's code elsewhere.
        L.w(TAG, "nothing in the APK; searching the loaded code")
        return search(DexKitBridge.create(loader, true), loader, targets)
    }

    private fun search(source: DexKitBridge, loader: ClassLoader, targets: List<HookTarget>): Map<String, List<Method>> =
        source.use { bridge ->
            targets.associate { target ->
                val methods = runCatching { target.find(bridge, loader) }
                    .onFailure { L.w(TAG, "query failed: ${target.key}", it) }
                    .getOrDefault(emptyList())
                if (methods.isEmpty()) L.w(TAG, "NOT_FOUND ${target.key}")
                for (m in methods) L.i(TAG, "FOUND ${target.key}: ${m.declaringClass.name}.${m.name}")
                target.key to methods
            }
        }
}
