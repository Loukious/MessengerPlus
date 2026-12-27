package io.github.loukious.messengerplus.hooks

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.preference.Preference
import android.widget.Toast
import io.github.libxposed.api.XposedInterface
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Method

/**
 * Opens Messenger's own internal settings when asked from the settings app.
 *
 * The screens are switched off in the manifest and their code is an optional
 * download. This runs as Messenger, so it may switch them on, and Messenger's
 * own download screen fetches the code and then moves on to the menu. No root.
 */
object InternalMenu : StartupHook {
    private const val TAG = "MPlus.Internal"
    private const val KEY_LOOKUP = "internal.gatekeeperByName"
    private const val KEY_TOGGLE = "internal.gatekeeperToggle"

    private const val PACKAGE = "com.facebook.messaging.internalprefs"
    private const val MENU = "$PACKAGE.MessengerInternalPreferenceActivity"
    private const val DOWNLOAD = "com.facebook.voltron.ui.impl.AppModuleDownloadActivity2"
    private const val TRI_STATE = "com.facebook.common.util.TriState"

    /** A request is dropped if Messenger doesn't come to the front in time. */
    private const val VALID_MS = 60_000L
    private const val PREFS = "mplus_internal"
    private const val HANDLED = "handledRequest"

    override val targets: List<HookTarget> = listOf(
        // The gatekeeper editor lists names that this build doesn't know, and crashes on them.
        HookTarget(KEY_LOOKUP) { bridge, loader ->
            bridge.usersOf("Unknown gatekeeper: ").map { it.declaredClassName }.distinct()
                .flatMap { Class.forName(it, false, loader).declaredMethods.toList() }
                .filter { it.returnType.name == TRI_STATE && it.parameterTypes.singleOrNull() == String::class.java }
        },
        HookTarget(KEY_TOGGLE) { bridge, loader ->
            bridge.usersOf("%1\$s has been updated to %2\$s, please restart the app for the change to take effect")
                .filter { it.name == "onPreferenceClick" }.map { it.getMethodInstance(loader) }
        },
    )

    private fun DexKitBridge.usersOf(text: String) =
        findMethod { matcher { addUsingString(text, StringMatchType.Equals) } }

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        for (lookup in found[KEY_LOOKUP].orEmpty()) module.hookLogged(TAG, KEY_LOOKUP, lookup) { chain ->
            try {
                chain.proceed()
            } catch (_: IllegalArgumentException) {
                lookup.returnType.enumConstants?.first { (it as Enum<*>).name == "UNSET" }
            }
        }
        for (toggle in found[KEY_TOGGLE].orEmpty()) module.hookLogged(TAG, KEY_TOGGLE, toggle) { chain ->
            try {
                chain.proceed()
            } catch (_: IllegalArgumentException) {
                (chain.args[0] as? Preference)?.context
                    ?.let { Toast.makeText(it, "This Messenger version doesn't have that gatekeeper", Toast.LENGTH_SHORT).show() }
                true
            }
        }
        val app = RestartPrompt.app ?: return
        app.registerActivityLifecycleCallbacks(OpenWhenVisible)
        Settings.onSavedChanged { RestartPrompt.activity?.let { it.runOnUiThread { openIfAsked(it) } } }
    }

    internal fun isDue(request: Long, handled: Long, now: Long): Boolean =
        request > handled && now - request in 0..VALID_MS

    private fun openIfAsked(activity: Activity) {
        val request = Settings.internalMenuRequest()
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!isDue(request, prefs.getLong(HANDLED, 0), System.currentTimeMillis())) return
        prefs.edit().putLong(HANDLED, request).apply()
        openFrom(activity)
    }

    fun openFrom(activity: Activity) {
        runCatching { open(activity) }.onFailure {
            L.w(TAG, "can't open the internal menu", it)
            MediaSaver.toast(activity.application, "This Messenger version has no internal menu")
        }
    }

    @Suppress("DEPRECATION")
    private fun open(activity: Activity) {
        val manager = activity.packageManager
        val own = activity.packageName
        val screens = manager.getPackageInfo(own, PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS)
            .activities.orEmpty().filter { it.name.startsWith("$PACKAGE.") }
        check(screens.any { it.name == MENU }) { "not in the manifest" }
        // The menu links to other screens that are switched off as well.
        val off = screens.map { ComponentName(own, it.name) to it }.filter { (name, info) ->
            when (manager.getComponentEnabledSetting(name)) {
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> !info.enabled
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> false
                else -> true
            }
        }
        for ((name, _) in off) {
            manager.setComponentEnabledSetting(name, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        }
        val installed = "internalprefs" in activity.applicationInfo.splitNames.orEmpty()
        L.i(TAG, "opening: ${off.size} of ${screens.size} screens switched on, code ${if (installed) "present" else "has to be downloaded"}")
        if (!installed) MediaSaver.toast(activity.application, "Downloading Messenger's internal menu…")
        // Also needed when present: it loads the code, then opens the menu.
        activity.startActivity(
            Intent().setClassName(own, DOWNLOAD)
                .putExtra("app_module_names", arrayOf("internalprefs"))
                .putExtra("redirect_intent", Intent().setClassName(own, MENU)),
        )
    }

    private object OpenWhenVisible : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) = openIfAsked(activity)
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }
}
