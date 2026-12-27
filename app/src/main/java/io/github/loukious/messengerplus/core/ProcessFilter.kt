package io.github.loukious.messengerplus.core

/**
 * Decides which processes get hooks. All of Messenger's do, because push, sync
 * and crash reporting collect data too; most features only run in the main one.
 */
object ProcessFilter {
    fun isHooked(processName: String?, hostPackage: String): Boolean =
        processName == hostPackage || processName?.startsWith("$hostPackage:") == true
}
