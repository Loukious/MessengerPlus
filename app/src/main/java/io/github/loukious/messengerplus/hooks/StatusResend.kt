package io.github.loukious.messengerplus.hooks

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import java.lang.reflect.Method
import kotlin.concurrent.thread

/**
 * Publishes the chosen online status right away when it changes in the settings
 * app, or when "Send status now" is tapped there. Messenger has to be running;
 * otherwise the status goes out the next time it starts.
 */
internal object StatusResend {
    private const val TAG = "MPlus.Privacy"

    /** The last real "publish" call, which is repeated with the new status. */
    private class Call(val method: Method, val target: Any, val callback: Any?)

    @Volatile private var last: Call? = null
    private var handled: Pair<String, Long>? = null

    class Capture(private val method: Method) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            chain.thisObject?.let { last = Call(method, it, chain.args[0]) }
            return chain.proceed()
        }
    }

    fun watch() {
        handled = current()
        Settings.onSavedChanged(::sendIfChanged)
    }

    private fun current() = Settings.statusMode() to Settings.statusSendRequest()

    @Synchronized
    private fun sendIfChanged() {
        val wanted = current()
        if (wanted == handled) return
        handled = wanted
        thread(name = "mplus-status") { send(wanted.first) }
    }

    private fun send(mode: String) {
        val call = last
        if (call == null) {
            L.w(TAG, "status not sent: Messenger hasn't published one yet")
            return toast("Status not sent yet. Open Messenger first")
        }
        runCatching {
            // FOREGROUND also reopens a closed stream; the request itself is
            // rewritten to the chosen status like every other one.
            val foreground = call.method.parameterTypes[1].enumConstants
                ?.first { (it as Enum<*>).name == "FOREGROUND" }
            call.method.invoke(call.target, call.callback, foreground)
        }.onSuccess {
            L.i(TAG, "status sent on request: $mode")
            toast("Online status sent: ${mode.lowercase()}")
        }.onFailure {
            L.w(TAG, "status not sent", it)
            toast("Online status could not be sent")
        }
    }

    private fun toast(text: String) {
        val app = RestartPrompt.app ?: return
        Handler(Looper.getMainLooper()).post { runCatching { Toast.makeText(app, text, Toast.LENGTH_SHORT).show() } }
    }
}
