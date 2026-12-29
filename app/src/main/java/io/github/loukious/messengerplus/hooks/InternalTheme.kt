@file:Suppress("DEPRECATION")

package io.github.loukious.messengerplus.hooks

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.preference.PreferenceActivity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.EditText
import android.widget.TextView
import io.github.libxposed.api.XposedInterface
import io.github.loukious.messengerplus.core.L
import java.util.Collections
import java.util.WeakHashMap

/**
 * Makes Messenger's internal settings follow the phone's dark mode.
 *
 * Messenger's theme is based on Android's light one and only turns the
 * background black, so plain text on the gatekeeper editor and others is black
 * on black. The main internal menu picks between Android's light and dark theme
 * itself, but by a color scheme that may still say light in dark mode.
 */
internal object InternalTheme {
    private const val TAG = "MPlus.Internal"
    private val SCREENS = listOf(
        "com.facebook.base.activity.FbPreferenceActivity",
        // Picks its own theme after the first one did its work.
        "com.facebook.messaging.internalprefs.MessengerInternalBasePreferenceActivity",
    )
    private val INTERNAL = Regex("internal|debug|playground|gkprefs", RegexOption.IGNORE_CASE)
    private val TEXT_COLOR = intArrayOf(android.R.attr.textColorPrimary)

    private const val SEARCH_BOX = 0xff252728.toInt()
    private const val HINT = 0xffb0b3b8.toInt()

    fun install(module: XposedInterface, app: Application) {
        for (name in SCREENS) runCatching {
            val apply = Class.forName(name, false, app.classLoader)
                .getDeclaredMethod("onApplyThemeResource", Resources.Theme::class.java, Integer.TYPE, java.lang.Boolean.TYPE)
            module.hookLogged(TAG, "internal theme", apply) { chain ->
                val result = chain.proceed()
                (chain.thisObject as? Activity)?.let { darken(it, chain.args[0] as Resources.Theme, "theme") }
                result
            }
        }.onFailure { L.w(TAG, "internal screens may keep their colors", it) }
        app.registerActivityLifecycleCallbacks(Screens)
    }

    internal fun isInternal(screen: String): Boolean = screen.startsWith("com.facebook.") && INTERNAL.containsMatchIn(screen)

    /** Messenger's screens have resources of their own, which may not know about dark mode (yet). Android's do. */
    private fun isNight(activity: Activity): Boolean =
        listOf(Resources.getSystem(), activity.baseContext.resources, activity.resources).any { isNight(it.configuration.uiMode) }

    internal fun isNight(uiMode: Int): Boolean = uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    private fun wantsDark(activity: Activity) = activity is PreferenceActivity && isInternal(activity.javaClass.name) && isNight(activity)

    private fun darken(activity: Activity, theme: Resources.Theme, moment: String) {
        runCatching {
            if (!wantsDark(activity)) return
            val before = textColor(theme)
            if (!isDark(before)) return L.i(TAG, "${activity.javaClass.simpleName}, $moment: text already ${Integer.toHexString(before)}")
            theme.applyStyle(android.R.style.Theme_Material_NoActionBar, true)
            L.i(TAG, "${activity.javaClass.simpleName}, $moment: text ${Integer.toHexString(before)} -> ${Integer.toHexString(textColor(theme))}")
        }.onFailure { L.w(TAG, "an internal screen keeps its colors", it) }
    }

    private val watched = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())

    /** Rows can be black although the theme says otherwise, so the text itself is looked at before it is drawn. */
    private fun keepReadable(activity: Activity) {
        if (!watched.add(activity)) return
        val content = activity.findViewById<View>(android.R.id.content) ?: return
        var logged = false
        content.viewTreeObserver.addOnPreDrawListener {
            for (text in texts(content)) {
                val before = text.currentTextColor
                if (!isDark(before)) continue
                text.setTextColor(if (text.id == android.R.id.summary) HINT else Color.WHITE)
                if (!logged) {
                    logged = true
                    L.i(TAG, "${activity.javaClass.simpleName}: row was ${Integer.toHexString(before)}, its theme says ${Integer.toHexString(textColor(text.context.theme))}")
                }
            }
            true
        }
    }

    private fun texts(view: View): List<TextView> = when (view) {
        is TextView -> listOf(view)
        is ViewGroup -> children(view).flatMap(::texts)
        else -> emptyList()
    }

    private fun textColor(theme: Resources.Theme): Int {
        val colors = theme.obtainStyledAttributes(TEXT_COLOR)
        return try { colors.getColor(0, Color.BLACK) } finally { colors.recycle() }
    }

    /** Colorful text, such as blue headings, is readable on black. */
    internal fun isDark(color: Int): Boolean = maxOf(color shr 16 and 0xff, color shr 8 and 0xff, color and 0xff) < 128

    /** Black like the rest of Messenger, instead of Android's grey with a blue bar and a white search box. */
    private fun paint(activity: Activity) {
        activity.window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        // Messenger puts plain strips behind the status and navigation bar.
        generateSequence(content) { it.parent as? ViewGroup }.forEach { parent ->
            children(parent).filter { it !is ViewGroup && it.background is ColorDrawable }.forEach { it.setBackgroundColor(Color.BLACK) }
        }
        paintBars(content)
    }

    private fun paintBars(view: View) {
        when {
            isA(view, "androidx.appcompat.widget.Toolbar") -> view.setBackgroundColor(Color.BLACK)
            isA(view, "androidx.appcompat.widget.SearchView") -> {
                view.background?.mutate()?.setTint(SEARCH_BOX)
                fields(view).forEach { field ->
                    field.setTextColor(Color.WHITE)
                    field.hint = field.hint?.toString()
                    field.setHintTextColor(HINT)
                }
            }
            view is ViewGroup && view !is AbsListView -> children(view).forEach(::paintBars)
        }
    }

    private fun fields(view: View): List<EditText> = when (view) {
        is EditText -> listOf(view)
        is ViewGroup -> children(view).flatMap(::fields)
        else -> emptyList()
    }

    private fun children(group: ViewGroup): List<View> = (0 until group.childCount).map(group::getChildAt)

    private fun isA(view: View, name: String): Boolean = generateSequence<Class<*>>(view.javaClass) { it.superclass }.any { it.name == name }

    private object Screens : Application.ActivityLifecycleCallbacks {
        /** Runs before the screen builds its content. */
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = darken(activity, activity.theme, "created")

        override fun onActivityStarted(activity: Activity) {
            runCatching { if (wantsDark(activity)) { paint(activity); keepReadable(activity) } }.onFailure { L.w(TAG, "an internal screen isn't painted", it) }
        }

        override fun onActivityResumed(activity: Activity) = onActivityStarted(activity)
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }
}
