package io.github.loukious.messengerplus.hooks

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import io.github.libxposed.api.XposedInterface
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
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

    private const val PACKAGE = "com.facebook.messaging.internalprefs"
    private const val MENU = "$PACKAGE.MessengerInternalPreferenceActivity"
    private const val MOBILE_CONFIG = "com.facebook.mobileconfig.ui."
    private const val DOWNLOAD = "com.facebook.voltron.ui.impl.AppModuleDownloadActivity2"

    /** A request is dropped if Messenger doesn't come to the front in time. */
    private const val VALID_MS = 60_000L
    private const val PREFS = "mplus_internal"
    private const val HANDLED = "handledRequest"

    override val targets: List<HookTarget> = emptyList()

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        val app = RestartPrompt.app ?: return
        InternalTheme.install(module, app)
        runCatching { GatekeeperEditor.install(module, app) }.onFailure { L.w(TAG, "the gatekeeper editor may crash on unknown names", it) }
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
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            if (activity.javaClass.name.let { it.startsWith("$PACKAGE.") || it.startsWith(MOBILE_CONFIG) }) MobileConfigNames.prepare(activity.application)
        }
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }
}
