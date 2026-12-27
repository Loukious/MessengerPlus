package io.github.loukious.messengerplus.hooks

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.widget.TextView

/**
 * One look for the module's pop-ups inside Messenger. The colours are set here:
 * those of Messenger's and Android's own themes don't always go together, which
 * left buttons invisible.
 */
internal object Dialogs {
    private fun isDark(activity: Activity) =
        activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    fun builder(activity: Activity): AlertDialog.Builder = AlertDialog.Builder(
        activity,
        if (isDark(activity)) android.R.style.Theme_DeviceDefault_Dialog_Alert
        else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert,
    )

    fun textColor(activity: Activity): Int = Color.parseColor(if (isDark(activity)) "#E4E6EB" else "#1C1E21")

    /** Shows [dialog]; its buttons and texts only exist afterwards. */
    fun show(activity: Activity, dialog: AlertDialog) {
        dialog.show()
        val dark = isDark(activity)
        val background = Color.parseColor(if (dark) "#242526" else "#FFFFFF")
        val text = textColor(activity)
        val accent = Color.parseColor(if (dark) "#4DA3FF" else "#0866FF")
        val density = activity.resources.displayMetrics.density
        val shape = GradientDrawable().apply {
            setColor(background)
            cornerRadius = 20 * density
        }
        dialog.window?.setBackgroundDrawable(InsetDrawable(shape, (20 * density).toInt()))

        fun color(name: String) {
            val id = activity.resources.getIdentifier(name, "id", "android")
            if (id != 0) dialog.findViewById<TextView>(id)?.setTextColor(text)
        }
        color("alertTitle")
        dialog.findViewById<TextView>(android.R.id.message)?.apply {
            setTextColor(text)
            setTextIsSelectable(true)
        }
        // Rows are created while scrolling, so each one is coloured as it appears.
        dialog.listView?.let { list ->
            fun colorRows() = (0 until list.childCount).forEach { (list.getChildAt(it) as? TextView)?.setTextColor(text) }
            list.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> colorRows() }
            colorRows()
        }
        for (which in intArrayOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) {
            dialog.getButton(which)?.apply {
                setTextColor(accent)
                backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
                isAllCaps = false
            }
        }
    }
}
