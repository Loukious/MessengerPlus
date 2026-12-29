package io.github.loukious.messengerplus

import android.app.Application
import android.content.Context
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.loukious.messengerplus.core.Discovery
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.MethodCache
import io.github.loukious.messengerplus.core.ProcessFilter
import io.github.loukious.messengerplus.core.Settings
import io.github.loukious.messengerplus.hooks.ChatHeadButtonsHook
import io.github.loukious.messengerplus.hooks.ChatHeadCooldownHook
import io.github.loukious.messengerplus.hooks.ChatHeadsHook
import io.github.loukious.messengerplus.hooks.DownloadsHook
import io.github.loukious.messengerplus.hooks.GameAdsHook
import io.github.loukious.messengerplus.hooks.InAppSettings
import io.github.loukious.messengerplus.hooks.InstantsHook
import io.github.loukious.messengerplus.hooks.InternalMenu
import io.github.loukious.messengerplus.hooks.KeepUnsentHook
import io.github.loukious.messengerplus.hooks.LinksHook
import io.github.loukious.messengerplus.hooks.MediaInfoHook
import io.github.loukious.messengerplus.hooks.MediaQualityHook
import io.github.loukious.messengerplus.hooks.MetaAiButtonHook
import io.github.loukious.messengerplus.hooks.PluginGateHook
import io.github.loukious.messengerplus.hooks.PrivacyHook
import io.github.loukious.messengerplus.hooks.RestartPrompt
import io.github.loukious.messengerplus.hooks.SharedPermissionNames
import io.github.loukious.messengerplus.hooks.TabsHook
import io.github.loukious.messengerplus.hooks.TelemetryHook
import io.github.loukious.messengerplus.hooks.TitleHook
import io.github.loukious.messengerplus.hooks.ViewOnceHook
import java.lang.reflect.Method

/**
 * libxposed module entry point for Messenger (com.facebook.orca).
 *
 * Unlike Facebook, Messenger ships all of its dex files directly in base.apk,
 * so every class resolves as soon as the app classloader exists. Obfuscated
 * hook points are found once per Messenger build with DexKit ([Discovery]) and
 * cached ([MethodCache]).
 */
class ModuleMain : XposedModule() {

    companion object {
        const val TAG = "MessengerPlus"
        const val MESSENGER_PACKAGE = "com.facebook.orca"
        private const val APP_CLASS = "com.facebook.messenger.app.MessengerApplication"

        /** Main-process features that only work when hooked before the UI exists. */
        private val STARTUP_HOOKS = listOf(PluginGateHook, InstantsHook, MetaAiButtonHook, TabsHook, ChatHeadsHook, ChatHeadButtonsHook, ChatHeadCooldownHook, LinksHook, PrivacyHook, DownloadsHook, MediaQualityHook, MediaInfoHook, KeepUnsentHook, InternalMenu, TitleHook, ViewOnceHook)
    }

    private var processName: String? = null
    private var isMainProcess = false

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        L.module = this
        processName = param.processName
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!param.isFirstPackage) return
        // Renamed clones keep the application class, so look for that instead
        // of insisting on the package name.
        val appClass = runCatching { Class.forName(APP_CLASS, false, param.classLoader) }.getOrNull()
        if (appClass == null) {
            if (param.packageName == MESSENGER_PACKAGE) L.e(TAG, "$APP_CLASS not found — aborting")
            return
        }
        if (!ProcessFilter.isHooked(processName, param.packageName)) return
        isMainProcess = processName == param.packageName

        val onCreate = generateSequence<Class<*>>(appClass) { it.superclass }
            .firstNotNullOfOrNull { runCatching { it.getDeclaredMethod("onCreate") }.getOrNull() }
        if (onCreate == null) {
            L.e(TAG, "no onCreate on $APP_CLASS — aborting")
            return
        }
        Settings.init(this)
        TelemetryHook.blockAddresses(this)
        hook(onCreate).intercept(AppCreatedHooker)
        L.i(TAG, "loaded in $processName")
    }

    private object AppCreatedHooker : Hooker {
        private var done = false

        override fun intercept(chain: XposedInterface.Chain): Any? {
            // Before the original: Messenger may start building its inbox there.
            val app = chain.thisObject
            if (!done && app is Application) {
                done = true
                runCatching { L.module?.onAppCreate(app) }
                    .onFailure { L.e(TAG, "startup failed", it) }
            }
            return chain.proceed()
        }
    }

    private fun onAppCreate(app: Application) {
        if (!Settings.isShared) Settings.useLocal(app.getSharedPreferences(Settings.NAME, Context.MODE_PRIVATE))
        // For APKs prepared to be installed beside Facebook; in every process.
        runCatching { SharedPermissionNames.install(this, app) }.onFailure { L.w(TAG, "renamed permissions failed", it) }
        if (isMainProcess) {
            InAppSettings.init()
            runCatching { RestartPrompt.init(app) }.onFailure { L.e(TAG, "restart prompt failed", it) }
        }
        val found = MethodCache.load(app, app.classLoader)
            ?.also { L.i(TAG, "discovery cache hit: ${it.mapValues { (_, methods) -> methods.size }}") }
            ?: if (isMainProcess) discover(app) else {
                // The main process owns the scan; its result is there next time.
                L.i(TAG, "no discovery cache yet in $processName")
                return
            }
        if (isMainProcess) STARTUP_HOOKS.forEach { it.install(this, found) }
        TelemetryHook.install(this, found, app.classLoader)
        GameAdsHook.install(this, found)
    }

    /**
     * Deliberately on the main thread: it runs once per Messenger update, takes
     * well under a second (400 ms measured), and lets the startup hooks work on
     * that first launch too, instead of only after a restart.
     */
    private fun discover(app: Application): Map<String, List<Method>> {
        val startedAt = System.nanoTime()
        val found = Discovery.run(app, app.classLoader, STARTUP_HOOKS.flatMap { it.targets } + GameAdsHook.targets + TelemetryHook.targets)
        L.i(TAG, "discovery took ${(System.nanoTime() - startedAt) / 1_000_000} ms")
        MethodCache.store(app, found)
        return found
    }
}
