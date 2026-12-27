package io.github.loukious.messengerplus.hooks

import android.content.Context
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import org.luckypray.dexkit.query.enums.StringMatchType
import java.io.IOException
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

/**
 * Stops Messenger from collecting and sending usage data. Events are refused
 * where they are created, and the uploaders are blocked as well, so nothing
 * that slips through leaves the phone. [NativeTelemetry] does the same for
 * native code. Runs in every process of Messenger.
 */
object TelemetryHook {
    private const val TAG = "MPlus.Telemetry"
    private const val KEY_SAMPLED = "telemetry.isSampled"
    private const val KEY_EVENT = "telemetry.finishEvent"
    private const val KEY_TRACE = "telemetry.startTrace"
    private const val NO_AD_ID = "00000000-0000-0000-0000-000000000000"

    /** Addresses reached without Messenger's own network code. Each belongs to one switch. */
    private val PATHS = mapOf(
        "/logging_client_events" to Settings.TRACK_EVENTS,
        "reliability_event_log_upload" to Settings.TRACK_CRASHES,
        "/mobile/extra_data_collector" to Settings.TRACK_CRASHES,
    )
    private val HOSTS = listOf("firebaselogging.googleapis.com", "firebaselogging-pa.googleapis.com", "app-measurement.com")

    val targets: List<HookTarget> = listOf(
        // Every event asks this before it is filled in; "no" is an everyday answer.
        HookTarget(KEY_SAMPLED) { bridge, loader ->
            bridge.findMethod { matcher { name = "isSampled"; returnType = "boolean"; paramCount = 0 } }
                .filter { !Modifier.isAbstract(it.modifiers) && !it.className.startsWith("com.facebook.proxygen.") }
                .map { it.getMethodInstance(loader) }
        },
        // Hands a finished event to storage. All events pass here, old and new kinds.
        HookTarget(KEY_EVENT) { bridge, loader ->
            bridge.findMethod {
                matcher {
                    returnType = "void"
                    paramCount = 0
                    addUsingString("EventBuilder was not acquired: BaseParameters null.", StringMatchType.Equals)
                }
            }.filter { Modifier.isPrivate(it.modifiers) }.map { it.getMethodInstance(loader) }
        },
        HookTarget(KEY_TRACE) { bridge, loader ->
            bridge.findMethod { matcher { returnType = "boolean"; addUsingString("START PROFILO_TRACEID: ", StringMatchType.Equals) } }
                .map { it.getMethodInstance(loader) }
        },
    )

    /** Crash reports can be sent before Messenger's own code starts, so this comes first. Needs only [Settings]. */
    fun blockAddresses(module: XposedInterface) {
        if ((PATHS.values + Settings.TRACK_GOOGLE).none(Settings::isOn)) return
        for (open in URL::class.java.declaredMethods.filter { it.name == "openConnection" }) {
            hook(module, "connection", open) { chain ->
                val url = chain.thisObject as URL
                val switch = switchFor(url.host, url.path)
                if (switch == null || !Settings.isOn(switch)) return@hook chain.proceed()
                count("connection for ${switch.substringAfter("block")}")
                throw IOException("blocked")
            }
        }
    }

    fun install(module: XposedInterface, found: Map<String, List<Method>>, loader: ClassLoader) {
        if (Settings.isOn(Settings.TRACK_EVENTS)) blockEvents(module, found, loader)
        if (Settings.isOn(Settings.TRACK_TRACES)) {
            for (method in found[KEY_TRACE].orEmpty()) hook(module, "traces", method) { count("performance trace"); false }
        }
        if (Settings.isOn(Settings.TRACK_AD_ID)) hideAdId(module, loader)
        if (Settings.isOn(Settings.TRACK_ATTRIBUTION)) blockAttribution(module, loader)
        if (Settings.isOn(Settings.TRACK_STATISTICS)) blockStatistics(module, loader)
    }

    // The classes named below keep their names in every version.

