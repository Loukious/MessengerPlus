package io.github.loukious.messengerplus.core

import android.app.ActivityManager
import android.content.Context
import android.os.Process

internal object HostProcesses {
    /** Ends every process holding hooks or settings; this one goes last. */
    fun killHooked(context: Context) {
        runCatching {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            manager.runningAppProcesses.orEmpty()
                .filter {
                    it.uid == Process.myUid() && it.pid != Process.myPid() &&
                        ProcessFilter.isHooked(it.processName, context.packageName)
                }
                .forEach { Process.killProcess(it.pid) }
        }.onFailure { L.w("MPlus.Restart", "child processes could not be listed", it) }
        Process.killProcess(Process.myPid())
    }
}
