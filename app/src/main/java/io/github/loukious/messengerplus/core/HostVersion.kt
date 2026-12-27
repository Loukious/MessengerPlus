package io.github.loukious.messengerplus.core

import android.content.Context
import android.os.Build

/** Which build of Messenger this is: the one whose obfuscated names a cache holds. */
internal object HostVersion {

    /** -1 when Messenger's package info can't be read; no cache may match that. */
    fun code(context: Context): Int = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt()
        else @Suppress("DEPRECATION") info.versionCode
    }.getOrDefault(-1)

    /** Changes with every install. Patchers can give all versions of an app the same versionCode. */
    fun installedAt(context: Context): Long = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
    }.getOrDefault(0)
}