    private fun blockEvents(module: XposedInterface, found: Map<String, List<Method>>, loader: ClassLoader) {
        for (method in found[KEY_SAMPLED].orEmpty()) hook(module, "events", method) { false }
        for (method in found[KEY_EVENT].orEmpty()) hook(module, "finished events", method) { count("event"); null }
        named(loader, "com.facebook.analytics2.uploader.fbhttp.FbHttpUploader") { uploader ->
            // The private step that sends; its caller already handles a failed connection.
            uploader.declaredMethods.filter { Modifier.isPrivate(it.modifiers) && IOException::class.java in it.exceptionTypes || it.isSender() }
                .onEach { hook(module, "event upload", it) { count("event upload"); throw IOException("blocked") } }
        }
        named(loader, "com.facebook.falco.sampling.FFSamplingBridgeJava") { bridge ->
            bridge.declaredMethods.filter { it.name == "doUpload" }.onEach { hook(module, "native event upload", it) { count("native event upload"); null } }
        }
        named(loader, "com.facebook.xanalytics.XAnalyticsNative") { analytics ->
            // Its library is loaded by now and hasn't started its uploader yet.
            analytics.declaredConstructors.toList().onEach { hook(module, "native logger", it) { chain -> NativeTelemetry.tryNow(); chain.proceed() } }
        }
        NativeTelemetry.start()
    }

    private fun hideAdId(module: XposedInterface, loader: ClassLoader) {
        named(loader, "com.google.android.gms.ads.identifier.AdvertisingIdClient") { client ->
            // The answer Google gives when the ad id was deleted.
            client.declaredMethods.filter { Modifier.isStatic(it.modifiers) && it.parameterTypes.contentEquals(arrayOf(Context::class.java)) && it.returnType.name.endsWith("AdvertisingIdClient\$Info") }
                .onEach { get ->
                    val answer = get.returnType.getConstructor(String::class.java, java.lang.Boolean.TYPE).newInstance(NO_AD_ID, true)
                    hook(module, "advertising id", get) { count("advertising id"); answer }
                }
        }
    }

    private fun blockAttribution(module: XposedInterface, loader: ClassLoader) {
        named(loader, "com.facebook.attribution.LatStatusJob") { job ->
            job.declaredMethods.filter { Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE && it.parameterTypes.firstOrNull() == job }
                .onEach { hook(module, "ad attribution", it) { count("ad attribution"); null } }
        }
        named(loader, "com.facebook.ppml.enigma.EnigmaSQLite") { store ->
            store.declaredMethods.filter { it.name.startsWith("insert") && it.returnType == java.lang.Boolean.TYPE && !Modifier.isNative(it.modifiers) }
                .onEach { hook(module, "install tracking", it) { count("install tracking"); false } }
        }
    }

    private fun blockStatistics(module: XposedInterface, loader: ClassLoader) {
        for (worker in listOf("MessengerPapayaFederatedAnalyticsWorker", "MessengerPapayaBatchFederatedAnalyticsWorker")) {
            named(loader, "com.facebook.papaya.fb.messenger.$worker") { type ->
                type.declaredMethods.filter { it.name == "isFederatedAnalyticsEnabled" }.onEach { hook(module, "on-device statistics", it) { false } }
            }
        }
    }

    /** The switch that blocks this address, or null for everything that isn't tracking. */
    internal fun switchFor(host: String?, path: String?): String? =
        if (host.orEmpty().lowercase() in HOSTS) Settings.TRACK_GOOGLE
        else PATHS.entries.firstOrNull { it.key in path.orEmpty() }?.value

    /** The signature hides the exception in some builds: it takes the batch, the request, the session and the options. */
    private fun Method.isSender() = Modifier.isPrivate(modifiers) && returnType == Void.TYPE && parameterCount == 4

    private fun named(loader: ClassLoader, name: String, hooks: (Class<*>) -> List<Executable>) {
        runCatching { check(hooks(Class.forName(name, false, loader)).isNotEmpty()) { "method not found" } }
            .onFailure { L.w(TAG, "not in this version: ${name.substringAfterLast('.')}", it) }
    }

    /** Exceptions have to reach Messenger: they are how an upload fails. */
    private fun hook(module: XposedInterface, label: String, target: Executable, hooker: Hooker) {
        runCatching { module.hook(target).setExceptionMode(ExceptionMode.PASSTHROUGH).intercept(hooker) }
            .onSuccess { L.i(TAG, "hooked $label: ${target.declaringClass.name}.${target.name}") }
            .onFailure { L.w(TAG, "hook failed for $label", it) }
    }

    private val counts = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()

    /** Logs the 1st, 10th, 100th… time, never what was in it. */
    private fun count(what: String) {
        val n = counts.getOrPut(what) { AtomicInteger() }.incrementAndGet()
        if (generateSequence(1) { it * 10 }.takeWhile { it in 1..1_000_000 }.any { it == n }) L.i(TAG, "blocked $what ($n)")
    }
}
