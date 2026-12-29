package io.github.loukious.messengerplus.hooks

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import io.github.loukious.messengerplus.BuildConfig
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import io.github.loukious.messengerplus.ui.COOLDOWN_CHOICES
import io.github.loukious.messengerplus.ui.SectionExtra
import io.github.loukious.messengerplus.ui.TOGGLE_SECTIONS
import io.github.loukious.messengerplus.ui.ToggleSection
import io.github.loukious.messengerplus.ui.ToggleSpec
import io.github.loukious.messengerplus.ui.minutesText

/**
 * Opens the module's settings from inside Messenger.
 *
 * Normally that is the settings app. When the module is embedded in a patched
 * Messenger, that app is missing or can't write the settings, so they are shown
 * as pop-ups here. LSPatch then gives this process the service that otherwise
 * only the settings app gets, which is how the two cases are told apart.
 */
internal object InAppSettings {
    private const val TAG = "MPlus.InApp"
    private const val SETTINGS_APP = BuildConfig.APPLICATION_ID

    /** Call in Messenger's main process, after Settings is ready. */
    fun init() {
        runCatching {
            XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    runCatching { service.getRemotePreferences(Settings.NAME) }
                        .onSuccess {
                            Settings.allowWriting(it)
                            L.i(TAG, "embedded in Messenger (${service.frameworkName}): settings open here")
                        }
                        .onFailure { L.w(TAG, "service without settings", it) }
                }

                override fun onServiceDied(service: XposedService) {}
            })
        }.onFailure { L.w(TAG, "can't wait for the framework's service", it) }
    }

    fun open(activity: Activity) {
        val prefs = Settings.writable()
        if (prefs != null) {
            runCatching { showSections(activity, prefs) }.onFailure { L.w(TAG, "settings not shown", it) }
            return
        }
        runCatching {
            activity.startActivity(
                Intent().setClassName(SETTINGS_APP, "$SETTINGS_APP.ui.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onSuccess { L.i(TAG, "settings app opened") }.onFailure {
            L.w(TAG, "settings app not opened", it)
            MediaSaver.toast(activity.application, "Install the Messenger Plus app to change its settings")
        }
    }

    private fun showSections(activity: Activity, prefs: SharedPreferences) {
        val sections = TOGGLE_SECTIONS.filter { it.toggles.isNotEmpty() || it.extra == SectionExtra.INTERNAL }
        val names = sections.map { section ->
            val on = section.toggles.count { isOn(prefs, it) }
            if (section.toggles.isEmpty()) section.title else "${section.title}  ($on of ${section.toggles.size} on)"
        }
        val dialog = Dialogs.builder(activity)
            .setTitle("Messenger Plus ${BuildConfig.VERSION_NAME}")
            .setItems(names.toTypedArray()) { _, which ->
                val section = sections[which]
                if (section.extra == SectionExtra.INTERNAL) InternalMenu.openFrom(activity) else showSection(activity, prefs, section)
            }
            .setNegativeButton("Close") { _, _ -> RestartPrompt.check() }
            .setOnCancelListener { RestartPrompt.check() }
            .create()
        Dialogs.show(activity, dialog)
    }

    private fun showSection(activity: Activity, prefs: SharedPreferences, section: ToggleSection) {
        val builder = Dialogs.builder(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val color = Dialogs.textColor(activity)

        val rows = LinearLayout(builder.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), 0)
        }
        for (spec in section.toggles) {
            rows.addView(row(rows, spec.title, spec.subtitle, color, ::dp, isOn(prefs, spec)) {
                prefs.edit().putBoolean(spec.key, it).apply()
            })
        }
        if (section.extra == SectionExtra.STATUS) {
            val offline = prefs.getString(Settings.STATUS_MODE, null) == Settings.STATUS_OFFLINE
            rows.addView(row(rows, "Appear offline", "With Hide online status: offline instead of idle", color, ::dp, offline) {
                prefs.edit().putString(Settings.STATUS_MODE, if (it) Settings.STATUS_OFFLINE else Settings.STATUS_IDLE).apply()
            })
        }
        if (section.extra == SectionExtra.COOLDOWN) {
            fun label() = "Cooldown time: ${minutesText(Settings.cooldownMinutes(prefs))}"
            rows.addView(TextView(builder.context).apply {
                text = label()
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
                setTextColor(color)
                setPadding(0, dp(14), 0, dp(14))
                setOnClickListener {
                    val times = Dialogs.builder(activity)
                        .setTitle("Cooldown time")
                        .setItems(COOLDOWN_CHOICES.map(::minutesText).toTypedArray()) { _, which ->
                            prefs.edit().putInt(Settings.CHAT_HEAD_COOLDOWN_MINUTES, COOLDOWN_CHOICES[which]).apply()
                            text = label()
                        }
                        .create()
                    Dialogs.show(activity, times)
                }
            })
        }
        val dialog = builder.setTitle(section.title)
            .setView(ScrollView(builder.context).apply { addView(rows) })
            .setPositiveButton("Back") { _, _ -> showSections(activity, prefs) }
            .setOnCancelListener { showSections(activity, prefs) }
            .create()
        Dialogs.show(activity, dialog)
    }

    private fun isOn(prefs: SharedPreferences, spec: ToggleSpec) = prefs.getBoolean(spec.key, Settings.defaultOf(spec.key))

    private fun row(
        parent: ViewGroup, title: String, detail: String, color: Int, dp: (Int) -> Int, on: Boolean, change: (Boolean) -> Unit,
    ): LinearLayout {
        val context = parent.context
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(12), 0)
            addView(TextView(context).apply {
                text = title
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
                setTextColor(color)
            })
            addView(TextView(context).apply {
                text = detail
                textSize = 13f
                alpha = 0.75f
                setTextColor(color)
            })
        }
        val switch = Switch(context).apply {
            isChecked = on
            contentDescription = title
            setOnCheckedChangeListener { _, checked -> change(checked) }
        }
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(switch)
            setOnClickListener { switch.toggle() }
        }
    }
}
