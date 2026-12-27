package io.github.loukious.messengerplus.hooks

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.view.View
import java.lang.ref.WeakReference
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

/** Remembers which messages were kept although their sender unsent them, and when. */
internal object UnsentMarks {
    private const val PREFS = "mplus_unsent"
    private const val LIMIT = 1000

    /** Message id, as Messenger's chat screen knows it, to the time of the unsend. */
    private val marks = ConcurrentHashMap<String, Long>()
    private var prefs: SharedPreferences? = null
    private var account = 0L

    /** Message ids are only unique within one account. */
    @Synchronized
    fun load(app: Application, account: Long) {
        this.account = account
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        marks.clear()
        marks.putAll(decode(prefs?.getString("$account", null).orEmpty()))
    }

    /** Returns the new ones: the server can send the same unsend again. */
    @Synchronized
    fun add(all: List<String>): List<String> {
        val ids = all.filterNot(marks::containsKey)
        if (ids.isEmpty()) return ids
        val now = System.currentTimeMillis()
        for (id in ids) marks[id] = now
        prefs?.edit()?.putString("$account", encode(marks))?.apply()
        Handler(Looper.getMainLooper()).post { ids.forEach { drawn[it]?.get()?.redraw() } }
        return ids
    }

    /** The marks on screen, so that one can appear while the chat is open. */
    private val drawn = ConcurrentHashMap<String, WeakReference<UnsentMark>>()

    fun onDrawn(mark: UnsentMark) {
        if (drawn[mark.id]?.get() !== mark) drawn[mark.id] = WeakReference(mark)
    }


    fun timeOf(id: String?): Long? = id?.let(marks::get)

    internal fun encode(marks: Map<String, Long>): String =
        marks.entries.sortedByDescending { it.value }.take(LIMIT).joinToString(",") { "${it.key}:${it.value}" }

    internal fun decode(text: String): Map<String, Long> = text.split(',').mapNotNull { entry ->
        entry.substringAfterLast(':', "").toLongOrNull()?.let { entry.substringBeforeLast(':') to it }
    }.toMap()
}

/**
 * A light red tint over the row of a message, with "Unsent" and the time on its
 * right. Every message gets one, and it draws nothing until the
 * message is unsent: Messenger doesn't build a row again once it is there.
 */
internal class UnsentMark(val id: String) : Drawable() {
    private val density = Resources.getSystem().displayMetrics.density
    private var label: String? = null

    private fun labelFor(time: Long) = label ?: ("Unsent " + (
        if (DateUtils.isToday(time)) DateFormat.getTimeInstance(DateFormat.SHORT)
        else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        ).format(Date(time))).also { label = it }

    private val tint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(46, 255, 59, 48) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 69, 58)
        textSize = 11 * density
        textAlign = Paint.Align.RIGHT
        isFakeBoldText = true
    }
    private val area = RectF()

    override fun draw(canvas: Canvas) {
        UnsentMarks.onDrawn(this)
        val time = UnsentMarks.timeOf(id) ?: return
        area.set(bounds)
        area.inset(4 * density, 1 * density)
        canvas.drawRoundRect(area, 12 * density, 12 * density, tint)
        canvas.drawText(labelFor(time), area.right - 10 * density, area.centerY() - (text.ascent() + text.descent()) / 2, text)
    }

    /** Lets Messenger see that redrawing a row changed nothing. */
    override fun equals(other: Any?): Boolean = other is UnsentMark && other.id == id
    override fun hashCode(): Int = id.hashCode()

    /** On the main thread. The view is told too, in case it doesn't listen to its drawable. */
    fun redraw() {
        invalidateSelf()
        (callback as? View)?.invalidate()
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
