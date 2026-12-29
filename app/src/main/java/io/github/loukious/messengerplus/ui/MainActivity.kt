package io.github.loukious.messengerplus.ui

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.libxposed.service.XposedService
import io.github.loukious.messengerplus.BuildConfig
import io.github.loukious.messengerplus.core.ApkPermissions
import io.github.loukious.messengerplus.core.Settings
import java.io.FileInputStream
import kotlin.concurrent.thread

/**
 * Settings screen. The UI is Jetpack Compose (SettingsScreens.kt); this
 * activity owns the state and the side effects behind it ([SettingsModel]).
 *
 * Toggles are written through the libxposed service into the framework's
 * remote preferences (see [Settings]). Until the service binds, switches show
 * their defaults and stay disabled.
 */
class MainActivity : ComponentActivity(), SettingsModel {
    private companion object {
        const val APK = "application/vnd.android.package-archive"
    }

    private var prefs: SharedPreferences? = null

    /** The apps the module is enabled for; clones of Messenger have other names. */
    private var scope: List<String> = emptyList()

    override var moduleState by mutableStateOf(ModuleState.CONNECTING)
        private set
    override var frameworkDetail by mutableStateOf<String?>(null)
        private set
    override var bound by mutableStateOf(false)
        private set
    override var launcherVisible by mutableStateOf(true)
        private set
    override var messengerVersion by mutableStateOf(
        InstalledMessengerVersion(null, null, null, MessengerVersionStatus.NOT_INSTALLED),
    )
        private set

    override var statusMode by mutableStateOf(Settings.STATUS_IDLE)
        private set

    override var cooldownMinutes by mutableStateOf(Settings.DEFAULT_COOLDOWN_MINUTES)
        private set

    private val values = mutableStateMapOf<String, Boolean>()

    override val canPrepareApk get() = packageName == BuildConfig.APPLICATION_ID
    override var prepareMessage by mutableStateOf<String?>(null)
        private set
    private var original: Uri? = null
    private var preparing = false

    private val chooseApk = registerForActivityResult(ActivityResultContracts.OpenDocument()) { chosen ->
        original = chosen ?: return@registerForActivityResult
        runCatching { saveApk.launch("Messenger-beside-Facebook.apk") }
            .onFailure { prepareMessage = "There is no app to save files with" }
    }
    private val saveApk = registerForActivityResult(ActivityResultContracts.CreateDocument(APK)) { target ->
        val source = original
        original = null
        if (source != null && target != null) prepare(source, target)
    }

    override fun prepareApk() {
        if (preparing) return
        // Some file apps don't know the type of an APK.
        runCatching { chooseApk.launch(arrayOf(APK, "application/octet-stream")) }
            .onFailure { prepareMessage = "There is no app to choose files with" }
    }

    private fun prepare(source: Uri, target: Uri) {
        preparing = true
        prepareMessage = "Preparing\u2026"
        thread(name = "prepare-apk") {
            val failure = runCatching {
                val input = checkNotNull(contentResolver.openFileDescriptor(source, "r")) { "The APK can't be read" }
                input.use {
                    FileInputStream(it.fileDescriptor).channel.use { apk ->
                        val output = checkNotNull(contentResolver.openOutputStream(target, "wt")) { "The copy can't be saved" }
                        output.buffered().use { out -> ApkPermissions.rename(apk, out) }
                    }
                }
            }.exceptionOrNull()
            // Half a file would only fail later on.
            if (failure != null) runCatching { DocumentsContract.deleteDocument(contentResolver, target) }
            runOnUiThread {
                preparing = false
                prepareMessage = if (failure == null) "Saved. Now patch that copy with LSPatch or NPatch" else failure.message ?: "That didn't work"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        launcherVisible = LauncherIcon.isVisible(this)
        setContent { SettingsTheme { SettingsApp(this) } }

        // No bind within a few seconds: the module isn't enabled in the
        // framework, so say so instead of showing "connecting" forever.
        window.decorView.postDelayed({ if (!bound) moduleState = ModuleState.INACTIVE }, 3000)

        ModuleServiceConnection.observe(this, onService)
    }

    /** Runs on a binder thread. */
    private val onService: (XposedService?) -> Unit = { service ->
        val remote = service?.let { runCatching { it.getRemotePreferences(Settings.NAME) }.getOrNull() }
        val detail = service?.let {
            runCatching { "${it.frameworkName} ${it.frameworkVersion} (API ${it.apiVersion})" }.getOrNull()
        }
        val enabledFor = service?.let { runCatching { it.scope }.getOrNull() }.orEmpty()
        runOnUiThread {
            prefs = remote
            scope = enabledFor
            messengerVersion = MessengerVersions.detect(this, scope)
            if (remote == null) {
                bound = false
                moduleState = ModuleState.INACTIVE
            } else {
                for (spec in ALL_TOGGLES) values[spec.key] = remote.getBoolean(spec.key, Settings.defaultOf(spec.key))
                statusMode = remote.getString(Settings.STATUS_MODE, null) ?: Settings.STATUS_IDLE
                cooldownMinutes = Settings.cooldownMinutes(remote)
                frameworkDetail = detail
                moduleState = ModuleState.ACTIVE
                bound = true
            }
        }
    }

    override fun isOn(spec: ToggleSpec) = values[spec.key] ?: Settings.defaultOf(spec.key)

    override fun setOn(spec: ToggleSpec, on: Boolean) {
        val target = prefs ?: return
        values[spec.key] = on
        target.edit().putBoolean(spec.key, on).apply()
    }

    override fun updateStatusMode(mode: String) {
        val target = prefs ?: return
        statusMode = mode
        target.edit().putString(Settings.STATUS_MODE, mode).apply()
    }

    override fun sendStatusNow() {
        prefs?.edit()?.putLong(Settings.STATUS_SEND_REQUEST, System.currentTimeMillis())?.apply()
    }

    override fun updateCooldownMinutes(minutes: Int) {
        val target = prefs ?: return
        cooldownMinutes = minutes
        target.edit().putInt(Settings.CHAT_HEAD_COOLDOWN_MINUTES, minutes).apply()
    }

    override fun openInternalMenu() {
        val target = prefs ?: return
        val messenger = packageManager.getLaunchIntentForPackage(messengerVersion.packageName) ?: return
        target.edit().putLong(Settings.INTERNAL_MENU_REQUEST, System.currentTimeMillis()).apply()
        runCatching { startActivity(messenger) }
    }

    /** Lives in PackageManager's component state, so it needs no service. */
    override fun updateLauncherVisible(visible: Boolean) {
        LauncherIcon.setVisible(this, visible)
        launcherVisible = visible
    }

    override fun onResume() {
        super.onResume()
        messengerVersion = MessengerVersions.detect(this, scope)
    }

    override fun onDestroy() {
        ModuleServiceConnection.stopObserving(onService)
        super.onDestroy()
    }

    override fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }
}
