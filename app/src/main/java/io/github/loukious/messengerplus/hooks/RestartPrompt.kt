package io.github.loukious.messengerplus.hooks

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.HostProcesses
import io.github.loukious.messengerplus.core.Settings
import io.github.loukious.messengerplus.ui.ALL_TOGGLES

/**
 * Offers to restart Messenger when it is opened with settings that differ from
 * the ones this process started with. Most hooks read their toggle only once.
 */
internal object RestartPrompt {
    private const val TAG = "MPlus.Restart"

    private val main = Handler(Looper.getMainLooper())
    private lateinit var state: RestartPromptState
    private var resumed: Activity? = null

    var app: Application? = null
        private set

    /** The Messenger screen in front, if any. */
    val activity: Activity? get() = resumed
    private var dialog: AlertDialog? = null

    private fun savedSettings(): Map<String, Any> = ALL_TOGGLES.associate { it.key to Settings.isOn(it.key) }

    /** Call in Messenger's main process, right after Settings.init. */
    fun init(app: Application) {
        this.app = app
        state = RestartPromptState(savedSettings())
        app.registerActivityLifecycleCallbacks(ActivityTracker)
        // A cached process can receive the edits just after its activity resumes.
        Settings.onSavedChanged { main.post(::askIfNeeded) }
    }

    private fun askIfNeeded() {
        val activity = resumed ?: return
        if (dialog != null || activity.isFinishing || activity.isDestroyed) return
        val current = savedSettings()
        if (!state.shouldAsk(current)) return
        runCatching {
            dialog = Dialogs.builder(activity)
                .setTitle("Messenger Plus")
                .setMessage("Restart Messenger to apply changes?")
                .setPositiveButton("Restart") { _, _ -> restart(activity) }
                .setNegativeButton("Later") { _, _ -> state.postpone(current) }
                .setOnCancelListener { state.postpone(current) }
                .setOnDismissListener { dialog = null }
                .create()
                .also { Dialogs.show(activity, it) }
        }.onFailure { L.e(TAG, "restart dialog failed", it) }
    }

    /** Settings changed in this process don't reach preference listeners of the shared storage. */
    fun check() {
        main.post(::askIfNeeded)
    }

    private fun restart(activity: Activity) {
        runCatching {
            val launch = checkNotNull(activity.packageManager.getLaunchIntentForPackage(activity.packageName)?.component)
            activity.startActivity(Intent.makeRestartActivityTask(launch).setPackage(activity.packageName))
            L.i(TAG, "restarting Messenger to apply changed settings")
            // Hooked child processes (such as games) loaded the old settings too.
            HostProcesses.killHooked(activity)
        }.onFailure { L.e(TAG, "restart failed", it) }
    }

    private object ActivityTracker : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            resumed = activity
            askIfNeeded()
        }

        override fun onActivityPaused(activity: Activity) {
            if (resumed !== activity) return
            resumed = null
            // Not an answer: ask again on the next screen.
            dialog?.let { runCatching { it.dismiss() } }
            dialog = null
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }
}

/** Decides when to ask, given the settings Messenger [loaded] at startup. */
internal class RestartPromptState(private val loaded: Map<String, Any>) {
    private var postponed: Map<String, Any>? = null

    fun shouldAsk(current: Map<String, Any>): Boolean {
        if (current == postponed) return false
        postponed = null
        return current != loaded
    }

    /** Stay quiet until the settings change again. */
    fun postpone(current: Map<String, Any>) {
        postponed = current
    }
}
